package com.govorun.lite.training

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch
import ru.govorun.keyboard.ui.TrainingAttempt
import ru.govorun.keyboard.ui.TrainingCatalog
import ru.govorun.keyboard.ui.TowerCourse
import ru.govorun.keyboard.ui.SharedTower
import java.io.IOException

/** Retains at most eight unresolved exercises. All transitions are on the
 * activity's main thread. The transport does its own work off the UI thread. */
internal class GameController(
    private val scope: CoroutineScope,
    private val storage: GameStore,
    private val api: TrainingApi,
    private val access: TrainingAccess,
    private val exit: () -> Unit,
) {
    var tower by mutableStateOf<SharedTower?>(null)
        private set
    var assignment by mutableStateOf<GameOffer?>(null)
        private set
    var queue by mutableStateOf<GameQueue?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var retryAllowed by mutableStateOf(true)
        private set
    var entering by mutableStateOf(false)
        private set
    var withdrawn by mutableStateOf(false)
        private set
    var switchingCourse by mutableStateOf(false)
        private set
    private val flush = Channel<Unit>(Channel.CONFLATED)
    private var worker: Job?=null
    private var generation=0
    private var enrolled=false
    private var erasing=false
    private var replayRequest: String? = null
    private var participate = false
    var blockedUploads by mutableStateOf(0)
        private set

    private var persisted: Deferred<Unit>? = null

    private fun save(next:GameQueue) {
        persisted = storage.save(next)
        queue=next
    }
    private fun active(g:Int):Boolean = g==generation && access.eligible()
    private fun cancel() {
        generation++
        worker?.cancel()
        worker=null
        flush.tryReceive()
        entering=false
    }
    private fun run(action: suspend (Int)->Unit) {
        val g=generation
        worker=scope.launch {
            try { action(g) }
            catch (e:CancellationException) { throw e }
            catch (e:Exception) {
                if (g==generation) {
                    val code = (e as? GameUnavailable)?.status
                    blockedUploads = if (queue?.draft == null && code in setOf(413, 422, 451, 507)) queue?.pending?.size ?: 0 else 0
                    retryAllowed = code !in setOf(404, 409, 410, 412, 451)
                    if(!access.eligible()) exit()
                    else error=when (code) {
                        -2 -> "Не удалось прочитать данные игры на телефоне. Результаты не перезаписаны."
                        -1 -> "Не удалось сохранить задание на телефоне. Проверьте свободное место."
                        0 -> "Проверьте интернет и настройку «Офлайн»."
                        401,403 -> "Не удалось подтвердить вход. Откройте аккаунт и войдите заново."
                        404,412 -> "Эта версия тренажёра пока не может подключиться. Проверьте обновления Говоруна."
                        409 -> "Задание изменилось. Отправка остановлена, чтобы не перепутать слова."
                        410 -> "Записи этой игры уже удалены."
                        413,422 -> "Сервер не принял задание. Отправка остановлена. Записи остались на телефоне."
                        429 -> "Слишком много запросов. Повторите через несколько секунд."
                        451 -> "Сбор сейчас недоступен. Непереданные записи остались на телефоне."
                        507 -> "Сервер временно не принимает новые задания. Записи остались на телефоне."
                        else -> "Не удалось сохранить результат. Повторите, когда появится связь."
                    }
                }
            } finally { if (g==generation) entering=false }
        }
    }

    suspend fun preview(): SavedGame? = storage.preview()?.let { saved ->
        // A completed local game can opt into a new pack from the lobby. Never
        // turn a local game into a recording session on connectivity changes.
        if (!saved.localOnly || !access.allowed() || !TrainingCatalog.canReplay(saved.step, saved.score)) return@let saved
        if (saved.closedStage != null) {
            // Check for a newer stage only when a previous participant returns
            // to the lobby. A failed check must never block local practice.
            val next = try {
                withTimeoutOrNull(2500L) { api.open(storage.load().key, storage.revision).tower }
            } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
            if (next?.open != true || next.stage <= saved.closedStage) return@let saved
        }
        saved.copy(localOnly = false, closedStage = null)
    }

    /** Called only by the explicit in-game participation button. */
    fun join(replay: String? = null, share: Boolean = true) {
        if(entering || !access.eligible())return
        cancel()
        queue=null
        assignment=null
        tower=null
        switchingCourse=false
        replayRequest=replay
        participate=share
        enrolled=true
        erasing=false
        start()
    }
    private suspend fun refresh(g:Int) {
        val current=queue ?: storage.load()
        if (!active(g)) return
        val newRound = queue == null && current.draft == null && current.pending.isEmpty() && current.provisional == null &&
            (current.playStep == 0 || (replayRequest != null && replayRequest == current.score &&
                TrainingCatalog.canReplay(current.playStep, checkNotNull(current.score))))
        val finishedPack = current.local != null || current.ack == current.limit
        if (current.ack == TowerCourse.LIMIT ||
            (finishedPack && (!newRound || !participate || !access.allowed()))) {
            continueLocally(current)
            return
        }
        if (!participate || !access.allowed()) {
            if (current.draft != null || current.pending.isNotEmpty() || current.provisional != null) throw GameUnavailable(0)
            continueLocally(current)
            return
        }
        // Preserve the key before joining, even if the first response is lost.
        if (queue == null && current.step == 0) storage.save(current).await()
        val offer = try {
            api.open(current.key, storage.revision, resume = current.pending.isNotEmpty() || current.draft != null)
        } catch (e: GameUnavailable) {
            if (e.status != 451 && e.status != 507 && !(e.status == 0 && finishedPack)) throw e
            if (!active(g)) return
            val stopped = queue ?: current
            if (stopped.pending.isNotEmpty() || stopped.draft != null) {
                queue = stopped
                throw e
            }
            if (e.status == 507) throw e
            continueLocally(stopped)
            return
        }
        if (!active(g)) return
        val before = queue ?: current
        tower = offer.tower
        // A closed stage grants no new tickets. A cold client may finish an
        // outstanding word, but cannot enrol a new one without an open stage.
        if (offer.tower?.open != true && before.pending.isEmpty() && before.draft == null) {
            if (before.local == null && before.ack != offer.next) throw GameUnavailable(409)
            switchingCourse = false
            continueLocally(before)
            return
        }
        // Never start a new round that would silently fall back to compact
        // samples. Legacy queued records still own their original format.
        if (!offer.precise && current.pending.isEmpty()) throw GameUnavailable(412)
        // Switch only on entry, before a word has been shown. A draft belongs
        // to the old deck. Its next attempt must retain the exact same target.
        val enteringDeck = offer.tower?.open == true && (queue == null || switchingCourse || before.atPageEnd) && before.draft == null &&
            (before.local == null || newRound)
        switchingCourse = enteringDeck && offer.course != null &&
            (offer.course.latest.revision != before.course?.revision || offer.course.latest.page != before.course.page) &&
            before.pending.isNotEmpty()
        val selected = if (newRound && offer.course != null && before.ack == offer.next) {
            before.beginCourse(offer.course.latest, storage.packaged)
        } else if (enteringDeck && before.ack == offer.next) before.adoptLatest(offer.course, storage.packaged) else before
        if (selected.local != null) {
            continueLocally(selected)
            return
        }
        val aligned = selected.align(offer.next, grouped = offer.precise)
        val course = aligned.course
        val issued = if (course == null) offer else {
            val ticket = offer.course?.tickets?.get(course.revision) ?: throw GameUnavailable(412)
            offer.copy(order = course.order, ticket = ticket)
        }
        if (assignment != null && !enteringDeck && assignment?.order != issued.order) throw GameUnavailable(409)
        assignment = issued
        if (aligned.ack == aligned.limit) continueLocally(aligned) else save(aligned)
    }

    private fun continueLocally(current: GameQueue, discardConfirmed: Boolean = false) {
        check((current.pending.isEmpty() && current.draft == null) || discardConfirmed)
        val order = current.course?.order ?: assignment?.order
        val next = when {
            current.local != null -> current
            order != null -> current.practice(order)
            else -> {
                // A cold start after collection closes may have no copy of the
                // assigned deck. Never display arbitrary words as earned blocks.
                val local = current.practice((0 until TrainingCatalog.MAX_WORDS / 4).shuffled())
                if (current.step == 0 || current.ack == TrainingCatalog.MAX_WORDS) local
                else local.withScore(current.step, TrainingCatalog.nextRound(current.step, current.score))
            }
        }
        val completed = tower?.takeUnless { it.open }?.stage ?: next.closedStage
        save(next.copy(closedStage = completed))
        assignment = null
    }
    /** Called only between words. An in-flight trace or verdict belongs to
     * the assignment that was already open when the last receipt arrived. */
    fun finishCollection() {
        val current = queue ?: return
        if (!enrolled || error != null || tower?.open == true || current.local != null || !access.eligible()) return
        if (current.draft != null || current.pending.isNotEmpty()) return
        continueLocally(current)
        watchSave()
    }

    private fun start() {
        if(!enrolled || !access.eligible()){exit();return}
        entering=true
        error=null
        blockedUploads=0
        run { g ->
            refresh(g)
            if (active(g)) { entering = switchingCourse; drain(g) }
        }
    }
    fun rememberFailure(sample: TrainingAttempt) {
        val q = queue ?: return
        if (!enrolled || error != null || !access.eligible()) return
        if (q.step != sample.step || sample.edition != q.course?.revision || q.pauseInput) {
            error = "Не удалось связать попытку с текущим заданием."
            return
        }
        save(q.rememberFailure(sample))
        watchSave()
    }

    fun submit(sample:TrainingAttempt) {
        if (!enrolled || error != null) return
        if (!access.eligible()) { cancel(); exit(); return }
        val q=queue ?: return
        if (q.local != null || sample.step != q.step || sample.edition != q.course?.revision ||
            q.pauseInput || sample.trace == null) {
            error = "Нужно дождаться сохранения заданий."
            return
        }
        val updated = q.append(sample)
        save(updated)
        watchSave()
        if (updated.readyToUpload()) flush.trySend(Unit)
        if (worker?.isActive != true && error == null) run { g -> drain(g, coalesce = true) }
    }

    fun saveProgress(step: Int, score: String) {
        val q = queue ?: return
        if (!enrolled || error != null || !access.eligible()) return
        if (step != q.playStep && (q.local == null || step != q.playStep + 1)) return
        val next = q.withScore(step, score)
        if (q.local != null && q.playStep == step && q.score?.let { TrainingCatalog.canReplay(step, it) } == true &&
            !TrainingCatalog.canReplay(step, score)) tower = null
        save(next)
        if (q.pending.isNotEmpty() && TrainingCatalog.canReplay(step, score)) flush.trySend(Unit)
        watchSave()
    }

    private fun watchSave() {
        val write = persisted ?: return
        val g = generation
        scope.launch {
            try {
                write.await()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (active(g) && persisted === write) {
                    retryAllowed = true
                    error = "Не удалось сохранить итоги на телефоне. Проверьте свободное место."
                }
            }
        }
    }

    private fun GameQueue.readyToUpload() = pauseInput || pending.size >= 6 || step == limit ||
        score?.let { TrainingCatalog.canReplay(playStep, it) } == true

    private suspend fun drain(g:Int, coalesce: Boolean = false) {
        var waitForGroup = coalesce
        var renewed=false
        var retries=0
        while (active(g)) {
            val current=queue ?: return
            if (current.pending.isEmpty()) return
            if (waitForGroup) {
                waitForGroup = false
                if (!current.readyToUpload()) withTimeoutOrNull(12_000) { flush.receive() }
                flush.tryReceive()
                continue
            }
            try {
                persisted?.await()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                throw GameUnavailable(-1)
            }
            if (!active(g)) return
            if (current !== queue) continue
            val rows = current.group()
            try {
                val issued = checkNotNull(assignment)
                val receipt = api.uploadGroup(current.key, issued.ticket, rows)
                val n = receipt.next
                if (!active(g)) return
                val q = checkNotNull(queue)
                if (q.key != current.key || n != current.ack + rows.size) throw GameUnavailable(409)
                val accepted = q.confirm(rows, receipt)
                // Never let an old edition overwrite the next stage's summary.
                if (receipt.tower != null && (!switchingCourse || receipt.tower.stage == issued.tower?.stage)) {
                    tower = receipt.tower
                }
                if (switchingCourse && accepted.pending.isEmpty()) {
                    val updated = accepted.adoptLatest(issued.course, storage.packaged)
                    val course = checkNotNull(updated.course)
                    val ticket = issued.course?.tickets?.get(course.revision) ?: throw GameUnavailable(412)
                    assignment = issued.copy(order = course.order, ticket = ticket)
                    save(updated)
                    switchingCourse = false
                    entering = false
                } else if (n == accepted.limit || accepted.atPageEnd && accepted.pending.isEmpty() && tower?.open != true) {
                    continueLocally(accepted)
                } else save(accepted)
                // Never fetch the next page until all records using this one
                // have a durable receipt. This is the only in-game page read.
                if (queue?.atPageEnd == true && accepted.pending.isEmpty()) {
                    persisted?.await()
                    if (active(g)) refresh(g)
                }
                waitForGroup = coalesce && tower?.open == true && !switchingCourse && accepted.pending.isNotEmpty()
                if (accepted.pending.isEmpty() && assignment?.precise == false) throw GameUnavailable(412)
                retries=0
                renewed=false
            } catch (e:IOException) {
                val code=(e as? GameUnavailable)?.status
                // No rejection can acknowledge or silently discard a later step.
                if (code == 413 || code == 422 || code == 451 || code == 507) throw e
                if(code==401 && !renewed) {renewed=true;refresh(g)}
                else if((code==null || code==429 || code==503) && retries<2 && access.allowed()) {
                    delay(if(code==429) 2100L else 500L*(++retries))
                    if(code==429) retries++
                } else throw e
            }
        }
    }
    fun discardPendingAndPractice() {
        val q = queue ?: return
        if (!access.eligible() || blockedUploads == 0 || q.pending.size != blockedUploads) return
        cancel()
        participate = false
        switchingCourse = false
        blockedUploads = 0
        error = null
        continueLocally(q, discardConfirmed = true)
    }

    fun retry() {
        cancel()
        if(erasing) erase() else start()
    }
    fun erase() {
        cancel()
        error=null
        entering=true
        enrolled=false
        erasing=true
        assignment=null
        queue=null
        run { g ->
            storage.deletionKey()?.let { api.erase(it) }
            if(active(g)){
                storage.remove()
                queue=null
                withdrawn=true
                erasing=false
            }
        }
    }
    fun networkChanged() {
        if (!access.eligible()) leave()
        else if ((erasing || (enrolled && participate && queue != null && queue?.local == null)) && !access.allowed()) {
            cancel()
            retryAllowed = true
            error = "Проверьте интернет и настройку «Офлайн»."
        }
    }
    fun background() {cancel()}
    fun foreground() {
        if (!access.eligible()) {cancel(); exit();return}
        if (enrolled && worker?.isActive!=true && error==null) start()
        if (erasing && worker?.isActive!=true && error==null) erase()
    }
    fun leave() {enrolled=false;cancel();exit()}
}
