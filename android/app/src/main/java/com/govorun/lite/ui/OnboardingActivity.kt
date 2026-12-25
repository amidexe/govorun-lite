package com.govorun.lite.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.database.ContentObserver
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import com.govorun.lite.ui.onboarding.isBatteryAllowed
import com.govorun.lite.ui.onboarding.requestBattery
import android.provider.Settings
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.govorun.lite.diagnostics.AppLifecycleDiagnostics
import com.govorun.lite.account.GovorunAccountRepository
import com.govorun.lite.model.GigaAmModel
import com.govorun.lite.stats.AndroidStatsRecorder
import com.govorun.lite.stats.StatsStore
import com.govorun.lite.storage.GovorunPreferences
import com.govorun.lite.transcriber.OfflineTranscriber
import com.govorun.lite.transcriber.VadRecorder
import com.govorun.lite.ui.design.GovorunTheme
import com.govorun.lite.ui.onboarding.readInputSetup
import com.govorun.lite.ui.onboarding.OnboardingScreen
import com.govorun.lite.ui.onboarding.OnboardingState
import com.govorun.lite.ui.onboarding.OnboardingSavedState as Saved
import com.govorun.lite.ui.onboarding.parseOnboardingStep
import com.govorun.lite.ui.onboarding.OnboardingStep
import com.govorun.lite.ui.onboarding.SurfaceSetup
import com.govorun.lite.ui.onboarding.onboardingTrialAvailable
import com.govorun.lite.ui.onboarding.nextSurfaceSetup
import com.govorun.lite.service.LiteAccessibilityService
import com.govorun.lite.util.AccessibilityHelper
import com.govorun.lite.util.DictationSurface
import com.govorun.lite.util.HomePreferences
import com.govorun.lite.util.DictationSurfaceSettings
import com.govorun.lite.util.StorageKeys
import com.govorun.lite.util.RecordingModePrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class OnboardingActivity : AppCompatActivity() {
    private val preferences by lazy { GovorunPreferences.of(this, StorageKeys.PREFS_FILE) }
    private val replay by lazy { intent.getBooleanExtra(EXTRA_REPLAY, false) }
    private val upgradeImprovement = UpgradeImprovementSetup(this) { nextStep() }
    private var replayInitialSurface: DictationSurface? = null
    private var state = androidx.compose.runtime.mutableStateOf(OnboardingState())
    private var recorder: VadRecorder? = null
    private var recordStartMs = 0L
    private var pendingSurfaceSetup: SurfaceSetup? = null
    private var returnedSurfaceSetup: SurfaceSetup? = null
    private var waitingForKeyboardPicker = false
    private var surfaceSetupLostFocus = false
    private val inputMethodObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) = refreshSetup()
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val needsSettings = !granted && !shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)
        HomePreferences.setMicrophoneSettingsRequired(this, needsSettings)
        if (granted) HomePreferences.deferMicrophone(this, false)
        update { copy(micGranted = granted, micDenied = needsSettings, micDeclined = !granted) }
        if (granted && !state.value.permissionOnly) startRecording()
    }
    private val surfaceSettingsLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { finishSurfaceSetup() }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        upgradeImprovement.resumeAfterLogin = savedInstanceState?.getBoolean(EXTRA_CONTINUE_IMPROVEMENT)
            ?: intent.getBooleanExtra(EXTRA_CONTINUE_IMPROVEMENT, false)
        val recovery = intent.getBooleanExtra(EXTRA_RECOVERY, false)
        val switchSurface = !replay && intent.getBooleanExtra(EXTRA_SWITCH_SURFACE, false)
        val keyboardInvitation = switchSurface && intent.getBooleanExtra(EXTRA_TRY_KEYBOARD, false)
        if (preferences.getBoolean(KEY_ONBOARDING_DONE, false) && !recovery && !switchSurface && !replay) {
            startActivity(MainActivity.homeIntent(this)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            finish()
            return
        }
        val includeMic = savedInstanceState?.getBoolean(Saved.MIC) ?: (!hasMicPermission() || replay)
        val step = when {
            keyboardInvitation -> OnboardingStep.DICTATION_SURFACE
            switchSurface -> if (includeMic) OnboardingStep.TRY_IT else OnboardingStep.DICTATION_SURFACE
            recovery && !replay -> recoveryStep()
            else -> {
                val savedStep = if (replay) savedInstanceState?.getString(KEY_STEP) else preferences.getString(KEY_STEP, null)
                runCatching { parseOnboardingStep(savedStep) }.getOrDefault(OnboardingStep.WELCOME)
            }
        }
        val currentSurface = DictationSurfaceSettings.current(this)
        val birdServiceEnabled = AccessibilityHelper.isLiteServiceEnabled(this)
        val initialSurface = when {
            keyboardInvitation -> DictationSurface.KEYBOARD
            (switchSurface || recovery) && DictationSurfaceSettings.needsChoice(this, currentSurface, birdServiceEnabled) ->
                DictationSurface.KEYBOARD
            switchSurface || recovery || replay || birdServiceEnabled -> currentSurface
            else -> DictationSurface.KEYBOARD
        }
        if (replay) replayInitialSurface = savedInstanceState?.getString(Saved.REPLAY_INITIAL_SURFACE)
            ?.let(DictationSurface::valueOf) ?: initialSurface
        val draft = savedInstanceState?.getString(Saved.SURFACE)
            ?: preferences.getString(KEY_SURFACE_DRAFT, null).takeUnless { switchSurface || recovery || replay }
        val deferred = !hasMicPermission() && !recovery && !switchSurface && !replay &&
            HomePreferences.microphoneDeferred(this)
        val keyboardOnlySetup = deferred || !DictationSurfaceSettings.supportsFloatingBird(this)
        val surface = if (keyboardOnlySetup) DictationSurface.KEYBOARD
            else DictationSurface.entries.firstOrNull { it.name == draft } ?: initialSurface
        val needsTrial = !switchSurface && !recovery && !replay &&
            step == OnboardingStep.DICTATION_SURFACE && includeMic && !preferences.getBoolean(KEY_TRIAL_CONTINUED, false)
        val initialStep = if (needsTrial) OnboardingStep.TRY_IT else step
        val initial = readState(initialStep).copy(
            switchSurface = switchSurface,
            keyboardInvitation = keyboardInvitation,
            includeMicrophone = includeMic, repairing = recovery, replay = replay,
            micDeclined = savedInstanceState?.getBoolean(Saved.MIC_DECLINED) == true ||
                shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO),
            microphoneDeferred = deferred,
            keyboardOnlySetup = keyboardOnlySetup,
            surface = surface,
            recordingMode = savedInstanceState?.getString(Saved.RECORDING_MODE)
                ?: RecordingModePrefs.onboardingChoice(this),
        )
        val route = initial.copy(repairInput = savedInstanceState?.getBoolean(Saved.REPAIR_INPUT) ?: (initial.nextSurfaceSetup != null))
        val restored = savedInstanceState?.getString(KEY_STEP)?.let { runCatching { OnboardingStep.valueOf(it) }.getOrNull() }
        val entry = (restored ?: initialStep).takeIf { it in route.steps } ?: route.steps.firstOrNull()
        if (entry == null) { finish(); return }
        state.value = route.copy(step = entry)
        pendingSurfaceSetup = SurfaceSetup.entries.firstOrNull { it.name == savedInstanceState?.getString(Saved.PENDING_SETUP) }
        returnedSurfaceSetup = SurfaceSetup.entries.firstOrNull { it.name == savedInstanceState?.getString(Saved.RETURNED_SETUP) }
        waitingForKeyboardPicker = savedInstanceState?.getBoolean(Saved.WAITING_FOR_PICKER) == true
        surfaceSetupLostFocus = savedInstanceState?.getBoolean(Saved.SETUP_LOST_FOCUS) == true
        val improvementPending = HomePreferences.improvementIntroductionPending(this)
        setContent {
            GovorunTheme {
                val offerTrial = !recovery && (improvementPending || replay) && (!switchSurface || keyboardInvitation)
                if (keyboardInvitation && upgradeImprovement.showConsent()) return@GovorunTheme
                OnboardingScreen(
                    state = state.value,
                    onBack = ::previousStep,
                    onContinue = { nextStep() },
                    onTry = ::tryMicrophone,
                    onAppSettings = ::openAppSettings,
                    onAccessibility = {
                        if (state.value.step == OnboardingStep.DICTATION_SURFACE)
                            launchSurfaceSettings(AccessibilityHelper.buildOpenAccessibilityIntent(this))
                        else AccessibilityHelper.openAccessibilitySettings(this)
                    },
                    onBattery = ::requestBattery,
                    onRecordingMode = { mode -> update { copy(recordingMode = mode) } },
                    onSurface = ::chooseSurface,
                    onEnableKeyboard = {
                        val forGovorun = state.value.nextSurfaceSetup == SurfaceSetup.ENABLE_GOVORUN
                        launchSurfaceSettings(DictationSurfaceSettings.enableKeyboardIntent(this, forGovorun), allowFallback = true)
                    },
                    onSelectKeyboard = ::showKeyboardPicker,
                    onTryImprovement = if (offerTrial && onboardingTrialAvailable(keyboardInvitation)) ({
                        if (keyboardInvitation) upgradeImprovement.start() else nextStep(tryImprovement = true)
                    }) else null,
                    improvementAction = if (GovorunAccountRepository.state.collectAsStateWithLifecycle().value.signedIn)
                        "Включить улучшение" else "Войти и попробовать",
                )
            }
        }
        if (!switchSurface || keyboardInvitation) watchModel()
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                AppLifecycleDiagnostics.serviceConnected.collect { refreshSetup() }
            }
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                previousStep()
            }
        })
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra(EXTRA_CONTINUE_IMPROVEMENT, false) && state.value.keyboardInvitation)
            upgradeImprovement.resumeAfterLogin = true
    }

    override fun onResume() {
        super.onResume()
        refreshSetup()
    }

    override fun onStart() {
        super.onStart()
        DictationSurfaceSettings.observeKeyboardSetup(this, inputMethodObserver)
    }

    override fun onStop() {
        contentResolver.unregisterContentObserver(inputMethodObserver)
        super.onStop()
    }

    private fun refreshSetup() = update {
        val refreshed = copy(
            micGranted = hasMicPermission(),
            accessibilityReady = accessibilityReady(),
            batteryReady = isBatteryAllowed(),
        ).readInputSetup(this@OnboardingActivity)
        refreshed.copy(
            repairInput = if (repairing && step == OnboardingStep.TRY_IT) refreshed.nextSurfaceSetup != null else repairInput,
            unfinishedSurfaceSetup = returnedSurfaceSetup != null && refreshed.nextSurfaceSetup == returnedSurfaceSetup,
        )
    }

    private fun beginSurfaceSetup(keyboardPicker: Boolean) {
        pendingSurfaceSetup = state.value.nextSurfaceSetup
        returnedSurfaceSetup = null
        waitingForKeyboardPicker = keyboardPicker
        surfaceSetupLostFocus = false
        refreshSetup()
    }

    private fun launchSurfaceSettings(intent: Intent, allowFallback: Boolean = false) {
        beginSurfaceSetup(keyboardPicker = false)
        try {
            intent.removeFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            surfaceSettingsLauncher.launch(intent)
        } catch (_: ActivityNotFoundException) {
            if (allowFallback) launchSurfaceSettings(Intent(Settings.ACTION_SETTINGS))
            else finishSurfaceSetup()
        } catch (_: SecurityException) {
            finishSurfaceSetup()
        }
    }

    private fun showKeyboardPicker() {
        beginSurfaceSetup(keyboardPicker = true)
        val input = getSystemService(android.view.inputmethod.InputMethodManager::class.java)
        if (input != null) input.showInputMethodPicker() else finishSurfaceSetup()
    }

    private fun finishSurfaceSetup() {
        val request = pendingSurfaceSetup ?: return
        pendingSurfaceSetup = null
        waitingForKeyboardPicker = false
        returnedSurfaceSetup = request
        refreshSetup()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!waitingForKeyboardPicker) return
        if (!hasFocus) {
            surfaceSetupLostFocus = true
        } else if (surfaceSetupLostFocus) {
            finishSurfaceSetup()
        }
    }

    private fun chooseSurface(surface: DictationSurface) {
        if (surface == DictationSurface.BIRD && !DictationSurfaceSettings.supportsFloatingBird(this)) return
        returnedSurfaceSetup = null
        if (!state.value.switchSurface && !state.value.repairing && !replay) preferences.edit().putString(KEY_SURFACE_DRAFT, surface.name).apply()
        update { copy(surface = surface) }
        refreshSetup()
    }

    private fun readState(step: OnboardingStep): OnboardingState {
        return OnboardingState(
            step = step,
            micGranted = hasMicPermission(),
            micDenied = HomePreferences.microphoneSettingsRequired(this),
            modelReady = GigaAmModel.isInstalled(this),
            accessibilityReady = accessibilityReady(),
            batteryReady = isBatteryAllowed(),

        ).readInputSetup(this@OnboardingActivity)
    }

    private fun deferMicrophone() {
        HomePreferences.deferMicrophone(this, true)
        update {
            copy(microphoneDeferred = true, surface = DictationSurface.KEYBOARD, keyboardOnlySetup = true)
        }
        // Never skip enabling and selecting the IME, including an interrupted invitation.
        if (state.value.keyboardInvitation && state.value.nextSurfaceSetup == null) finishOnboarding(false)
        else showStep(OnboardingStep.DICTATION_SURFACE)
    }

    private fun nextStep(tryImprovement: Boolean = false) {
        if (isFinishing) return
        val step = state.value.step
        if (step == OnboardingStep.DICTATION_SURFACE || step == OnboardingStep.TRY_IT) refreshSetup()
        if (!state.value.canContinue) return
        if (state.value.canDeferMicrophone) return deferMicrophone()
        if (step == OnboardingStep.DICTATION_SURFACE) {
            if (!state.value.micGranted && !state.value.deferredKeyboard) {
                update { copy(includeMicrophone = true) }
                showStep(OnboardingStep.TRY_IT)
                return
            }
            if (state.value.keyboardInvitation) {
                finishOnboarding(tryImprovement)
                return
            }
        }
        if (step == OnboardingStep.TRY_IT && state.value.keyboardInvitation &&
            state.value.nextSurfaceSetup != null) {
            showStep(OnboardingStep.DICTATION_SURFACE)
            return
        }
        val entries = state.value.steps
        val index = entries.indexOf(state.value.step)
        if (index == entries.lastIndex) {
            finishOnboarding(tryImprovement)
            return
        }
        showStep(entries[index + 1])
    }

    private fun previousStep() {
        val entries = state.value.steps
        val index = entries.indexOf(state.value.step)
        if (index <= 0) {
            finish()
            return
        }
        showStep(entries[index - 1])
    }

    private fun showStep(step: OnboardingStep) {
        if (state.value.recording) stopRecording()
        if (!replay && !state.value.switchSurface && !state.value.repairing) preferences.edit().apply {
            putString(KEY_STEP, step.name)
            if (state.value.step == OnboardingStep.TRY_IT && step == OnboardingStep.DICTATION_SURFACE) {
                putBoolean(KEY_TRIAL_CONTINUED, true)
            }
        }.apply()
        update { copy(step = step) }
    }

    private fun finishOnboarding(tryImprovement: Boolean) {
        if (!replay && (state.value.micGranted || state.value.surface == DictationSurface.BIRD))
            HomePreferences.deferMicrophone(this, false)
        state.value.surface?.takeUnless { state.value.repairing && !state.value.repairInput || replay && it == replayInitialSurface }?.let {
            DictationSurfaceSettings.select(this, it)
            LiteAccessibilityService.instance?.refreshDictationSurface()
        }
        if (state.value.repairing) { finish(); return }
        if (state.value.keyboardInvitation || !state.value.switchSurface)
            HomePreferences.dismissKeyboardIntro(this)
        if (state.value.keyboardInvitation && !tryImprovement)
            setResult(RESULT_OK, UpgradeSetupNavigation.completion(intent))
        val home = MainActivity.homeIntent(this)
        if (tryImprovement) home.putExtra(MainActivity.EXTRA_TRY_IMPROVEMENT, true)
        if (state.value.switchSurface || replay) {
            if (tryImprovement) startActivity(home.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            finish()
            return
        }
        preferences.edit()
            .putBoolean(KEY_ONBOARDING_DONE, true)
            .remove(KEY_STEP)
            .remove(KEY_SURFACE_DRAFT)
            .remove(KEY_TRIAL_CONTINUED)
            .apply()
        startActivity(home.putExtra(MainActivity.EXTRA_JUST_FINISHED, true))
        finish()
    }

    private fun tryMicrophone() {
        when {
            !hasMicPermission() -> permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            state.value.recording -> stopRecording()
            else -> startRecording()
        }
    }

    @SuppressLint("MissingPermission")
    private fun startRecording() {
        if (state.value.recording || !state.value.modelReady) return
        update { copy(recording = true, transcript = "") }
        recordStartMs = android.os.SystemClock.elapsedRealtime()
        val appContext = applicationContext
        recorder = VadRecorder(appContext).also { active ->
            active.start(
                scope = lifecycleScope,
                transcriberProvider = {
                    withContext(Dispatchers.IO) {
                        OfflineTranscriber.getInstance(appContext)
                    }
                },
                onSegment = ::appendSegment,
            )
        }
    }

    private fun stopRecording() {
        if (!state.value.recording) return
        recorder?.stop()
        recorder = null
        update { copy(recording = false) }
        if (recordStartMs > 0) {
            AndroidStatsRecorder.create(applicationContext).addSeconds((android.os.SystemClock.elapsedRealtime() - recordStartMs) / 1000L,
            )
            recordStartMs = 0
        }
    }

    private suspend fun appendSegment(text: String) {
        if (text.isBlank()) return
        withContext(Dispatchers.Main) {
            update {
                copy(transcript = listOf(transcript, text.trim()).filter(String::isNotBlank).joinToString(" "))
            }
            AndroidStatsRecorder.create(applicationContext).addWords(StatsStore.countWords(text))
        }
    }

    private fun watchModel() {
        lifecycleScope.launch {
            while (!GigaAmModel.isInstalled(this@OnboardingActivity)) delay(500)
            update { copy(modelReady = true) }
        }
    }

    private fun openAppSettings() {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
    }

    private fun hasMicPermission() = ContextCompat.checkSelfPermission(
        this,
        Manifest.permission.RECORD_AUDIO,
    ) == PackageManager.PERMISSION_GRANTED

    private fun accessibilityReady(): Boolean =
        AccessibilityHelper.isLiteServiceOperational(this) &&
            (AppLifecycleDiagnostics.serviceConnected.value) &&
            !com.govorun.lite.util.AccessibilityHelper.isLiteShortcutEnabled(this)

    private fun recoveryStep(): OnboardingStep = when {
        !hasMicPermission() -> OnboardingStep.TRY_IT
        else -> OnboardingStep.DICTATION_SURFACE
    }

    private fun update(block: OnboardingState.() -> OnboardingState) { state.value = state.value.block() }

    override fun onPause() {
        if (state.value.recording) stopRecording()
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(EXTRA_CONTINUE_IMPROVEMENT, upgradeImprovement.resumeAfterLogin)
        outState.putBoolean(Saved.MIC, state.value.includeMicrophone)
        outState.putBoolean(Saved.MIC_DECLINED, state.value.micDeclined)
        outState.putBoolean(Saved.REPAIR_INPUT, state.value.repairInput)
        outState.putString(KEY_STEP, state.value.step.name)
        outState.putString(Saved.REPLAY_INITIAL_SURFACE, replayInitialSurface?.name)
        outState.putString(Saved.RECORDING_MODE, state.value.recordingMode)
        outState.putString(Saved.SURFACE, state.value.surface?.name)
        outState.putString(Saved.PENDING_SETUP, pendingSurfaceSetup?.name)
        outState.putString(Saved.RETURNED_SETUP, returnedSurfaceSetup?.name)
        outState.putBoolean(Saved.WAITING_FOR_PICKER, waitingForKeyboardPicker)
        outState.putBoolean(Saved.SETUP_LOST_FOCUS, surfaceSetupLostFocus)
        super.onSaveInstanceState(outState)
    }

    companion object {
        internal const val EXTRA_CONTINUE_IMPROVEMENT = "continue_upgrade_improvement"
        const val EXTRA_RECOVERY = "recover_core_setup"
        private const val EXTRA_SWITCH_SURFACE = "switch_dictation_surface"
        private const val EXTRA_REPLAY = "replay_onboarding"
        private const val EXTRA_TRY_KEYBOARD = "try_keyboard"
        internal fun dictationSurfaceIntent(context: android.content.Context, tryKeyboard: Boolean = false) =
            Intent(context, OnboardingActivity::class.java).putExtra(EXTRA_SWITCH_SURFACE, true)
                .putExtra(EXTRA_TRY_KEYBOARD, tryKeyboard)

        internal fun replayIntent(context: android.content.Context) =
            Intent(context, OnboardingActivity::class.java).putExtra(EXTRA_REPLAY, true)
        private const val KEY_TRIAL_CONTINUED = "onboarding_trial_continued"
        private const val KEY_SURFACE_DRAFT = "onboarding_surface_draft"
        private const val KEY_STEP = StorageKeys.Key.ONBOARDING_STEP
        private const val KEY_ONBOARDING_DONE = StorageKeys.Key.ONBOARDING_DONE
    }
}
