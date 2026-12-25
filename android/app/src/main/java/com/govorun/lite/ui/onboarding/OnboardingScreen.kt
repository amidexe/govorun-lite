package com.govorun.lite.ui.onboarding

import androidx.compose.ui.res.vectorResource
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.activity.compose.BackHandler
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.adamglin.PhosphorIcons
import com.adamglin.phosphoricons.Regular
import com.adamglin.phosphoricons.regular.CheckCircle
import com.adamglin.phosphoricons.regular.Clock
import com.adamglin.phosphoricons.regular.PersonArmsSpread
import com.adamglin.phosphoricons.regular.XCircle
import com.govorun.lite.R
import com.govorun.lite.util.DictationSurface
import com.product.ui.FeedCard
import com.product.ui.ProductDivider
import com.product.ui.ProductTokens
import com.product.ui.ProductWizardShell
import com.product.ui.SettingsLinkRow

@Composable
fun OnboardingScreen(
    state: OnboardingState,
    onBack: () -> Unit,
    onContinue: () -> Unit,
    onTry: () -> Unit,
    onAppSettings: () -> Unit,
    onAccessibility: () -> Unit,
    onBattery: () -> Unit,
    onRecordingMode: (String) -> Unit,
    onSurface: (DictationSurface) -> Unit,
    onEnableKeyboard: () -> Unit,
    onSelectKeyboard: () -> Unit,
    onTryImprovement: (() -> Unit)? = null,
    improvementAction: String = "Войти и попробовать",
) {
    val surfaceStep = state.step == OnboardingStep.DICTATION_SURFACE
    // Keep the entry page when Android changes the active IME during setup.
    val first = rememberSaveable(state.step, state.keyboardOnlySetup) {
        if (state.directSetup) SurfacePage.SETUP else SurfacePage.CHOICE
    }
    var inputPage by rememberSaveable(state.step) { mutableStateOf(first) }
    var visitedSetup by rememberSaveable(state.step) { mutableStateOf(false) }
    val offer = onTryImprovement != null
    val next = state.nextSurfaceSetup
    val page = when {
        inputPage == SurfacePage.IMPROVEMENT && !offer -> first
        inputPage == SurfacePage.CHOICE && state.keyboardOnlySetup -> SurfacePage.SETUP
        else -> inputPage
    }
    LaunchedEffect(surfaceStep, state.keyboardOnlySetup, state.canContinue, offer) {
        if (surfaceStep && state.keyboardOnlySetup && state.canContinue) {
            if (offer) inputPage = SurfacePage.IMPROVEMENT else onContinue()
        }
    }
    LaunchedEffect(surfaceStep, page, next) {
        if (surfaceStep && inputPage == SurfacePage.IMPROVEMENT && next != null) {
            visitedSetup = true
            inputPage = SurfacePage.SETUP
        }
    }
    val includeSetup = first == SurfacePage.CHOICE && (next != null || state.surface == null || visitedSetup)
    val steps = state.steps
    val total = steps.size + if (OnboardingStep.DICTATION_SURFACE in steps) {
        (if (includeSetup) 1 else 0) + (if (offer) 1 else 0)
    } else 0
    val index = when {
        surfaceStep -> steps.indexOf(state.step) + 1 + when (page) {
            SurfacePage.CHOICE -> 0
            SurfacePage.SETUP -> if (first == SurfacePage.SETUP) 0 else 1
            SurfacePage.IMPROVEMENT -> if (includeSetup) 2 else 1
        }
        state.keyboardInvitation -> total
        else -> steps.indexOf(state.step) + 1
    }
    val back: () -> Unit = {
        when {
            !surfaceStep || page == first -> onBack()
            page == SurfacePage.IMPROVEMENT && visitedSetup -> inputPage = SurfacePage.SETUP
            else -> { inputPage = first; visitedSetup = false }
        }
    }
    BackHandler(enabled = surfaceStep && page != first, onBack = back)
    val permissionPage = state.step == OnboardingStep.TRY_IT && state.permissionOnly
    val needsPermission = permissionPage && !state.canContinue
    val systemAction = next.takeIf { surfaceStep && page == SurfacePage.SETUP }
    val label = when {
        needsPermission -> if (state.micDenied) "Открыть настройки" else "Разрешить"
        systemAction != null -> systemAction.actionLabel
        index == total -> stringResource(R.string.action_done)
        else -> stringResource(R.string.action_next)
    }
    ProductWizardShell(
        step = index, totalSteps = total,
        canContinue = when {
            !surfaceStep -> needsPermission || state.canContinue
            page == SurfacePage.IMPROVEMENT -> offer
            else -> state.surface != null
        },
        continueLabel = label, onBack = back,
        onContinue = {
            when {
                needsPermission -> if (state.micDenied) onAppSettings() else onTry()
                !surfaceStep -> onContinue()
                page == SurfacePage.IMPROVEMENT -> onContinue()
                page == SurfacePage.CHOICE && next != null -> {
                    visitedSetup = true
                    inputPage = SurfacePage.SETUP
                }
                systemAction == SurfaceSetup.ACCESSIBILITY || systemAction == SurfaceSetup.RECONNECT_BIRD ||
                    systemAction == SurfaceSetup.DISABLE_SHORTCUT -> onAccessibility()
                systemAction == SurfaceSetup.ENABLE_OTHER || systemAction == SurfaceSetup.ENABLE_GOVORUN -> onEnableKeyboard()
                systemAction != null -> onSelectKeyboard()
                offer -> inputPage = SurfacePage.IMPROVEMENT
                else -> onContinue()
            }
        },
        secondaryAction = when {
            surfaceStep && page == SurfacePage.SETUP && state.keyboardSelected &&
                (next == SurfaceSetup.ENABLE_OTHER || next == SurfaceSetup.PICK_OTHER) -> ({
                TextButton(onClick = { onSurface(DictationSurface.KEYBOARD) }) { Text("Вернуться к клавиатуре Говоруна") }
            })
            else -> null
        },
    ) {
        when (state.step) {
            OnboardingStep.WELCOME -> WelcomeStep()
            OnboardingStep.TRY_IT -> if (permissionPage) OnboardingPage {
                OnboardingHero("Доступ к микрофону", if (state.micGranted) "Доступ разрешён. Можно диктовать."
                    else if (state.canDeferMicrophone) "Печатать уже можно. Для диктовки нажмите на птичку на клавиатуре."
                    else if (state.micDenied) "В настройках приложения откройте «Разрешения» и разрешите доступ к микрофону."
                    else "Разрешите Говоруну использовать микрофон для диктовки.")
            } else TryStep(state, onTry, onAppSettings)
            OnboardingStep.DICTATION_SURFACE -> DictationSurfaceStep(page, state, onSurface, improvementAction, onTryImprovement)
            OnboardingStep.ACCESSIBILITY -> AccessibilityStep(state, onAccessibility)
            OnboardingStep.BATTERY -> BatteryStep(state, onBattery)
            OnboardingStep.RECORDING_MODE -> RecordingModeStep(state.recordingMode, onRecordingMode)
        }
    }
}

/** One step as Echo lays it out: a hero on top, then cards and notes with even gaps. */
@Composable
internal fun OnboardingPage(content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Spacer(Modifier.height(12.dp))
        content()
    }
}

/** A large title and a quiet centred line, as at the top of every Echo step, under an optional picture. */
@Composable
internal fun OnboardingHero(
    title: String,
    body: String?,
    visual: (@Composable () -> Unit)? = null,
) {
    Column(
        Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(ProductTokens.Spacing.Lg),
    ) {
        visual?.let {
            it()
            Spacer(Modifier.height(4.dp))
        }
        Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
        body?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** The app icon itself on the first step, as Echo shows its own: the white release tile with the bird, in debug too. */
@Composable
internal fun GovorunArt() {
    val shape = RoundedCornerShape(24.dp)
    Box(
        Modifier
            .size(104.dp)
            .clip(shape)
            .background(Color.White)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape),
        contentAlignment = Alignment.Center,
    ) {
        // The adaptive foreground is drawn for a 108 dp canvas with a 72 dp safe zone, so it is scaled by 1.5.
        Image(painterResource(R.drawable.ic_launcher_foreground), contentDescription = null, modifier = Modifier.requiredSize(156.dp))
    }
}

@Composable
private fun WelcomeStep() = OnboardingPage {
    OnboardingHero(stringResource(R.string.onb_welcome_title), stringResource(R.string.onb_welcome_body)) { GovorunArt() }
}

@Composable
private fun TryStep(
    state: OnboardingState,
    onTry: () -> Unit,
    onAppSettings: () -> Unit,
) = OnboardingPage {
    val status = when {
        state.recording -> stringResource(R.string.onb_try_tap_to_stop)
        state.canDeferMicrophone && state.micDenied -> "Для набора нажмите «Далее». Для диктовки разрешите микрофон в настройках Android."
        state.canDeferMicrophone -> "Для набора нажмите «Далее». Для диктовки нажмите на птичку ещё раз."
        !state.micGranted && state.micDenied -> "Разрешите микрофон в настройках Android."
        !state.micGranted && state.micDeclined -> "Нажмите на птичку, чтобы снова запросить доступ."
        state.micGranted && !state.modelReady -> stringResource(R.string.onb_try_preparing)
        state.transcript.isNotBlank() -> null
        else -> "Нажмите на птичку и скажите фразу."
    }
    val colors = MaterialTheme.colorScheme
    OnboardingHero(stringResource(R.string.onb_try_title), null)
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(ProductTokens.Spacing.Md)) {
        FilledIconButton(
            onClick = if (!state.micGranted && state.micDenied) onAppSettings else onTry,
            enabled = !state.micGranted || state.modelReady,
            modifier = Modifier.size(80.dp),
            colors = if (state.recording) IconButtonDefaults.filledIconButtonColors(
                containerColor = colors.error, contentColor = colors.onError,
            ) else IconButtonDefaults.filledIconButtonColors(),
        ) {
            Icon(ImageVector.vectorResource(R.drawable.ic_bird_24), when {
                state.recording -> "Остановить запись"
                !state.micGranted && state.micDenied -> "Открыть настройки микрофона"
                else -> "Начать диктовку"
            }, Modifier.size(40.dp))
        }
        status?.let { Text(it, style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant, textAlign = TextAlign.Center) }
    }
    com.product.ui.SettingsSection {
        Text(state.transcript.ifBlank { stringResource(R.string.onb_try_result_placeholder) },
            Modifier.fillMaxWidth().padding(ProductTokens.Settings.RowInset).heightIn(min = 112.dp),
            style = MaterialTheme.typography.bodyLarge,
            color = if (state.transcript.isBlank()) colors.onSurfaceVariant else colors.onSurface)
    }
    if (state.transcript.isNotBlank()) {
        Text("Отлично, получилось!", Modifier.fillMaxWidth(), style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center, color = colors.primary)
    }
}

// Every step is a title over one card of the same rows as Settings and the home «Нужно настроить» card: the action
// is a row with a chevron, and a done step turns it into a green row, as the home «Всё готово» card.
@Composable
private fun AccessibilityStep(
    state: OnboardingState,
    onAccessibility: () -> Unit,
) = OnboardingPage {
    OnboardingHero(stringResource(R.string.onb_accessibility_title), stringResource(R.string.onb_accessibility_body_pending))
    FeedCard {
        Column {
            if (state.accessibilityReady) {
                OnboardingChecklistRow(PhosphorIcons.Regular.CheckCircle, "Говорун включён", successColor())
            } else {
                SettingsLinkRow(
                    PhosphorIcons.Regular.PersonArmsSpread,
                    "Включите Говоруна",
                    "Чтобы вставлять текст в активное поле",
                    onClick = onAccessibility,
                )
                ProductDivider()
                // Which service to switch on and which to leave off: the colours guard against picking the wrong one.
                OnboardingChecklistRow(PhosphorIcons.Regular.CheckCircle, stringResource(R.string.onb_accessibility_do_row), successColor())
                OnboardingChecklistRow(PhosphorIcons.Regular.XCircle, stringResource(R.string.onb_accessibility_dont_row), MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
private fun BatteryStep(
    state: OnboardingState,
    onBattery: () -> Unit,
) = OnboardingPage {
    OnboardingHero(stringResource(R.string.onb_battery_title), stringResource(R.string.onb_battery_body))
    FeedCard {
        if (state.batteryReady) {
            OnboardingChecklistRow(PhosphorIcons.Regular.CheckCircle, "Работа в фоне разрешена", successColor())
        } else {
            SettingsLinkRow(PhosphorIcons.Regular.Clock, "Разрешите работу в фоне", "Для стабильной диктовки", onClick = onBattery)
        }
    }
    if (!state.batteryReady) {
        OnboardingNote(stringResource(R.string.onb_battery_skip_note), TextAlign.Start)
    }
}

/** Green as on the home «Всё готово» card: the monochrome primary would make it plain white or black. */
@Composable
private fun successColor(): Color =
    if (MaterialTheme.colorScheme.background.luminance() > 0.5f) ProductTokens.Color.Success else ProductTokens.Color.SuccessDark

/** A settings-style row whose icon and text carry the meaning in colour. */
@Composable
private fun OnboardingChecklistRow(
    icon: ImageVector,
    text: String,
    color: Color,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ProductTokens.Size.Row)
            .padding(horizontal = ProductTokens.Spacing.Section, vertical = ProductTokens.Spacing.Md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp), tint = color)
        Spacer(Modifier.width(ProductTokens.Spacing.Lg))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = color)
    }
}

@Composable
internal fun OnboardingNote(
    value: String,
    textAlign: TextAlign,
) {
    Text(
        value,
        modifier = Modifier.fillMaxWidth(),
        style = MaterialTheme.typography.bodySmall,
        textAlign = textAlign,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
