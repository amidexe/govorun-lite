package com.govorun.lite.keyboard

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.inputmethodservice.InputMethodService
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.core.content.res.ResourcesCompat
import com.govorun.lite.LiteApp
import com.govorun.lite.R
import com.govorun.lite.overlay.KeyboardBirdView
import com.govorun.lite.util.DictationSurfaceSettings
import com.govorun.lite.ui.OnboardingActivity
import com.govorun.lite.ui.MainActivity
import com.govorun.lite.ui.SettingsActivity
import com.govorun.lite.ui.StylizationActivity
import com.govorun.lite.ui.SubscriptionActivity
import com.govorun.lite.ui.design.GovorunTheme
import com.govorun.lite.ui.noticeText
import com.product.ui.ProductTextStyleItem
import com.govorun.lite.service.VolumeDictationTarget
import com.govorun.lite.stats.AndroidStatsRecorder
import com.govorun.lite.shared.SharedDictationRules
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ru.govorun.keyboard.DictationInsertionKind
import ru.govorun.keyboard.DictationTermResult
import ru.govorun.keyboard.EmbeddedBird
import ru.govorun.keyboard.EmbeddedKeyboardLayout
import ru.govorun.keyboard.EmbeddedVoice
import ru.govorun.keyboard.EmbeddedVoiceProvider
import ru.govorun.keyboard.VoicePhase
import ru.govorun.keyboard.KeyboardVoiceEditor
import ru.govorun.keyboard.KeyboardToolbarSnapshot

class EmbeddedKeyboardApp : LiteApp(), EmbeddedVoiceProvider, ru.govorun.keyboard.KeyboardStatisticsHost,
    ru.govorun.keyboard.suggestions.EmbeddedRussianRankerHost {
    override fun countableField(info: android.view.inputmethod.EditorInfo?) = com.govorun.lite.stats.InputStatisticsStore.countableField(info)
    override fun recordInputDay(day: String, words: Long, swipeWords: Long, characters: Long, swipeMillimetres: Long, voiceWords: Long, startedAt: Long) {
        com.govorun.lite.stats.InputStatisticsStore.enqueue(this, day,
            com.govorun.lite.stats.InputCounts(voiceWords, words, swipeWords, characters, swipeMillimetres), startedAt)
    }

    private val surfaceSettings = mutableStateOf(KeyboardSurfaceSettings())
    // SetupActivity and the bird share the IME process; engine snapshots carry the main app's settings.
    internal val keyboardStats by lazy { AndroidStatsRecorder.create(this) }
    internal var keyboardEngine: KeyboardEngineService? = null

    override fun shouldInitializeMainProcess() = Application.getProcessName() == packageName

    override fun onCreate() {
        super.onCreate()
        if (shouldInitializeMainProcess()) KeyboardDictationDefault.migrate(this, ru.govorun.keyboard.Appearance.prefs(this)) else {
            surfaceSettings.value = KeyboardSurfaceSettings.decode(KeyboardSurfaceSettings.read(this))
        }
    }

    override fun createKeyboardLayout(): EmbeddedKeyboardLayout = KeyboardLayoutSession(this) { surfaceSettings.value }

    override fun createRussianRanker(): ru.govorun.keyboard.suggestions.EmbeddedRussianRanker? =
        RussianMaskedRanker.create(this)

    override fun openKeyboardSetupIfNeeded(context: Context): Boolean {
        if (DictationSurfaceSettings.keyboardSelection(context) == DictationSurfaceSettings.KeyboardSelection.GOVORUN) return false
        context.startActivity(OnboardingActivity.dictationSurfaceIntent(context, tryKeyboard = true))
        return true
    }

    override fun openKeyboardPanelSettings(context: Context) {
        context.startActivity(Intent(context, SettingsActivity::class.java)
            .putExtra(SettingsActivity.EXTRA_KEYBOARD_ADVANCED, true))
    }

    override fun openDictationControls(context: Context) {
        context.startActivity(Intent(context, SettingsActivity::class.java)
            .putExtra(SettingsActivity.EXTRA_DICTATION_CONTROLS, true))
    }

    override fun openGovorun(context: Context) {
        val intent = Intent(context, MainActivity::class.java)
            .setAction(MainActivity.ACTION_KEYBOARD_HOME)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    override fun openKeyboardEditAccess(context: Context, subscription: Boolean) {
        val destination = if (subscription) SubscriptionActivity::class.java else StylizationActivity::class.java
        val intent = Intent(context, destination)
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    override fun compactKeyboardOnVolumeHold() = surfaceSettings.value.compactOnVolumeHold
    override val keyboardControlsOnLeft get() = surfaceSettings.value.birdOnLeft
    override val keyboardLinkCleaningEnabled get() = surfaceSettings.value.cleanClipboardLinks

    override suspend fun readKeyboardLinkCleaning(): Boolean? = withContext(Dispatchers.IO) {
        runCatching { KeyboardStyleCatalogProvider.readLinkCleaning(this@EmbeddedKeyboardApp) }.getOrNull()
    }

    override suspend fun setKeyboardLinkCleaning(enabled: Boolean): Boolean {
        val saved = withContext(Dispatchers.IO) {
            runCatching { KeyboardStyleCatalogProvider.setLinkCleaning(this@EmbeddedKeyboardApp, enabled) }.getOrDefault(false)
        }
        if (saved) surfaceSettings.value = surfaceSettings.value.copy(cleanClipboardLinks = enabled)
        return saved
    }

    private val defaultEditStyles by lazy { defaultKeyboardEditingStyles(this) }

    override val keyboardEditMinimumCharacters by lazy { SharedDictationRules.minimumCharacters }
    override val keyboardEditMaximumCharacters get() = SharedDictationRules.maximumCharacters
    override val keyboardSmartEditsAvailable get() = surfaceSettings.value.smartEditsAvailable
    override fun keyboardEditNetworkNotice(context: Context) = surfaceSettings.value.networkRefusal?.let { refusal ->
        ProductTextStyleItem(refusal.noticeText(context), { SettingsActivity.openNetwork(context, refusal) })
    }
    override val keyboardEditNeedsSubscription get() = surfaceSettings.value.editNeedsSubscription
    override val keyboardUsesOwnServer get() = surfaceSettings.value.selfHostedEdits
    override fun keyboardEditStyles() = surfaceSettings.value.let {
        if (it.selfHostedEdits) it.editStyles else it.editStyles.ifEmpty { defaultEditStyles }
    }

    override suspend fun keyboardToolbarSettings() = withContext(Dispatchers.IO) {
        runCatching { KeyboardStyleCatalogProvider.read(this@EmbeddedKeyboardApp) }.getOrNull()
            ?: KeyboardToolbarSnapshot(keyboardEditStyles(), keyboardControlsOnLeft, keyboardUsesOwnServer)
    }

    override suspend fun setKeyboardControlsOnLeft(onLeft: Boolean): Boolean {
        val saved = withContext(Dispatchers.IO) {
            runCatching { KeyboardStyleCatalogProvider.setBirdOnLeft(this@EmbeddedKeyboardApp, onLeft) }.getOrDefault(false)
        }
        if (saved) {
            surfaceSettings.value = surfaceSettings.value.copy(birdOnLeft = onLeft)
        }
        return saved
    }


    override fun addDictationTerm(term: String): DictationTermResult =
        runCatching { KeyboardStyleCatalogProvider.addDictationTerm(this, term) }.getOrDefault(DictationTermResult.FAILED)

    override fun keyboardStatusTypeface(context: Context) = ResourcesCompat.getFont(context, com.product.ui.R.font.geist_variable)

    override fun keyboardSettingsChanged() { keyboardEngine?.publishSettings() }

    override fun keyboardVolumeTarget(): VolumeDictationTarget? = keyboardEngine?.volumeTarget()

    override fun createVoice(
        service: InputMethodService,
        editor: KeyboardVoiceEditor,
        render: (String, Boolean) -> Unit,
        insert: (Long, String, DictationInsertionKind) -> Boolean,
    ): EmbeddedVoice = RemoteKeyboardVoice(service, editor, render, insert, settings = {
        surfaceSettings.value = it
        editor.refreshKeyboardSettings()
    })

    override fun createBird(context: Context): EmbeddedBird = object : EmbeddedBird {
        private val face = KeyboardBirdView(context)
        override val view: View get() = face
        override val displayedInk: Int get() = face.displayedInk
        override var onLeft: Boolean = false
            private set

        override fun render(phase: VoicePhase, foreground: Int, automatic: Boolean) {
            onLeft = surfaceSettings.value.birdOnLeft
            face.render(foreground, failed = phase == VoicePhase.ERROR,
                automatic = automatic, selfHosted = keyboardUsesOwnServer)
        }
    }

    @Composable
    override fun keyboardBackupDestination(owner: androidx.activity.ComponentActivity, onChanged: () -> Unit) =
        com.govorun.lite.ui.keyboardBackupDestination(owner, onChanged)

    @Composable
    override fun KeyboardSettingsTheme(content: @Composable () -> Unit) {
        val appearance by remember { KeyboardStyleCatalogProvider.observeAppearance(this) }
            .collectAsStateWithLifecycle(initialValue = null)
        appearance?.let { GovorunTheme(it, content) }
    }
}
