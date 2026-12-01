package com.govorun.lite.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.govorun.lite.network.NetworkPolicy
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.govorun.lite.LiteApp
import com.govorun.lite.account.BillingRepository
import com.govorun.lite.account.GovorunAccountRepository
import com.govorun.lite.notifications.NotificationConsentRequest
import com.govorun.lite.notifications.NotificationInvitation
import com.govorun.lite.notifications.NotificationRepository
import com.govorun.lite.settings.AndroidStylizationSettings
import com.govorun.lite.stylization.AndroidCustomStyles
import com.govorun.lite.stylization.StylizationConsent
import com.govorun.lite.stylization.StylizationServerMode
import com.govorun.lite.stylization.StylizationServerPreferences
import com.govorun.lite.ui.design.GovorunTheme
import com.govorun.lite.ui.home.HomeEvent
import com.govorun.lite.ui.home.HomeScreen
import com.govorun.lite.ui.home.HomeSnapshotReader
import com.govorun.lite.ui.home.HomeUiState
import com.govorun.lite.ui.home.rememberKeyboardHomeUpdateCard
import com.govorun.lite.util.AccessibilityHelper
import com.govorun.lite.util.DictationSurfaceSettings
import com.govorun.lite.util.HomePreferences
import com.govorun.lite.util.Prefs
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext

/**
 * Govorun 2.0 Compose shell.
 *
 * The component name intentionally stays unchanged so a signed 1.x install can
 * update in place. Android side effects remain at this activity boundary; the
 * composable receives immutable state and emits explicit events.
 */
class MainActivity : ComponentActivity() {

    private lateinit var snapshotReader: HomeSnapshotReader
    private var uiState by mutableStateOf(HomeUiState.loading())
    private var showJustFinished = false
    private var refreshJob: Job? = null
    private var disableOwnServerJob: Job? = null
    private var openNetworkRequest by mutableStateOf(0)
    private var refreshRequested = false
    private var continueStylization = false
    private var tryImprovementAfterSetup = false
    private var styleJustEnabled by mutableStateOf(false)
    private var pendingNotificationConsent: NotificationConsentRequest? = null
    private val microphonePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        HomePreferences.setMicrophoneSettingsRequired(
            this, !granted && !shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO),
        )
        refresh()
    }
    private val upgradeSetup = UpgradeSetupNavigation(this, ::handleEvent)
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        pendingNotificationConsent?.let {
            if (granted) NotificationRepository.allow(it) else NotificationRepository.decline(it)
        }
        pendingNotificationConsent = null
        com.govorun.lite.stylization.OfficialServiceAvailability.get(this).requestRecovery()
        NotificationRepository.refresh()
    }
    private val notificationSettings = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        pendingNotificationConsent?.let { request ->
            NotificationRepository.refresh()
            if (NotificationRepository.ui.value.permission) NotificationRepository.allow(request)
            else NotificationRepository.decline(request)
        }
        pendingNotificationConsent = null
    }

    private val inputStatisticsReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context, intent: Intent) = refresh()
    }

    private val accessibilityObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) = refresh()
    }

    private var fromKeyboard by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        fromKeyboard = intent.action == ACTION_KEYBOARD_HOME
        if (fromKeyboard && upgradeSetup.openInitialSetupIfNeeded()) return
        savedInstanceState?.getString("notificationConsentScope")?.let {
            pendingNotificationConsent = NotificationConsentRequest(it, savedInstanceState.getLong("notificationConsentRevision"))
        }
        if (intent.getBooleanExtra(EXTRA_OPEN_NETWORK, false)) openNetworkRequest++
        intent.removeExtra(EXTRA_OPEN_NETWORK)
        tryImprovementAfterSetup = savedInstanceState?.getBoolean(EXTRA_TRY_IMPROVEMENT)
            ?: intent.getBooleanExtra(EXTRA_TRY_IMPROVEMENT, false)
        intent.removeExtra(EXTRA_TRY_IMPROVEMENT)
        snapshotReader = HomeSnapshotReader(this)
        showJustFinished = intent.getBooleanExtra(EXTRA_JUST_FINISHED, false)
        intent.removeExtra(EXTRA_JUST_FINISHED)
        continueStylization = savedInstanceState?.getBoolean(EXTRA_CONTINUE_STYLIZATION)
            ?: intent.getBooleanExtra(EXTRA_CONTINUE_STYLIZATION, false)
        intent.removeExtra(EXTRA_CONTINUE_STYLIZATION)

        setContent {
            GovorunTheme {
                val billing by BillingRepository.state.collectAsStateWithLifecycle()
                val account by GovorunAccountRepository.state.collectAsStateWithLifecycle()
                val notifications by NotificationRepository.ui.collectAsStateWithLifecycle()
                val onlinePaused by com.govorun.lite.stylization.OfficialServiceAvailability
                    .get(this@MainActivity).paused.collectAsStateWithLifecycle()
                val network by NetworkPolicy.choice(this@MainActivity).collectAsStateWithLifecycle()
                val networkChoice = network ?: NetworkPolicy.Choice()
                var closedAnnouncements by androidx.compose.runtime.remember { androidx.compose.runtime.mutableIntStateOf(0) }
                val announcement = androidx.compose.runtime.remember(account.announcements, account.signedIn, closedAnnouncements) {
                    if (account.signedIn) com.govorun.lite.ui.home.HomeAnnouncements.pick(this@MainActivity, account.announcements) else null
                }
                HomeScreen(
                    onReturnToEditor = if (fromKeyboard) ::finish else null,
                    state = uiState,
                    openNetworkRequest = openNetworkRequest,
                    onlineServicePaused = onlinePaused,
                    network = networkChoice,
                    updateCard = rememberKeyboardHomeUpdateCard(networkChoice) {
                        startActivity(Intent(this@MainActivity, SettingsActivity::class.java)
                            .putExtra(SettingsActivity.EXTRA_ABOUT, true))
                    },
                    styleJustEnabled = styleJustEnabled,
                    paymentAlert = subscriptionPaymentAlert(
                        billing.subscription,
                        account.styleAccess,
                    ),
                    onEvent = ::handleEvent,
                    notificationInvitation = if (account.signedIn && notifications.showInvitation &&
                        uiState.stylization.homeCard == com.govorun.lite.ui.home.HomeStylizationCard.STYLE_PICKER &&
                        !uiState.showImprovementGuidance) {
                        { NotificationInvitation(
                            onAllow = ::allowNotifications,
                            onLater = NotificationRepository::later,
                        ) }
                    } else null,
                    announcement = announcement,
                    onCloseAnnouncement = {
                        com.govorun.lite.ui.home.HomeAnnouncements.close(this@MainActivity, it)
                        closedAnnouncements++
                    },
                )
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    com.govorun.lite.stylization.StyleProcessingFeedback.state.collect { refresh() }
                }
                launch {
                    com.govorun.lite.diagnostics.AppLifecycleDiagnostics.serviceConnected.collect { refresh() }
                }
                GovorunAccountRepository.state.collect {
                    refresh()
                    resumeStylizationAfterLogin()
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        ProductNotice.visitHome(this)
        if (HomePreferences.microphoneSettingsRequired(this) &&
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        ) HomePreferences.setMicrophoneSettingsRequired(this, false)
        ContextCompat.registerReceiver(this, inputStatisticsReceiver,
            android.content.IntentFilter(com.govorun.lite.stats.InputStatisticsStore.ACTION_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
        NotificationRepository.refresh()
        // Pull the latest cloud snapshot whenever the user returns to the
        // dashboard. Local dictation can continue while this activity is not
        // visible, and another signed-in device may have added new events.
        GovorunAccountRepository.refreshAccount()
        // Signed out means no requests at all: the tariff catalog loads only when
        // the person opens the tariffs.
        if (GovorunAccountRepository.state.value.signedIn) lifecycleScope.launch { BillingRepository.load() }
        refresh()
        resumeStylizationAfterLogin()
        registerAccessibilityObservers()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(EXTRA_CONTINUE_STYLIZATION, continueStylization)
        outState.putBoolean(EXTRA_TRY_IMPROVEMENT, tryImprovementAfterSetup)
        pendingNotificationConsent?.let {
            outState.putString("notificationConsentScope", it.accountScope)
            outState.putLong("notificationConsentRevision", it.revision)
        }
        super.onSaveInstanceState(outState)
    }

    private fun allowNotifications() {
        if (pendingNotificationConsent != null) return
        val request = NotificationRepository.consentRequest() ?: return
        if (NotificationRepository.ui.value.permission) {
            NotificationRepository.allow(request)
        } else if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this,
                Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            pendingNotificationConsent = request
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            pendingNotificationConsent = request
            notificationSettings.launch(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
        }
    }

    override fun onPause() {
        styleJustEnabled = false
        unregisterReceiver(inputStatisticsReceiver)
        contentResolver.unregisterContentObserver(accessibilityObserver)
        super.onPause()
    }

    private fun refresh() {
        refreshRequested = true
        if (refreshJob?.isActive == true) return
        refreshJob = lifecycleScope.launch {
            while (refreshRequested) {
                refreshRequested = false
                val justFinished = showJustFinished
                showJustFinished = false
                val next = withContext(Dispatchers.IO) { snapshotReader.read(justFinished) }
                if (next != uiState) uiState = next
                if (tryImprovementAfterSetup && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                    tryImprovementAfterSetup = false
                    val trial = next.onboardingImprovementAction.takeIf { NetworkPolicy.activeRefusal(this@MainActivity) == null }
                    handleEvent(trial ?: HomeEvent.OpenSection(com.govorun.lite.ui.settings.SettingsPage.IMPROVEMENT))
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == ACTION_KEYBOARD_HOME || intent.action == Intent.ACTION_MAIN) {
            setIntent(intent)
            fromKeyboard = intent.action == ACTION_KEYBOARD_HOME
        }
        if (intent.getBooleanExtra(EXTRA_OPEN_NETWORK, false)) openNetworkRequest++
        intent.removeExtra(EXTRA_OPEN_NETWORK)
        if (intent.getBooleanExtra(EXTRA_TRY_IMPROVEMENT, false)) {
            tryImprovementAfterSetup = true
            intent.removeExtra(EXTRA_TRY_IMPROVEMENT)
            refresh()
        }
        if (intent.getBooleanExtra(EXTRA_CONTINUE_STYLIZATION, false)) continueStylization = true
        intent.removeExtra(EXTRA_CONTINUE_STYLIZATION)
    }

    private fun resumeStylizationAfterLogin() {
        if (!continueStylization) return
        val account = GovorunAccountRepository.state.value
        if (!account.signedIn) { continueStylization = false; return }
        if (!com.govorun.lite.account.shouldFinishAccountLogin(true, account)) return
        continueStylization = false
        if (uiState.stylization.enabled && uiState.stylization.canEnableDirectly) {
            styleJustEnabled = true
        } else requestStyleEnable(afterSignIn = true)
    }

    private fun requestStyleEnable(style: String? = null, afterSignIn: Boolean = false) {
        StylizationConsent.requestEnable(this, requestedStyle = style, afterSignIn = afterSignIn, enableAutomatic = true) { accepted ->
            styleJustEnabled = accepted && !usesOwnServer()
            refresh()
        }
    }

    private fun usesOwnServer() = StylizationServerPreferences.mode(this) == StylizationServerMode.SELF_HOSTED

    private fun setOwnStylizationEnabled(enabled: Boolean) {
        StylizationServerPreferences.setStylizationEnabled(this, enabled)
        (application as LiteApp).keyboardSettingsChanged()
        refresh()
    }

    private fun handleEvent(event: HomeEvent) {
        if (uiState.ready && uiState.offerUpgradeKeyboard && upgradeSetup.openBeforeSettings(event)) return
        when (event) {
            is HomeEvent.OpenSection -> if (event.page == com.govorun.lite.ui.settings.SettingsPage.IMPROVEMENT) {
                startActivity(Intent(this, StylizationActivity::class.java))
            } else startActivity(Intent(this, SettingsActivity::class.java)
                .putExtra(SettingsActivity.EXTRA_PAGE, event.page.name))
            HomeEvent.PickKeyboard -> getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.showInputMethodPicker()
            HomeEvent.EnableKeyboard -> startActivity(DictationSurfaceSettings.enableKeyboardIntent(this))
            HomeEvent.OpenKeyboard -> startActivity(com.govorun.lite.util.DictationSurfaceSettings.keyboardSettingsIntent(this)
                ?: OnboardingActivity.dictationSurfaceIntent(this))
            HomeEvent.OpenBird -> startActivity(Intent(this, SettingsActivity::class.java).putExtra(SettingsActivity.EXTRA_BIRD, true))
            HomeEvent.OpenNetwork -> startActivity(Intent(this, SettingsActivity::class.java).putExtra(SettingsActivity.EXTRA_NETWORK, true))
            HomeEvent.EnableOwnStyle -> if (usesOwnServer()) {
                if (uiState.ownServer?.canEnableDirectly == true) setOwnStylizationEnabled(true)
                else startActivity(Intent(this, StylizationActivity::class.java))
            }
            HomeEvent.OpenUpgradeSetup -> startActivity(
                OnboardingActivity.dictationSurfaceIntent(this, tryKeyboard = true)
            )

            HomeEvent.OpenSettings -> startActivity(Intent(this, SettingsActivity::class.java))
            is HomeEvent.SetOffline -> NetworkPolicy.setOffline(this, event.enabled)
            HomeEvent.OpenSubscription ->
                startActivity(Intent(this, SubscriptionActivity::class.java))
            HomeEvent.RetryConnection -> if (NetworkPolicy.activeRefusal(this) == null) {
                GovorunAccountRepository.refreshAccount()
                if (GovorunAccountRepository.state.value.signedIn) lifecycleScope.launch { BillingRepository.load() }
            }
            HomeEvent.OpenStylization ->
                startActivity(Intent(this, StylizationActivity::class.java))
            HomeEvent.RequestStylizationConsent ->
                requestStyleEnable()
            HomeEvent.StartStylization ->
                startActivity(Intent(this, AccountActivity::class.java)
                    .putExtra(AccountActivity.EXTRA_RETURN_TO_STYLIZATION, true))
            HomeEvent.OpenDictionary ->
                startActivity(Intent(this, DictionaryActivity::class.java))
            HomeEvent.DisableStylization -> {
                if (usesOwnServer()) return
                styleJustEnabled = false
                AndroidStylizationSettings.create(this).setEnabled(false)
                refresh()
            }
            HomeEvent.DisableSelfHostedStylization -> if (usesOwnServer()) setOwnStylizationEnabled(false)
            HomeEvent.DisableOwnServer -> {
                if (disableOwnServerJob?.isActive == true || !usesOwnServer()) return
                disableOwnServerJob = lifecycleScope.launch {
                    if (withContext(Dispatchers.IO) { StylizationServerPreferences.chooseConnection(this@MainActivity, null) }) {
                        (application as LiteApp).keyboardSettingsChanged()
                        styleJustEnabled = false
                        refresh()
                    } else Toast.makeText(this@MainActivity, "Не удалось отключить свой сервер", Toast.LENGTH_SHORT).show()
                }
            }
            HomeEvent.OpenAccount ->
                startActivity(Intent(this, AccountActivity::class.java))
            HomeEvent.MergeAccountData -> GovorunAccountRepository.mergeLocalDataIntoAccount()
            HomeEvent.KeepAccountDataLocal -> GovorunAccountRepository.keepLocalDataOnly()
            HomeEvent.OpenReview -> openRuStoreReview()
            HomeEvent.OpenEcho -> ProductNotice.openEcho(this)
            HomeEvent.DismissEchoNotice -> { ProductNotice.viewed(this); refresh() }
            HomeEvent.OpenDesktopVersions -> ProductNotice.openDesktop(this)
            HomeEvent.DismissDesktopNotice -> { ProductNotice.dismissDesktop(this); refresh() }
            HomeEvent.OpenProducts -> startActivity(Intent(this, OurProductsActivity::class.java))
            is HomeEvent.OpenLink -> runCatching {
                startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(event.url)))
            }
            HomeEvent.OpenDictationSurface -> startActivity(OnboardingActivity.dictationSurfaceIntent(this))
            HomeEvent.OpenAccessibility ->
                AccessibilityHelper.openAccessibilitySettings(this)
            HomeEvent.OpenAutostart -> com.govorun.lite.util.XiaomiShell.openAutostart(this)
            HomeEvent.RepairDictation -> openCoreSetup(this)
            HomeEvent.RequestMicrophone -> requestMicrophone()
            HomeEvent.RequestBattery -> requestBatteryExemption()
            HomeEvent.DismissStarterGuidance -> {
                HomePreferences.dismissStarterGuidance(this)
                refresh()
            }
            is HomeEvent.DismissStyleFeedback ->
                com.govorun.lite.stylization.StyleProcessingFeedback.dismiss(event.revision)
            is HomeEvent.SelectStyle -> {
                if (usesOwnServer()) return
                if (!uiState.stylization.enabled && uiState.stylization.accessActive) {
                    requestStyleEnable(event.style.apiId)
                    return
                }
                if (event.style.apiId != "custom") {
                    GovorunAccountRepository.recordSyncedContentChange(this)
                }
                Prefs.setStylizationStyle(this, event.style.apiId)
                if (!uiState.stylization.enabled) {
                    if (uiState.stylization.canEnableDirectly) {
                        AndroidStylizationSettings.create(this).setEnabled(true)
                    } else {
                        handleEvent(uiState.stylization.styleSetupEvent)
                        return
                    }
                }
                if (event.style.apiId != "custom") {
                    GovorunAccountRepository.recordPortablePreferenceChange(
                        this,
                        defaultStyle = event.style.apiId,
                    )
                }
                refresh()
            }
            is HomeEvent.SelectCustomStyle -> {
                if (usesOwnServer()) return
                if (!uiState.stylization.enabled && uiState.stylization.accessActive) {
                    requestStyleEnable("custom:${event.id}")
                    return
                }
                if (!AndroidCustomStyles.create(this).select(event.id)) return
                enableStylesFromDashboard()
            }
            is HomeEvent.SelectSelfHostedStyle -> {
                if (!usesOwnServer()) return
                val settings = StylizationServerPreferences.settings(this)
                if (!settings.isComplete || !settings.hasConsent) return
                if (event.id == null) {
                    if (settings.generalPrompt.isBlank()) return
                    StylizationServerPreferences.selectGeneral(this)
                } else if (!StylizationServerPreferences.selectCustom(this, event.id)) return
                setOwnStylizationEnabled(true)
            }
            is HomeEvent.SaveCustomStyle -> {
                if (usesOwnServer()) return
                if (AndroidCustomStyles.create(this).saveAndSelect(event.id, event.name, event.instruction) != null)
                    enableStylesFromDashboard()
            }
            is HomeEvent.DeleteCustomStyle -> {
                if (usesOwnServer()) return
                AndroidCustomStyles.create(this).delete(event.id)
                refresh()
            }
        }
    }

    private fun enableStylesFromDashboard() {
        if (uiState.stylization.enabled) {
            refresh()
        } else if (uiState.stylization.canEnableDirectly) {
            AndroidStylizationSettings.create(this).setEnabled(true)
            refresh()
        } else {
            handleEvent(uiState.stylization.styleSetupEvent)
        }
    }

    private fun registerAccessibilityObservers() {
        val observedSettings = listOf(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            "accessibility_button_targets", "accessibility_shortcut_target_service")
        for (setting in observedSettings) {
            contentResolver.registerContentObserver(Settings.Secure.getUriFor(setting), false, accessibilityObserver)
        }
        DictationSurfaceSettings.observeKeyboardSetup(this, accessibilityObserver)
    }

    private fun requestMicrophone() {
        val permission = Manifest.permission.RECORD_AUDIO
        if (!HomePreferences.microphoneSettingsRequired(this) || shouldShowRequestPermissionRationale(permission)) {
            microphonePermission.launch(permission)
            return
        }
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", packageName, null)
        }
        runCatching { startActivity(intent) }
    }

    @Suppress("BatteryLife")
    private fun requestBatteryExemption() {
        val direct = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.fromParts("package", packageName, null)
        }
        runCatching { startActivity(direct) }.onFailure {
            runCatching {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }
    }

    companion object {
        const val ACTION_KEYBOARD_HOME = "com.govorun.lite.action.KEYBOARD_HOME"
        internal fun homeIntent(source: OnboardingActivity): Intent = Intent(source, MainActivity::class.java)
            .setAction(source.intent.action.takeIf { it == ACTION_KEYBOARD_HOME || it == Intent.ACTION_MAIN })

        const val EXTRA_OPEN_NETWORK = "open_network"
        internal const val EXTRA_TRY_IMPROVEMENT = "try_improvement_after_setup"
        const val EXTRA_JUST_FINISHED = "just_finished"
        const val EXTRA_CONTINUE_STYLIZATION = "continue_stylization"
    }
}
