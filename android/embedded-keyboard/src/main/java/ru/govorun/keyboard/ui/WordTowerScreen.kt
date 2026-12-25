// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.animation.ValueAnimator
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.delay

/** Device input, timers and visuals live entirely inside this screen. The host
 * supplies a verified assignment and a bounded queue after enrollment. */
@Composable
fun WordTowerScreen(
    build: Int,
    order: List<Int>,
    start: Int,
    saved: String?,
    queued: Int,
    onSubmit: (TrainingAttempt) -> Unit,
    onExit: () -> Unit,
    onSaveProgress: (Int, String) -> Unit,
    replayFrom: String? = null,
    localOnly: Boolean = false,
    precise: Boolean = false,
    course: TowerCourse? = null,
    unfinished: TrainingAttempt? = null,
    onFailedAttempt: (TrainingAttempt) -> Unit = {},
    shared: SharedTower? = null,
    onPracticeReady: () -> Unit = {},
) {
    val context = LocalContext.current.applicationContext
    val deck = remember(order, course, localOnly) {
        TowerDeck(TrainingCatalog.phrases(context), order, course,
            practice = if (localOnly) TrainingCatalog.practice(context) else null)
    }
    val initial = remember { TowerProgress.restore(saved, start) }
    val replay = remember { replayFrom != null && replayFrom == saved && initial.over }
    var score by remember { mutableStateOf(if (replay) initial.anotherGame() else initial) }
    LaunchedEffect(Unit) {
        if (replay) onSaveProgress(score.step, score.save())
    }
    var paused by remember { mutableStateOf(false) }
    val audioPrefs = remember(context) {
        context.getSharedPreferences("tower_audio", android.content.Context.MODE_PRIVATE)
    }
    var sound by rememberSaveable { mutableStateOf(audioPrefs.getBoolean("sound", true)) }
    var music by rememberSaveable { mutableStateOf(audioPrefs.getBoolean("music", true)) }
    // Only explicit choices persist. Losing focus or unplugging headphones mutes this session.
    fun chooseSound(enabled: Boolean) {
        sound = enabled
        audioPrefs.edit().putBoolean("sound", enabled).apply()
    }
    fun chooseMusic(enabled: Boolean) {
        music = enabled
        val edit = audioPrefs.edit().putBoolean("music", enabled)
        if (enabled) {
            sound = true
            edit.putBoolean("sound", true)
        }
        edit.apply()
    }
    fun toggleSound() = chooseSound(!sound)
    var message by remember { mutableStateOf("") }
    var personalBest by remember { mutableIntStateOf(score.best) }
    var next by remember { mutableStateOf<TowerProgress?>(null) }
    fun checkpoint(value: TowerProgress) {
        onSaveProgress(value.step, value.save())
        score = value
        next = null
        paused = false
        message = ""
    }
    val closing = !localOnly && shared?.open != true
    if (score.over) {
        LaunchedEffect(closing, queued) { if (closing && queued == 0) onPracticeReady() }
        TowerResults(score, deck, onExit, localOnly = localOnly, pending = queued > 0,
            shared = shared) {
            personalBest = score.best
            checkpoint(score.anotherGame())
        }
        return
    }
    val decoder = remember(context) { PracticeDecoder(context, TrainingCatalog.profile.layout) }
    DisposableEffect(decoder) { onDispose { decoder.close() } }
    val audio = towerPlayer(sound && !paused, music) { sound = false }
    val step = score.step
    val task = step - (course?.offset ?: 0)
    val limit = if (course == null) TrainingCatalog.MAX_WORDS else TowerCourse.LIMIT
    val word = deck.target(step)
    val line = deck.phrase(step)
    // Only restore the draft present when this assignment opens. Ordinary
    // recomposition as the outbox changes must not replay old attempts twice.
    val resumed = remember(step) {
        unfinished?.takeIf { precise && !localOnly && it.step == task && it.edition == course?.revision }
    }
    val time = resumed?.windowMs ?: score.window(word.length)
    val timer = remember(step) { TowerTimer(time, resumed?.elapsedMs ?: 0) }
    var remainingUsed by remember(step) { mutableFloatStateOf(0f) }
    val expired by remember(step) { derivedStateOf { remainingUsed >= 1f } }
    var crossing by remember(step) { mutableFloatStateOf(0f) }
    var busy by remember(step) { mutableStateOf(false) }
    var holding by remember(step) { mutableStateOf(false) }
    var rejected by remember(step) { mutableStateOf(false) }
    var failures by remember(step) { mutableIntStateOf(resumed?.errors ?: 0) }
    var edited by remember(step) { mutableStateOf(false) }
    var typed by remember(step) { mutableStateOf("") }
    val tapClock = remember(step) { TapClock() }
    val trials = remember(step, localOnly) { if (localOnly || task >= limit) null else TowerTrials(time, precise, resumed) }
    var overflow by remember(step) { mutableStateOf(false) }
    var endRequested by remember(step) { mutableStateOf(false) }
    var tapStart by remember(step) { mutableIntStateOf(0) }
    var firstMode by remember(step) {
        mutableStateOf(resumed?.mode?.takeUnless { it == TrainingMode.SKIP })
    }
    val taps = remember(step) { ArrayList<GamePress>(word.length) }
    var firstRank by remember(step) {
        mutableStateOf(resumed?.trials?.firstOrNull {
            it.mode == TrainingMode.SWIPE && it.verdict <= TrainingTrial.EMPTY
        }?.rank)
    }
    fun recordTaps(attempt: GameTaps?) {
        if (taps.isEmpty() || trials == null) return
        val verdict = when {
            taps.size != word.length -> TrainingTrial.PARTIAL
            attempt == null -> TrainingTrial.INVALID
            !attempt.accepted -> TrainingTrial.MISSED
            attempt.slips > 0 -> TrainingTrial.ASSISTED
            else -> TrainingTrial.MATCHED
        }
        val input = if (taps.any { it.overlap }) TrainingMode.OVERLAP else TrainingMode.TAP
        trials.add(input, verdict, 0, taps.size, tapStart, taps.last().elapsed.toInt(), attempt?.sample)
    }
    fun clearTaps() {
        typed = ""
        taps.clear()
        tapClock.reset()
    }
    var method by remember(step) { mutableStateOf(resumed?.trials?.lastOrNull()?.mode ?: TrainingMode.SKIP) }
    // Finish a word already in progress after stage closure. Do not start a
    // new recording while the existing outbox is draining.
    val atBoundary = closing && (next != null || (!busy && !holding && taps.isEmpty() && trials?.hasAttempts != true))
    LaunchedEffect(atBoundary, queued) { if (atBoundary && queued == 0) onPracticeReady() }
    val backpressure = atBoundary || queued >= TrainingCatalog.MAX_PENDING ||
        (!localOnly && task >= limit && queued > 0)
    val blocked = paused || next!=null || busy || score.over || backpressure
    fun finish(hit: Boolean, assisted: Boolean = false) {
        if (next != null || step!=score.step || score.over) return
        if (!hit && taps.isNotEmpty()) recordTaps(null)
        val sample = firstMode
        val result = when {
            hit && failures == 0 && !edited && !assisted && (trials?.count ?: 0) <= 1 -> TrainingAttempt.SOLVED
            hit -> TrainingAttempt.CORRECTED
            sample != null -> TrainingAttempt.MISSED
            else -> TrainingAttempt.TIMEOUT
        }
        val now = SystemClock.uptimeMillis()
        timer.stop(now)
        val stats = score.stats.record(method, result, word.length, timer.activeMillis(now), firstRank)
        val advanced = if (result == TrainingAttempt.MISSED || endRequested && !hit) score.unrecognized()
            else score.turn(hit, clean = result == TrainingAttempt.SOLVED)
        val updated = advanced.copy(stats = stats)
        val after = if (endRequested) updated.finish() else updated
        val mode = sample ?: TrainingMode.SKIP
        val elapsed = timer.activeMillis(now).coerceAtMost(time)
        if (localOnly || task >= limit || trials == null) {
            onSaveProgress(after.step, after.save())
        } else {
            val packet = trials.packet()
            onSubmit(TrainingAttempt(task,packet.first,time,result,after.save(),mode,
                if (mode == TrainingMode.SWIPE) firstRank ?: 0 else 0,
                (failures + if (edited) 1 else 0).coerceAtMost(31),elapsed,build,course?.revision,packet.trials,packet.trace))
        }
        if (endRequested) {
            score=after
            paused=false
            return
        }
        next=after
        message=when {
            !hit && trials?.atCapacity == true -> "Достигнут предел попыток"
            result == TrainingAttempt.MISSED -> "Следующее слово"
            !hit -> "Время вышло"
            after.misses<score.misses -> "Жизнь вернулась!"
            assisted -> "Зачтено с исправлением"
            after.misses > 0 && after.chain > 0 -> "До новой жизни · ${after.chain} из ${TowerProgress.CLEAN_WORDS}"
            after.level>score.level -> "Уровень ${after.level} из ${TowerProgress.LEVELS}"
            else -> ""
        }
    }
    fun keepAttempt() {
        if (trials == null || busy || next != null) return
        if (trials.atCapacity) {
            finish(false)
        } else if (precise && trials.hasAttempts) {
            val packet = trials.packet()
            val mode = firstMode ?: TrainingMode.SKIP
            // This local snapshot is never a completed assignment. It cannot
            // be uploaded until finish() supplies the whole immutable series.
            onFailedAttempt(TrainingAttempt(task, packet.first, time,
                if (firstMode == null) TrainingAttempt.TIMEOUT else TrainingAttempt.MISSED,
                score.save(), mode, if (mode == TrainingMode.SWIPE) firstRank ?: 0 else 0,
                (failures + if (edited) 1 else 0).coerceAtMost(31),
                timer.activeMillis(SystemClock.uptimeMillis()).coerceAtMost(time),
                build, course?.revision, packet.trials, packet.trace))
        }
    }
    val timeout by rememberUpdatedState({ finish(false) })
    LaunchedEffect(step,blocked) {
        if(blocked) return@LaunchedEffect
        timer.resume(SystemClock.uptimeMillis())
        try {
            while (true) {
                remainingUsed = timer.fraction(SystemClock.uptimeMillis())
                if (remainingUsed >= 1f) break
                delay(40)
            }
        } finally { timer.stop(SystemClock.uptimeMillis()) }
    }
    // A gesture or the final press begun in time may finish. Holding a finger
    // must not freeze the time bar.
    LaunchedEffect(expired,blocked,holding) {
        if (expired && !blocked && !holding) timeout()
    }
    LaunchedEffect(step,holding) {
        if (holding) { delay(SWIPE_GRACE_MS.toLong());holding=false }
    }
    LaunchedEffect(step,failures) {
        if (failures>0) { rejected=true;delay(430);rejected=false }
    }
    LaunchedEffect(next, paused) {
        val after=next ?: return@LaunchedEffect
        if(paused) return@LaunchedEffect
        val success=after.cleared>score.cleared
        val cue=when {
            !success -> 0
            after.misses<score.misses || after.level>score.level -> 4
            else -> score.cleared%3+1
        }
        if(ValueAnimator.areAnimatorsEnabled()) {
            val duration=TowerMotion.duration(remainingUsed,success)
            val base=SystemClock.uptimeMillis()-(crossing*duration).toLong()
            val strike=if(success)TowerMotion.IMPACT else .01f
            while (crossing<1f) {
                withFrameNanos {
                    val now=((SystemClock.uptimeMillis()-base).toFloat()/duration).coerceIn(0f,1f)
                    if(crossing<strike && now>=strike) audio?.cue(cue)
                    crossing=now
                }
            }
        } else audio?.cue(cue)
        score=after
        next=null
    }
    fun pauseGame() {
        val now = SystemClock.uptimeMillis()
        timer.stop(now)
        tapClock.suspendAt(now)
        decoder.releaseContext()
        paused = true
        holding = false
    }
    fun resumeGame() {
        tapClock.resumeAt(SystemClock.uptimeMillis())
        paused = false
    }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { pauseGame() }
    BackHandler { if (paused) resumeGame() else pauseGame() }
    val shown=next ?: score
    if (paused) {
        // Keep the current word and clocks in this composition. Detach the
        // keyboard so the pause screen cannot receive or forward a gesture.
        TowerPause(shown, sound, sound && music, localOnly,
            onSound = ::chooseSound,
            onMusic = ::chooseMusic,
            onResume = ::resumeGame,
            onFinish = {
                if (next != null || firstMode == null && failures == 0 && taps.isEmpty() && trials?.hasAttempts != true) checkpoint((next ?: score).finish())
                else {
                    // Finish a submitted stroke once, even if its answer is still in flight.
                    endRequested = true
                    if (!busy) finish(false)
                }
            },
        ) { bounds ->
            TowerScene(score, next, deck, typed, rejected, { remainingUsed }, { crossing }, personalBest, bounds)
        }
        return
    }
    val feedback=when{
        atBoundary -> "Этап завершён · сохраняем итоги"
        backpressure -> "Ждём связи с сервером"
        overflow && rejected -> "Слишком длинный жест. Попробуйте ещё раз"
        rejected && firstMode == null -> "Попробуйте слово ещё раз"
        next!=null -> message
        else -> ""
    }
    Surface(color=MaterialTheme.colorScheme.surface,modifier=Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
            val keyboard: @Composable (Modifier)->Unit = { modifier ->
                TrainingKeyboard(
                    modifier,
                    strip = {
                        val offerSkip = failures > 0 && firstMode != null && typed.isEmpty() && !blocked && !holding
                        TowerWord(line, deck.position(step), rejected, feedback,
                            suggestSwipe = score.suggestSwipe && typed.isEmpty() && !holding && !busy && next == null,
                            onSkip = if (offerSkip) ({ finish(false) }) else null)
                    },
                    targetStep = step.takeUnless { blocked || (expired && !holding) },
                    onContact = { count ->
                        holding = count > 0 && !blocked && (!expired || holding)
                    },
                    onCancelled = { count, down, duration, exceeded ->
                        if (!blocked && next == null) {
                            if (taps.isNotEmpty()) {
                                recordTaps(null)
                                clearTaps()
                                edited = true
                            }
                            val reason = if (exceeded) TrainingTrial.OVERFLOW else TrainingTrial.CANCELLED
                            trials?.add(TrainingMode.SWIPE, reason, 0, count, timer.activeMillis(down), duration)
                            overflow = exceeded
                            if (exceeded) failures++
                            keepAttempt()
                        }
                    },
                    onSwipe = { trace, bounds ->
                        if (!blocked) {
                            method = TrainingMode.SWIPE
                            if (taps.isNotEmpty()) {
                                edited = true
                                recordTaps(null)
                                clearTaps()
                            }
                            val input=TrainingInput(bounds)
                            val started = timer.activeMillis(trace.first().time.toLong())
                            val duration = (trace.last().time - trace.first().time).toInt()
                            overflow = false
                            val motion = input.swipeSample(trace, time + SWIPE_GRACE_MS, precise || localOnly)
                            if (motion == null) {
                                val verdict = if (duration in 80..(time + SWIPE_GRACE_MS)) TrainingTrial.INVALID
                                    else TrainingTrial.TIMING
                                trials?.add(method, verdict, 0, trace.size, started, duration)
                                failures++
                                keepAttempt()
                            } else {
                                timer.stop(SystemClock.uptimeMillis())
                                busy=true
                                val currentStep=step
                                if (firstMode == null) firstMode = motion.mode
                                decoder.read(trace,bounds,deck.context(step)) { choices ->
                                    if (score.step==currentStep && next==null && !score.over) {
                                        busy=false
                                        val rank=choices.take(3).indexOfFirst { TrainingCatalog.profile.normalize(it) == word } + 1
                                        if (firstRank == null) firstRank=rank
                                        val verdict = when {
                                            rank>0 -> TrainingTrial.MATCHED
                                            input.follows(word,motion.points) -> TrainingTrial.ASSISTED
                                            choices.isEmpty() -> TrainingTrial.EMPTY
                                            else -> TrainingTrial.MISSED
                                        }
                                        trials?.add(motion.mode, verdict, rank, trace.size, started, duration, motion)
                                        when {
                                            rank>0 -> finish(true)
                                            verdict == TrainingTrial.ASSISTED -> finish(true,assisted=true)
                                            else -> {
                                                failures++
                                                if (endRequested) finish(false)
                                                else {
                                                    keepAttempt()
                                                    if (next == null && !paused && !backpressure) timer.resume(SystemClock.uptimeMillis())
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    },
                    onDelete = {
                        if (!blocked && next == null && taps.isNotEmpty()) {
                            if (taps.size == 1) recordTaps(null)
                            taps.removeAt(taps.lastIndex)
                            typed = typed.dropLast(1)
                            if (taps.isEmpty()) tapClock.reset()
                            edited = true
                            keepAttempt()
                        }
                    },
                    onTap = { point, bounds, overlap ->
                        if (!blocked && !busy && next == null && taps.size < word.length) {
                            val input = TrainingInput(bounds)
                            val letter = input.letter(point)
                            if (letter != null) {
                                method = if (overlap) TrainingMode.OVERLAP else TrainingMode.TAP
                                val now = point.time.toLong()
                                if (taps.isEmpty()) tapStart = timer.activeMillis(now)
                                tapClock.mark(now)
                                taps.add(GamePress(point, tapClock.elapsed(now), overlap))
                                typed += letter
                                rejected = false
                                if (taps.size < word.length) {
                                    audio?.letter(taps.size)
                                } else {
                                    val attempt = input.wholeWord(word, taps, precise)
                                    recordTaps(attempt)
                                    if (attempt != null && firstMode == null) firstMode = attempt.sample.mode
                                    if (attempt?.accepted == true) {
                                        finish(true, assisted = attempt.slips > 0)
                                    } else {
                                        clearTaps()
                                        failures++
                                        keepAttempt()
                                    }
                                }
                            }
                        }
                    },
                )
            }
            // The unweighted keyboard measures first. Only the scene yields space
            // to the chosen key height, number row, strip and bottom inset.
            Column(Modifier.fillMaxSize()) {
                BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                    val scene: @Composable (Modifier) -> Unit = { bounds ->
                        TowerScene(score,next,deck,typed,rejected,{remainingUsed},{crossing},personalBest,bounds)
                    }
                    TowerSky(score.cleared / 20,Modifier.matchParentSize())
                    if (maxHeight < 260.dp && maxWidth >= 600.dp) {
                        Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.width(320.dp)) { TowerHeader(shown, sound, ::toggleSound, ::pauseGame) }
                            scene(Modifier.weight(1f).fillMaxHeight())
                        }
                    } else {
                        Column(Modifier.fillMaxSize()) {
                            TowerHeader(shown, sound, ::toggleSound, ::pauseGame)
                            scene(Modifier.weight(1f).fillMaxWidth())
                        }
                    }
                }
                keyboard(Modifier.fillMaxWidth())
            }
        }
    }
}
