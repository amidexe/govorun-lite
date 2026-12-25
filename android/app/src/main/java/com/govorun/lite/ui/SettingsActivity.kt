package com.govorun.lite.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.govorun.lite.LiteApp
import com.govorun.lite.settings.AdditionalFeaturesPrefs
import com.govorun.lite.settings.SettingsController
import com.govorun.lite.settings.AndroidSettingsModule
import com.govorun.lite.R
import com.govorun.lite.api.AuthorizedAppsActivity
import com.govorun.lite.account.GovorunAccountRepository
import com.govorun.lite.model.settings.SettingsChange
import com.govorun.lite.ui.design.GovorunTheme
import com.govorun.lite.ui.settings.SettingsEvent
import com.govorun.lite.ui.settings.SettingsScreen
import com.govorun.lite.ui.settings.SettingsSnapshotReader
import com.govorun.lite.ui.settings.SettingsUiState
import com.govorun.lite.util.AccessibilityHelper
import com.govorun.lite.util.DictationSurfaceSettings
import com.govorun.lite.util.KeyboardInputPrefs
import com.govorun.lite.util.DictionaryRegexPrefs
import com.govorun.lite.util.Prefs
import kotlinx.coroutines.launch
import com.govorun.lite.stylization.diagnosticOrElse
import com.govorun.lite.network.NetworkPolicy
import com.govorun.lite.network.NetworkRefusal

/**
 * Compose shell: renders snapshots and handles Android navigation.
 * Preference rules and persistence are composed at the application boundary.
 */
class SettingsActivity : ComponentActivity() {

    private lateinit var settings: SettingsController
    private lateinit var snapshotReader: SettingsSnapshotReader
    private var uiState by mutableStateOf(SettingsUiState.loading())
    private val keyboardObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) = refresh()
    }
    private val volumeKeyAccess = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        settings.apply(SettingsChange.SetVolumeKey(AccessibilityHelper.isLiteServiceEnabled(this)))
        refresh()
    }
    private val keyboardAdvanced by lazy {
        intent.getBooleanExtra(EXTRA_KEYBOARD_ADVANCED, false)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        snapshotReader = SettingsSnapshotReader(this)
        settings = AndroidSettingsModule.create(this)
        val networkRefusal = intent.getStringExtra(EXTRA_NETWORK_REFUSAL)?.let { name ->
            NetworkRefusal.entries.firstOrNull { it.name == name }
        }
        setContent {
            GovorunTheme {
                SettingsScreen(
                    uiState,
                    initialPage = com.govorun.lite.ui.settings.SettingsPage.entries.firstOrNull { it.name == intent.getStringExtra(EXTRA_PAGE) },
                    openNetwork = intent.getBooleanExtra(EXTRA_NETWORK, false),
                    networkRefusal = networkRefusal,
                    openKeyboardAdvanced = keyboardAdvanced,
                    openAbout = intent.getBooleanExtra(EXTRA_ABOUT, false),
                    openBird = intent.getBooleanExtra(EXTRA_BIRD, false),
                    openControls = intent.getBooleanExtra(EXTRA_DICTATION_CONTROLS, false),
                    onEvent = ::handleEvent,
                )
            }
        }
        if (keyboardAdvanced) return
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { GovorunAccountRepository.state.collect { refresh() } }
                launch { com.govorun.lite.stylization.LocalDiagnosticJournal.changes.collect { refresh() } }
                launch { com.govorun.lite.diagnostics.AppLifecycleDiagnostics.serviceConnected.collect { refresh() } }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (!keyboardAdvanced) GovorunAccountRepository.refreshAccount()
        refresh()
    }

    override fun onStart() {
        super.onStart()
        contentResolver.registerContentObserver(DictationSurfaceSettings.keyboardSelectionUri, false, keyboardObserver)
    }

    override fun onStop() {
        contentResolver.unregisterContentObserver(keyboardObserver)
        super.onStop()
    }

    private fun refresh() {
        uiState = snapshotReader.read()
    }

    private fun handleEvent(event: SettingsEvent) {
        when (event) {
            SettingsEvent.Back -> finish()
            is SettingsEvent.Change -> {
                if (settings.apply(event.value).stylizationDisabled) {
                    Toast.makeText(
                        this,
                        R.string.recording_mode_after_pause_disables_styles,
                        Toast.LENGTH_SHORT,
                    ).show()
                }
                when (event.value) {
                    is SettingsChange.SetRecordingMode, is SettingsChange.SetButtonHoldPlain,
                    is SettingsChange.SetVolumeHoldPlain, is SettingsChange.SetNoNetworkInRoaming ->
                        (application as LiteApp).keyboardSettingsChanged()
                    else -> Unit
                }
            }
            is SettingsEvent.SetCompactOnVolumeHold -> {
                KeyboardInputPrefs.setCompactOnVolumeHold(this, event.enabled)
                (application as LiteApp).keyboardSettingsChanged()
            }
            is SettingsEvent.SetFullKeyboardInSearch -> {
                KeyboardInputPrefs.setFullKeyboardInSearch(this, event.enabled)
                (application as LiteApp).keyboardSettingsChanged()
            }
            is SettingsEvent.SetOffline -> {
                NetworkPolicy.setOffline(this, event.enabled)
                (application as LiteApp).keyboardSettingsChanged()
            }
            is SettingsEvent.SetAdditionalFeatures -> {
                AdditionalFeaturesPrefs.setEnabled(this, event.enabled)
                if (!event.enabled) (application as LiteApp).keyboardSettingsChanged()
            }
            is SettingsEvent.SetDictionaryRegex -> DictionaryRegexPrefs.write(this, event.enabled)
            SettingsEvent.OpenStylization -> open(StylizationActivity::class.java)
            SettingsEvent.OpenAccount -> open(AccountActivity::class.java)
            SettingsEvent.OpenSubscription -> open(SubscriptionActivity::class.java)
            SettingsEvent.OpenDictionary -> open(DictionaryActivity::class.java)
            SettingsEvent.OpenAppFilter -> open(AppFilterActivity::class.java)
            SettingsEvent.OpenBenchmark -> open(BenchmarkActivity::class.java)
            SettingsEvent.OpenProducts -> ProductNotice.openEcho(this)
            SettingsEvent.OpenReview -> openRuStoreReview()
            SettingsEvent.OpenAuthorizedApps -> open(AuthorizedAppsActivity::class.java)
            SettingsEvent.OpenPrivacy -> openExternal(R.string.about_privacy_url)
            SettingsEvent.OpenLicenses -> open(LicensesActivity::class.java)
            SettingsEvent.OpenDesktopVersions -> ProductNotice.openDesktop(this)
            SettingsEvent.OpenSource -> openExternal(R.string.about_github_url)
            SettingsEvent.ReplayOnboarding -> startActivity(OnboardingActivity.replayIntent(this))
            SettingsEvent.RequestVolumeKeyAccess -> {
                val intent = AccessibilityHelper.buildOpenAccessibilityIntent(this)
                intent.flags = intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK.inv()
                try {
                    volumeKeyAccess.launch(intent)
                } catch (_: ActivityNotFoundException) {
                    Toast.makeText(this, "Не удалось открыть спецвозможности Android", Toast.LENGTH_SHORT).show()
                }
            }
            SettingsEvent.OpenDictationSurface -> startActivity(OnboardingActivity.dictationSurfaceIntent(this))
            SettingsEvent.OpenKeyboardSettings -> startActivity(
                com.govorun.lite.util.DictationSurfaceSettings.keyboardSettingsIntent(this)
                    ?: OnboardingActivity.dictationSurfaceIntent(this),
            )
            SettingsEvent.OpenAccessibility ->
                AccessibilityHelper.openAccessibilitySettings(this)
            SettingsEvent.OpenJournal -> Unit // Nested navigation is owned by SettingsScreen.
            SettingsEvent.ClearDiagnostics ->
                com.govorun.lite.stylization.StylizationDiagnosticsStore.clearLocalHistory(this)
            SettingsEvent.CopyDiagnostics -> {
                val copied = diagnosticOrElse(false) {
                    val text = com.govorun.lite.ui.settings.journalText(
                        com.govorun.lite.stylization.LocalDiagnosticJournal.read(this),
                    )
                    val clipboard = getSystemService(android.content.ClipboardManager::class.java)
                    if (clipboard == null) false else {
                        clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Журнал Говоруна", text))
                        true
                    }
                }
                if (!copied || android.os.Build.VERSION.SDK_INT < 33) {
                    Toast.makeText(this, if (copied) "Журнал скопирован" else "Не удалось скопировать журнал",
                        Toast.LENGTH_SHORT).show()
                }
            }
            SettingsEvent.ResetAppearance -> settings.resetAppearance()
        }
        if (event.updatesSnapshot) refresh()
    }

    private fun open(destination: Class<*>) {
        startActivity(Intent(this, destination))
    }

    private fun openExternal(url: Int) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(getString(url))))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "Не удалось открыть ссылку", Toast.LENGTH_SHORT).show()
        }
    }

    companion object {
        internal const val EXTRA_PAGE = "settings_page"
        const val EXTRA_NETWORK = "open_network"
        private const val EXTRA_NETWORK_REFUSAL = "network_refusal"

        internal fun openNetwork(context: Context, refusal: NetworkRefusal?) {
            val intent = Intent(context, SettingsActivity::class.java)
                .putExtra(EXTRA_NETWORK, true)
                .putExtra(EXTRA_NETWORK_REFUSAL, refusal?.name)
            if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }

        internal const val EXTRA_ABOUT = "open_about"
        internal const val EXTRA_BIRD = "open_bird"
        internal const val EXTRA_DICTATION_CONTROLS = "open_dictation_controls"
        internal const val EXTRA_KEYBOARD_ADVANCED = "open_keyboard_advanced"
    }

}
