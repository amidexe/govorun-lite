package com.govorun.lite.training

import android.content.Context
import com.govorun.lite.BuildConfig
import com.govorun.lite.account.AccountHttpResponse
import com.govorun.lite.account.AccountHttpException
import com.govorun.lite.account.AccountHttpTransport
import com.govorun.lite.account.GovorunAccountRepository
import com.govorun.lite.network.NetworkPolicy
import com.govorun.lite.network.OfficialSessionNetworkGate
import com.govorun.lite.util.DictationSurfaceSettings
import org.json.JSONArray
import org.json.JSONObject
import ru.govorun.keyboard.ui.TrainingAttempt
import ru.govorun.keyboard.ui.TowerCourse
import ru.govorun.keyboard.ui.SharedTower
import ru.govorun.keyboard.ui.TrainingCatalog
import ru.govorun.keyboard.ui.TrainingMode
import ru.govorun.keyboard.ui.TrainingPoint
import ru.govorun.keyboard.ui.TrainingTrial
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom

internal class GameUnavailable(val status: Int) : IOException()

internal interface TrainingAccess {
    fun current(): Boolean
    fun eligible(): Boolean
    fun allowed(): Boolean
    fun owner(key: String): String
}

internal class GameAccess(private val context: Context) : TrainingAccess {
    private val initial = GovorunAccountRepository.state.value
    private val epoch = OfficialSessionNetworkGate.currentEpoch()

    override fun current(): Boolean {
        val state = GovorunAccountRepository.state.value
        return initial.signedIn && initial.accountId.isNotBlank() && state.signedIn && !state.deletingAccount &&
            state.accountId == initial.accountId && initial.sessionGeneration == state.sessionGeneration &&
            OfficialSessionNetworkGate.currentEpoch() == epoch
    }
    override fun eligible() = current() && DictationSurfaceSettings.keyboardSelection(context) ==
        DictationSurfaceSettings.KeyboardSelection.GOVORUN
    override fun allowed() = eligible() && NetworkPolicy.allowsActiveNetwork(context)
    // Local account boundary only. This tag never travels in a request.
    override fun owner(key: String) = digest((key + "/" + initial.accountId).toByteArray())
}

private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
private fun digest(bytes: ByteArray) = hex(MessageDigest.getInstance("SHA-256").digest(bytes))
internal fun randomKey() = hex(ByteArray(32).also { SecureRandom().nextBytes(it) })

/** Local play keeps only the public deck order and position. It has no upload ticket. */
internal data class LocalPlay(val step: Int, val order: List<Int>) {
    init {
        require(step >= 0 && order.size == TrainingCatalog.MAX_WORDS / 4)
        require(order.distinct().size == order.size && order.all { it >= 0 })
    }
}

/** Acknowledgements are sequential. A lost response means replaying the same
 * packet with the same step, never assigning the gesture to a different word. */
internal data class GameQueue(
    val key: String,
    val ack: Int = 0,
    val checkpoint: String? = null,
    val pending: List<TrainingAttempt> = emptyList(),
    // A detached score is authoritative only if its exact step is confirmed.
    val provisional: String? = null,
    val local: LocalPlay? = null,
    val course: TowerCourse? = null,
    val draft: TrainingAttempt? = null,
    val closedStage: Int? = null,
) {
    val step get() = ack + pending.size
    val atPageEnd get() = local == null && course?.page?.let { step >= it + TrainingCatalog.MAX_WORDS } == true
    val pauseInput get() = atPageEnd || pending.size >= TrainingCatalog.MAX_PENDING ||
        pending.sumOf { it.trace?.length ?: 0 } >= 512 * 1024
    val limit get() = if (course == null) TrainingCatalog.MAX_WORDS else TowerCourse.LIMIT
    val playStep get() = local?.step ?: (step + (course?.offset ?: 0))
    val score get() = pending.lastOrNull()?.score ?: checkpoint
    init {
        require(closedStage == null || local != null && closedStage in 1..32)
        course?.page?.let { require(ack >= it && step <= it + TrainingCatalog.MAX_WORDS) }
        require(ack in 0..limit && step<=limit && pending.size<=TrainingCatalog.MAX_PENDING)
        require(pending.withIndex().all { (i, sample) -> sample.step==ack+i && sample.edition==course?.revision })
        require(local == null || (local.step >= ack + (course?.offset ?: 0) && pending.isEmpty() && provisional == null))
        require(local == null || course == null || local.order == course.order)
        if (draft != null) {
            require(local == null && provisional == null && !pauseInput && step < limit)
            require(draft.step == step && draft.edition == course?.revision && draft.trace != null)
            require(draft.trials.isNotEmpty() && draft.trials.none { it.verdict <= TrainingTrial.ASSISTED })
        }
    }

    private fun checkNext(entry: TrainingAttempt) {
        require(local == null && entry.step == step && !pauseInput)
        draft?.let { previous ->
            require(entry.windowMs == previous.windowMs && entry.edition == previous.edition)
            require(entry.trials.take(previous.trials.size) == previous.trials)
            require(entry.trace?.startsWith(checkNotNull(previous.trace)) == true)
        }
    }

    fun rememberFailure(entry: TrainingAttempt): GameQueue {
        checkNext(entry)
        return copy(draft = entry)
    }

    fun append(entry: TrainingAttempt): GameQueue {
        checkNext(entry)
        return copy(pending = pending + entry, draft = null)
    }
    // A single large exercise always travels on its own. Never split one
    // motion across requests. Bound normal batches well below the server cap.
    fun group(): List<TrainingAttempt> {
        if (pending.firstOrNull()?.trace == null) return pending.take(1)
        var budget = 256 * 1024
        val rows = pending.takeWhile { sample ->
            budget -= (sample.trace?.length ?: return@takeWhile false) + 4096
            budget >= 0
        }
        return rows.ifEmpty { pending.take(1) }
    }

    fun confirm(sent: List<TrainingAttempt>, result: GameReceipt): GameQueue {
        val updated = accepted(sent, result.next)
        if (result.tower == null && sent.first().trace != null && sent.first().edition != null) throw GameUnavailable(409)
        return updated
    }

    fun accepted(next: Int) = accepted(pending.take(1), next)

    fun accepted(sent: List<TrainingAttempt>, next: Int): GameQueue {
        require(sent.isNotEmpty() && next == ack + sent.size && sent.size <= pending.size)
        // The local score can change after sending. It is never on the wire.
        require(sent.indices.all { i -> sent[i].copy(score = pending[i].score) == pending[i] })
        return copy(ack = next, checkpoint = pending[sent.lastIndex].score, pending = pending.drop(sent.size))
    }

    fun adoptLatest(offer: CourseOffer?, packaged: List<List<String>> = emptyList()): GameQueue {
        val latest = offer?.latest ?: return this
        if ((course?.revision == latest.revision && course.page == latest.page) || draft != null || pending.isNotEmpty() ||
            provisional != null || ack >= TowerCourse.LIMIT) return this
        return beginCourse(latest, packaged)
    }

    // A round boundary never consumes an assignment. The score is device-only
    // even when a pending exercise still owns the newest checkpoint.
    fun withScore(at: Int, score: String): GameQueue {
        if (local != null) {
            require(at == local.step || at == local.step + 1)
            return copy(checkpoint = score, local = local.copy(step = at))
        }
        require(at == playStep)
        if (pending.isEmpty()) return copy(checkpoint = score)
        return copy(pending = pending.dropLast(1) + pending.last().copy(score = score))
    }

    fun rollback() = copy(pending = emptyList())

    // Keep the deletion key and last confirmed server position. Only public
    // prompts and the local score survive closure of the pilot.
    fun practice(order: List<Int>) = GameQueue(key, ack, score, local = LocalPlay(playStep, order), course = course)

    fun beginCourse(next: TowerCourse, packaged: List<List<String>> = emptyList()): GameQueue {
        require(pending.isEmpty() && provisional == null && draft == null)
        val replacement = next.startingAt(playStep, ack).carry(course, packaged, playStep, score)
        return copy(local = null, course = replacement, closedStage = null)
    }

    fun align(server: Int, grouped: Boolean = false): GameQueue {
        if (local != null || server !in ack..limit) throw GameUnavailable(409)
        if (pending.isEmpty()) {
            if (server == ack) return if (provisional == null) this else copy(provisional = null)
            if (draft != null) throw GameUnavailable(409)
            return GameQueue(key, server, provisional.takeIf { server == ack + 1 }, course = course)
        }
        // A crash can leave any prefix of this batch on the server. Replay
        // the complete prefix to verify every receipt before clearing it.
        val upper = ack + if (grouped) group().size else 1
        if (server > upper) throw GameUnavailable(409)
        return this
    }
}

// The draft shares the authenticated encrypted file with ready packets.
// A stale acknowledged head may remain after a crash. Never skip a gap,
// accept a second draft, or silently send a partial word as a final packet.
internal fun GameQueue.outbox() = JSONArray().apply {
    fun add(item: TrainingAttempt, partial: Boolean) {
        val row = JSONObject().put("s", item.step).put("p", item.samples()).put("w", item.windowMs)
            .put("r", item.result).put("m", item.mode.wire).put("score", item.score)
            .put("rank", item.firstRank).put("errors", item.errors).put("elapsed", item.elapsedMs)
            .put("build", item.build).put("edition", item.edition).withTrials(item)
        if (partial) row.put("draft", true)
        put(row)
    }
    pending.forEach { add(it, false) }
    draft?.let { add(it, true) }
}

internal fun GameQueue.withOutbox(rows: JSONArray, expected: Int = ack, misses: Int = 0): GameQueue {
    require(pending.isEmpty() && draft == null && expected in ack..limit && misses >= 0)
    val active = (0 until rows.length()).map(rows::getJSONObject).filter { it.getInt("s") >= ack }
    val complete = active.takeWhile { !it.optBoolean("draft") }
    val open = active.drop(complete.size)
    require(open.size <= 1)
    return copy(pending = complete.map(::decodeTrainingAttempt), draft = open.firstOrNull()?.let(::decodeTrainingAttempt)).also {
        // The encrypted file can be ahead of a checkpoint interrupted by
        // process death. It cannot lose an unacknowledged step or retry.
        require(it.step >= expected)
        if (it.step == expected) require((it.draft?.trials?.size ?: 0) >= misses)
    }
}

internal fun TrainingAttempt.samples() = JSONArray().apply {
    points.forEach { p -> put(JSONArray().put(p.x).put(p.y).put(p.ms)) }
}

// The same complete stream goes into the encrypted outbox and the request.
// Existing compact packets in the queue keep their original receipts.
internal fun JSONObject.withTrials(entry: TrainingAttempt) = apply {
    entry.trace?.let { put("trace", it) }
    if (entry.trials.isNotEmpty() || entry.trace != null) put("tries", JSONArray().apply {
        entry.trials.forEach { t ->
            val row = JSONArray().put(t.number).put(t.mode.code).put(t.verdict).put(t.rank)
                .put(t.rawCount).put(t.startMs).put(t.durationMs)
            for (p in t.extra) row.put(p.x).put(p.y).put(p.ms)
            put(row)
        }
    })
}

private fun JSONObject.trials(): List<TrainingTrial> {
    if (!has("tries")) return emptyList()
    val rows = getJSONArray("tries")
    return List(rows.length()) { i ->
        val v = rows.getJSONArray(i)
        require(v.length() >= 7 && (v.length() - 7) % 3 == 0)
        val mode = TrainingMode.entries.single { it.code == v.getInt(1) }
        TrainingTrial(v.getInt(0), mode, v.getInt(2), v.getInt(3), v.getInt(4), v.getInt(5),
            v.getInt(6), List((v.length() - 7) / 3) { j ->
                val k = 7 + j * 3
                TrainingPoint(v.getInt(k), v.getInt(k+1), v.getInt(k+2))
            })
    }
}

internal fun decodeTrainingAttempt(row: JSONObject): TrainingAttempt {
    val points = row.getJSONArray("p")
    val data = List(points.length()) { i ->
        points.getJSONArray(i).let { TrainingPoint(it.getInt(0), it.getInt(1), it.getInt(2)) }
    }
    return TrainingAttempt(row.getInt("s"), data, row.getInt("w"), row.getInt("r"), row.getString("score"),
        TrainingMode.entries.single { it.wire == row.getString("m") },
        row.getInt("rank"), row.getInt("errors"), row.getInt("elapsed"), row.getInt("build"),
        row.optString("edition").ifBlank { null }, row.trials(),
        if (row.has("trace")) row.getString("trace") else null)
}

internal data class GameOffer(
    val order: List<Int>, val ticket: String, val next: Int, val course: CourseOffer? = null,
    val precise: Boolean = false,
    val tower: SharedTower? = null,
)

internal interface TrainingApi {
    suspend fun open(key: String, revision: String, resume: Boolean = false): GameOffer
    suspend fun upload(key: String, ticket: String, entry: TrainingAttempt): Int
    suspend fun uploadGroup(key: String, ticket: String, rows: List<TrainingAttempt>): GameReceipt
    suspend fun erase(key: String)
}

internal class GameConnection(context: Context, private val access: TrainingAccess) :
    TrainingProtocol(TrainingCatalog.phrases(context).size) {
    private val transport = AccountHttpTransport(BuildConfig.ACCOUNT_API_URL, networkAllowed = access::allowed)

    override suspend fun send(action: String, data: JSONObject, headers: Map<String, String>): AccountHttpResponse {
        if (!access.allowed()) throw GameUnavailable(0)
        if (!transport.configured || BuildConfig.ACCOUNT_API_URL.trimEnd('/') != "https://accounts.govorun.club")
            throw GameUnavailable(404)
        val lease = OfficialSessionNetworkGate.begin(access::allowed)
        val path = "/v1/typing-training/$action"
        // Account credentials are used for admission and withdrawal only.
        // A short-lived assignment is sufficient for a motion.
        val response = if (action == "record" || action == "precise") {
            transport.send(path, "POST", data, null, headers, lease)
        } else {
            // The account handle is opaque. Only the shared session owner may
            // resolve it, authorize the account-only request and refresh on 401.
            try {
                GovorunAccountRepository.withAuthorizedAccount { api, handle ->
                    lease.requireCurrent()
                    api.request(path, "POST", data, handle)
                }
            } catch (e: AccountHttpException) {
                throw GameUnavailable(e.statusCode)
            }
        }
        lease.requireCurrent()
        return response
    }
}

internal abstract class TrainingProtocol(private val phraseCount: Int) : TrainingApi {
    protected abstract suspend fun send(
        action: String, data: JSONObject, headers: Map<String, String>,
    ): AccountHttpResponse

    private fun payload(entry: TrainingAttempt) = JSONObject().apply {
        if (entry.trace == null) put("points", entry.samples())
    }.put("rank", entry.firstRank)
        .put("errors", entry.errors).put("elapsed", entry.elapsedMs).put("build", entry.build)
        .withTrials(entry)

    private suspend fun call(
        key: String, action: String,
        rows: List<TrainingAttempt> = emptyList(), ticket: String? = null, resume: Boolean = false,
    ): JSONObject {
        val response = if (action == "record" || action == "precise") {
            val entry = rows.first()
            val headers = mutableMapOf(
                "X-Swipe-Consent" to TrainingCatalog.CONSENT,
                "X-Swipe-Session" to key,
                "X-Swipe-Mode" to entry.mode.wire,
                "X-Swipe-Ticket" to requireNotNull(ticket),
                "X-Swipe-Step" to entry.step.toString(),
            )
            if (rows.size == 1) {
                headers["X-Swipe-Window"] = entry.windowMs.toString()
                headers["X-Swipe-Result"] = entry.result.toString()
                send(action, payload(entry), headers)
            } else {
                headers["X-Swipe-Mode"] = "batch"
                val items = JSONArray()
                for (e in rows) items.put(JSONArray().put(e.step).put(e.mode.code)
                    .put(e.windowMs).put(e.result).put(payload(e)))
                send(action, JSONObject().put("rows", items), headers)
            }
        } else {
            // Fixed schema checked once more before the account core sends it.
            val metadata = JSONObject().put("consent", TrainingCatalog.CONSENT)
                .put("session", key).put("mode", if (resume) "tower-resume" else if (action == "start") "tower-page" else "tower")
            send(action, metadata, emptyMap())
        }
        if (response.statusCode != 200) throw GameUnavailable(response.statusCode)
        return JSONObject(response.body)
    }

    override suspend fun open(key: String, revision: String, resume: Boolean): GameOffer {
        val reply=call(key, "start", resume = resume)
        if (reply.optString("retention") != TrainingCatalog.CONSENT) throw GameUnavailable(412)
        if (reply.getString("revision")!=revision) throw GameUnavailable(412)
        val order=reply.getJSONArray("order")
        val n=reply.getInt("next")
        val course = reply.offer(revision, phraseCount)
        if (n !in 0..TowerCourse.LIMIT || order.length()!=TrainingCatalog.MAX_WORDS/4) throw GameUnavailable(409)
        course?.latest?.page?.let {
            if (n.coerceAtMost(TowerCourse.LIMIT - 1) !in it until it + TrainingCatalog.MAX_WORDS) throw GameUnavailable(409)
        }
        val indices=List(order.length()){order.getInt(it)}
        if (indices.distinct().size!=indices.size || indices.any { it !in 0 until phraseCount }) throw GameUnavailable(409)
        val ticket=reply.getString("ticket")
        val tower = reply.sharedTower()
        if (tower?.open == false && !resume) {
            if (ticket.isNotEmpty() || course != null) throw GameUnavailable(409)
        } else if (ticket.length!=80 || !ticket.all { it in "0123456789abcdef" }) throw GameUnavailable(409)
        if (tower != null && (tower.open || resume) && course == null) throw GameUnavailable(409)
        return GameOffer(indices,ticket,n,course,reply.optString("capture") == TrainingCatalog.CAPTURE,tower)
    }
    override suspend fun upload(key: String, ticket: String, entry: TrainingAttempt) =
        uploadGroup(key, ticket, listOf(entry)).next

    override suspend fun uploadGroup(key: String, ticket: String, rows: List<TrainingAttempt>): GameReceipt {
        require(rows.size in 1..TrainingCatalog.MAX_PENDING)
        val entry = rows.first()
        val edition = entry.edition
        require(rows.withIndex().all { (i, row) ->
            row.step == entry.step + i && row.edition == edition && (rows.size == 1 || row.trace != null)
        })
        if (edition == null && ticket.length != 80 ||
            edition != null && (ticket.length != 100 || !ticket.startsWith(edition))) throw GameUnavailable(409)
        val action = if (entry.trace == null) "record" else "precise"
        val response=call(key, action, rows, ticket)
        val next = response.get("next") as? Int ?: throw GameUnavailable(409)
        val tower = response.sharedTower()
        if (next != entry.step + rows.size) throw GameUnavailable(409)
        return GameReceipt(next, tower)
    }
    override suspend fun erase(key:String) {
        call(key,"erase")
    }
}
