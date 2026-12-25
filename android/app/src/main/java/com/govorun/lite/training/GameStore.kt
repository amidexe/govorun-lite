package com.govorun.lite.training

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import ru.govorun.keyboard.ui.TrainingCatalog
import ru.govorun.keyboard.ui.TowerCourse
import java.io.File
import java.security.KeyStore
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * A short-lived outbox, outside the documents database, synchronization, diagnostics
 * and backups. Only the encrypted tail can contain touches. The small checkpoint
 * stays readable for withdrawal even after sign-out or loss of the device key.
 */
internal data class SavedGame(val step:Int, val score:String, val localOnly:Boolean = false, val pending: Int = 0, val closedStage: Int? = null)

internal class GameStore(context: Context, private val access: TrainingAccess) {
    val revision = TrainingCatalog.revision(context)
    val packaged by lazy { TrainingCatalog.phrases(context.applicationContext) }
    private val catalogSize get() = packaged.size
    private val folder = directory(context.applicationContext)
    private val epoch = generation.get()
    private fun slot() = access.owner(TrainingCatalog.progressSlot)
    private fun file(slot: String, kind: String) = AtomicFile(File(folder, "$slot.$kind"))

    private fun read(slot: String): JSONObject? {
        check(current())
        val f = file(slot, "state")
        if (!f.baseFile.exists()) return null
        return JSONObject(f.readFully().toString(Charsets.UTF_8)).also {
            check(it.getString("owner") == access.owner(it.getString("key")))
        }
    }

    private fun current() = generation.get() == epoch && access.current()

    // A corrupt local checkpoint or an unreadable outbox must never silently
    // start a second session. Keep the checkpoint available for withdrawal.
    private inline fun <T> readLocal(block: () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: GameUnavailable) {
        throw e
    } catch (_: Exception) {
        throw GameUnavailable(-2)
    }

    private fun course(state: JSONObject): TowerCourse? {
        if (!state.has("course")) return null
        val saved = state.getJSONObject("course")
        val labels = saved.optJSONObject("labels") ?: JSONObject()
        return saved.course(revision, catalogSize).restore(saved.getInt("offset"),
            labels.keys().asSequence().associate { it.toInt() to labels.getString(it) })
    }

    private fun localPlay(state: JSONObject, course: TowerCourse?): LocalPlay? {
        if (!state.has("practice")) return null
        val order = state.getJSONArray("order")
        require(order.length() == TrainingCatalog.MAX_WORDS / 4)
        return LocalPlay(state.getInt("practice"), List(order.length()) { order.getInt(it) }).also {
            if (course != null) require(it.order == course.order)
            else require(it.order.all { index -> index < catalogSize })
        }
    }

    // Display scores without decrypting the outbox or contacting the server.
    suspend fun preview(): SavedGame? = withContext(disk) {
        readLocal {
            val slot = slot()
            read(slot)?.let {
                val course = course(it)
                val offset = course?.offset ?: 0
                val limit = if (course == null) TrainingCatalog.MAX_WORDS else TowerCourse.LIMIT
                val ack = it.getInt("ack").also { n -> require(n in 0..limit) }
                val local = localPlay(it, course)
                if (local != null) return@readLocal SavedGame(local.step, it.optString("checkpoint"), true,
                    closedStage = it.optInt("closedStage").takeIf { n -> n in 1..32 })
                if (course == null && ack == TrainingCatalog.MAX_WORDS) {
                    return@readLocal SavedGame(ack, TrainingCatalog.completedPilot(it.optString("checkpoint")), true)
                }
                val step = it.optInt("localStep", ack)
                if (step > ack && step <= minOf(ack + TrainingCatalog.MAX_PENDING, limit) &&
                    file(slot, "moves").baseFile.exists()) {
                    SavedGame(step + offset, it.getString("localScore"), false, step - ack)
                } else SavedGame(ack + offset, it.optString("checkpoint"), ack == limit,
                    if (it.optInt("draftTrials") > 0 || file(slot, "moves").baseFile.exists()) 1 else 0)
            }
        }
    }

    suspend fun deletionKey() = withContext(disk) {
        if (current()) readLocal { read(slot())?.getString("key") } else null
    }

    suspend fun load(): GameQueue = withContext(disk) {
        readLocal {
            val slot = slot()
            val state = read(slot) ?: return@readLocal GameQueue(randomKey())
            // Never replace an active deletion key when the catalogue changes.
            if (state.getString("revision") != revision) throw GameUnavailable(412)
            val key = state.getString("key")
            val ack = state.getInt("ack")
            val checkpoint = state.optString("checkpoint").ifBlank { null }
            val course = course(state)
            val local = localPlay(state, course)
            if (local != null) return@readLocal GameQueue(key, ack, checkpoint, local = local, course = course,
                closedStage = state.optInt("closedStage").takeIf { n -> n in 1..32 })
            if (course == null && ack == TrainingCatalog.MAX_WORDS) {
                return@readLocal GameQueue(key, ack, TrainingCatalog.completedPilot(checkpoint))
            }
            val tail = file(slot, "moves")
            val expected = state.optInt("localStep", ack)
            val misses = state.optInt("draftTrials")
            if (!tail.baseFile.exists()) {
                // Missing ciphertext is not an ACK. Keep the checkpoint and
                // report the problem rather than silently abandoning a word.
                if (misses != 0 || expected != ack) throw GameUnavailable(-2)
                return@readLocal GameQueue(key, ack, checkpoint, course = course)
            }
            val rows = JSONArray(open(tail.readFully(), key).toString(Charsets.UTF_8))
            // A crash between checkpoint and tail writes can leave a confirmed head.
            GameQueue(key, ack, checkpoint, course = course).withOutbox(rows, expected, misses)
        }
    }

    // Bind an accepted write to the current account before dispatch. The
    // serial disk queue may finish that write after logout. No new operation
    // from a stale activity can enqueue, read, send or erase a different slot.
    fun save(q: GameQueue): Deferred<Unit> {
        val active = access.current()
        val slot = slot()
        val owner = access.owner(q.key)
        return synchronized(lock) {
            if (!active || generation.get() != epoch) CompletableDeferred<Unit>().apply { cancel() }
            else writer.async { persist(q, slot, owner) }
        }
    }

    private fun persist(q: GameQueue, slot: String, owner: String) {
        val state = JSONObject().put("key", q.key).put("owner", owner)
            .put("revision", revision).put("ack", q.ack).put("checkpoint", q.checkpoint.orEmpty())
        q.closedStage?.let { state.put("closedStage", it) }
        q.local?.let { state.put("practice", it.step).put("order", JSONArray(it.order)) }
        q.course?.let { state.put("course", it.checkpoint()) }
        if (q.pending.isNotEmpty()) state.put("localStep", q.step).put("localScore", q.pending.last().score)
        q.draft?.let { state.put("draftTrials", it.trials.size) }
        val bytes = if (q.pending.isEmpty() && q.draft == null) null else {
            seal(q.outbox().toString().toByteArray(), q.key).also { check(it.size <= MAX_ENCRYPTED_TAIL) }
        }
        check(folder.isDirectory || folder.mkdirs())
        val checkpoint = file(slot, "state")
        val saved = state.toString().toByteArray()
        val before = if (checkpoint.baseFile.exists()) checkpoint.readFully() else null
        val tail = file(slot, "moves")
        // Append the encrypted movement before advancing its displayed
        // score. For an ACK, commit the checkpoint first. A stale tail is
        // safe because load() filters by the acknowledged step.
        val appending = bytes != null && before != null &&
            JSONObject(before.toString(Charsets.UTF_8)).let {
                it.getInt("ack") == q.ack && it.getString("key") == q.key &&
                    !it.has("practice")
            }
        if (appending) tail.replace(checkNotNull(bytes))
        if (before == null || !before.contentEquals(saved)) checkpoint.replace(saved)
        if (bytes == null) tail.delete() else if (!appending) tail.replace(bytes)
    }

    suspend fun remove() = withContext(disk) {
        check(current())
        val slot = slot()
        file(slot, "moves").delete()
        file(slot, "state").delete()
        check(!file(slot, "state").baseFile.exists() && !file(slot, "moves").baseFile.exists())
    }

    private fun AtomicFile.replace(data: ByteArray) {
        val out = startWrite()
        try {
            out.write(data)
            // Surface a sync failure before AtomicFile closes the stream.
            out.fd.sync()
            finishWrite(out)
        } catch (e: Exception) {
            failWrite(out)
            throw e
        }
        // AtomicFile.finishWrite() may only log a failed rename. Do not treat
        // a previous file of equal length as a durable new motion.
        check(baseFile.length() == data.size.toLong() && readFully().contentEquals(data))
    }

    private fun deviceKey(): SecretKey {
        val alias = "govorun_typing_outbox_v1"
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return store.getKey(alias, null) as? SecretKey ?: KeyGenerator.getInstance("AES", "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build())
            generateKey()
        }
    }

    private fun seal(bytes: ByteArray, key: String) = Cipher.getInstance("AES/GCM/NoPadding").run {
        init(Cipher.ENCRYPT_MODE, deviceKey())
        updateAAD(key.toByteArray())
        iv + doFinal(bytes)
    }

    private fun open(bytes: ByteArray, key: String) = Cipher.getInstance("AES/GCM/NoPadding").run {
        require(bytes.size in 29..MAX_ENCRYPTED_TAIL)
        init(Cipher.DECRYPT_MODE, deviceKey(), GCMParameterSpec(128, bytes, 0, 12))
        updateAAD(key.toByteArray())
        doFinal(bytes, 12, bytes.size - 12)
    }

    companion object {
        // At most one maximum packet can follow an outbox under the 512 KiB
        // flow-control threshold. Leave room for eight scores and AEAD overhead.
        private const val MAX_ENCRYPTED_TAIL = 3 * 1024 * 1024
        private fun directory(context: Context) = File(context.noBackupFilesDir, "typing-game-v1")
        private val disk = Dispatchers.IO.limitedParallelism(1)
        private val writer = CoroutineScope(SupervisorJob() + disk)
        private val generation = AtomicLong()
        private val lock = Any()

        // A session ending is not an instruction to delete an outbox.
        // Another account uses a different owner-bound slot. Only the same
        // account can resume from the participation screen.
        fun invalidateSession() {
            synchronized(lock) { generation.incrementAndGet() }
        }
    }
}
