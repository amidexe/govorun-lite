package com.govorun.lite.ui

import android.content.pm.ActivityInfo
import android.os.Bundle
import com.govorun.lite.BuildConfig
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.govorun.lite.account.GovorunAccountRepository
import com.govorun.lite.network.NetworkPolicy
import com.govorun.lite.training.*
import com.govorun.lite.ui.design.GovorunTheme
import com.adamglin.PhosphorIcons
import com.adamglin.phosphoricons.Regular
import com.adamglin.phosphoricons.regular.CaretDown
import com.adamglin.phosphoricons.regular.CaretUp
import ru.govorun.keyboard.ui.TowerHome
import ru.govorun.keyboard.ui.TowerHistory
import ru.govorun.keyboard.ui.TrainingCatalog
import ru.govorun.keyboard.ui.WordTowerScreen

class TypingGameActivity:ComponentActivity() {
    private lateinit var game: GameController
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        val access=GameAccess(applicationContext)
        if(!access.eligible()){finish();return}
        // Keep the phone's familiar typing width. Larger screens and split
        // windows can fit the board without forcing the host to rotate.
        if (!isInMultiWindowMode && resources.configuration.smallestScreenWidthDp < 600) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        enableEdgeToEdge()
        game=GameController(lifecycleScope,GameStore(applicationContext,access),
            GameConnection(applicationContext,access),access,::finish)
        setContent {
            val account by GovorunAccountRepository.state.collectAsStateWithLifecycle()
            val network by NetworkPolicy.choice(applicationContext).collectAsStateWithLifecycle()
            LaunchedEffect(account.signedIn,account.sessionGeneration,account.accountId,account.deletingAccount,
                network?.offline, network?.noNetworkInRoaming) {
                game.networkChanged()
            }
            GovorunTheme {
                TrainingHost(game)
            }
        }
    }
    override fun onResume() {super.onResume();if(::game.isInitialized)game.foreground()}
    override fun onStop(){if(::game.isInitialized)game.background();super.onStop()}
}

@Composable
internal fun TrainingHost(game:GameController){
    var replayFrom by remember { mutableStateOf<String?>(null) }
    val offer=game.assignment
    val current=game.queue
    val order = current?.local?.order ?: offer?.order
    val issue=game.error
    when {
        issue!=null -> {
            BackHandler(onBack=game::leave)
            var discard by remember { mutableStateOf(false) }
            if (discard) {
                AlertDialog(onDismissRequest = { discard = false }, title = { Text("Перейти к игре на телефоне?") },
                    text = { Text("Заданий без подтверждения от сервера — ${game.blockedUploads}. Их касания будут удалены с телефона. Набранные очки сохранятся.") },
                    confirmButton = { TextButton(onClick = game::discardPendingAndPractice) { Text("Удалить и продолжить") } },
                    dismissButton = { TextButton(onClick = { discard = false }) { Text("Отмена") } })
                return
            }
            AlertDialog(onDismissRequest=game::leave,title={Text("Тренажёр печати")},text={
                Column {
                    Text(issue)
                    if (game.blockedUploads > 0) {
                        Text("Заданий без подтверждения — ${game.blockedUploads}.")
                        TextButton(onClick = { discard = true }) { Text("Играть только на телефоне") }
                    }
                }
            },
                confirmButton = {
                    if (game.retryAllowed) TextButton(onClick = game::retry) { Text("Повторить") }
                    else TextButton(onClick = game::leave) { Text("Понятно") }
                },
                dismissButton = {
                    if (game.retryAllowed) TextButton(onClick = game::leave) { Text("Выйти") }
                })
        }
        game.withdrawn -> AlertDialog(onDismissRequest=game::leave,title={Text("Данные удалены")},
            text={Text("Результаты игры удалены с сервера и телефона.")},
            confirmButton={TextButton(onClick=game::leave){Text("Готово")}})
        current != null && order != null && !game.switchingCourse -> key(current.course?.revision, current.course?.page) {
            WordTowerScreen(BuildConfig.VERSION_CODE, order, current.playStep, current.score, if (current.pauseInput || offer?.precise == false) TrainingCatalog.MAX_PENDING else current.pending.size,
                game::submit, game::leave, game::saveProgress, replayFrom,
                localOnly = current.local != null, precise = offer?.precise == true, course = current.course,
                unfinished = current.draft, onFailedAttempt = game::rememberFailure,
                shared = game.tower,
                onPracticeReady = game::finishCollection)
        }
        else -> TrainingInvitation(game.entering, { replay, share ->
            replayFrom = replay
            game.join(replay, share)
        }, game::erase, game::leave, game::preview)
    }
}

@Composable
internal fun TrainingInvitation(
    loading:Boolean,
    start:(String?,Boolean)->Unit,
    erase:()->Unit,
    close:()->Unit,
    preview:suspend ()->SavedGame?,
) {
    var details by rememberSaveable { mutableStateOf(false) }
    var history by rememberSaveable { mutableStateOf(false) }
    var confirm by rememberSaveable { mutableStateOf(false) }
    var unreadable by remember { mutableStateOf(false) }
    var reading by remember { mutableStateOf(true) }
    val stored by produceState<SavedGame?>(null) {
        try { value = preview() } catch (_: java.io.IOException) { unreadable = true }
        finally { reading = false }
    }
    val saved = stored
    if (history && saved != null) {
        TowerHistory(saved.step, saved.score) { history = false }
        return
    }
    val replay = remember(saved) { saved?.takeIf { TrainingCatalog.canReplay(it.step, it.score) } }
    val action = when {
        saved == null -> "Играть"
        saved.closedStage != null -> if (replay != null) "Тренироваться ещё" else "Продолжить тренировку"
        replay != null -> "Сыграть ещё"
        else -> "Продолжить"
    }
    var help by rememberSaveable { mutableStateOf(false) }
    BackHandler(onBack = close)
    TowerHome(
        action = action, busy = loading || reading, onPlay = { start(replay?.score, saved?.localOnly != true) },
        onExit = close, onHelp = { help = true }, onData = { details = true },
        onHistory = if (saved != null && saved.step > 0) ({ history = true }) else null,
        localOnly = saved?.localOnly == true, completed = saved?.closedStage,
    )
    if (help) GameSheet("Как играть", { help = false }) {
        Text("Проведи пальцем по буквам или нажимай их по одной. Верное слово добавит этаж.")
        Text("Промах? Повтори слово или нажми «Дальше». Жизнь сгорает только по таймеру. Три точных слова подряд вернут одну жизнь.")
        Text("Вместе строим по этажу за каждое принятое задание. Промахи тоже помогают. Повторы считаются один раз.")
    }
    if (details) GameSheet("Данные игры", { details = false }) {
        if (saved?.localOnly == true) {
            Text("Новые касания не отправляются.")
        } else {
            Text("Игровые касания могут помочь улучшить свайп и набор по буквам. Вне игры ввод не записывается.")
            Text("Отправляются задание, способ ввода, координаты и время касаний, результаты всех попыток и версия приложения. Для отменённых и неполных жестов — только отметка о попытке.")
            Text("После завершения этапа новые касания не отправляются.")
        }
        var storage by rememberSaveable { mutableStateOf(false) }
        TextButton(onClick = { storage = !storage }, modifier = Modifier.fillMaxWidth()) {
            Text("Хранение записей")
            Spacer(Modifier.width(6.dp))
            Icon(if (storage) PhosphorIcons.Regular.CaretUp else PhosphorIcons.Regular.CaretDown,
                if (storage) "Свернуть" else "Развернуть")
        }
        if (storage) {
            Text("Партии одного аккаунта связаны кодом участника. В записях нет имени, почты или переписки.")
            Text("До отправки записи зашифрованы на телефоне. Выход из аккаунта приостанавливает отправку.")
            Text("Срок хранения не ограничен. Записи и резервные копии зашифрованы. С этого телефона можно удалить записи его партий.")
            if (unreadable) {
                Text("Не удалось прочитать данные на телефоне. Для удаления записей напишите в поддержку.",
                    color = MaterialTheme.colorScheme.error)
            }
            if (saved != null || unreadable) {
                TextButton(onClick = { confirm = true }, enabled = !loading) { Text("Удалить данные игры") }
            }
        }
    }
    if (confirm) {
        AlertDialog(onDismissRequest = { confirm = false }, title = { Text("Удалить все партии?") },
            text = { Text("С телефона исчезнут прогресс и рекорды. С сервера удалятся касания и результаты всех партий этой игры. Аккаунт и общая статистика сохранятся.") },
            confirmButton = { TextButton(onClick = { confirm = false; details = false; erase() }) { Text("Удалить") } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Отмена") } })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GameSheet(title: String, onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp)
            .padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(title, style = MaterialTheme.typography.headlineSmall)
            content()
            TextButton(onClick = onClose, modifier = Modifier.align(Alignment.End)) { Text("Понятно") }
        }
    }
}
