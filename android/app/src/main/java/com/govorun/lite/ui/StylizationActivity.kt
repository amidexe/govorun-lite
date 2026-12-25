package com.govorun.lite.ui

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.govorun.lite.BuildConfig
import com.govorun.lite.R
import com.govorun.lite.account.GovorunAccountRepository
import com.govorun.lite.account.currentOnlineTermsActionRequired
import com.govorun.lite.account.officialStyleSelected
import com.govorun.lite.account.officialStylizationAccessState
import com.govorun.lite.stylization.CustomStylePolicy
import com.govorun.lite.model.stylization.EmojiMode
import com.govorun.lite.model.stylization.OfficialStylizationAccessState
import com.govorun.lite.model.stylization.PunctuationMode
import com.govorun.lite.model.stylization.StyleOptions
import com.govorun.lite.model.stylization.TextStyle
import com.govorun.lite.settings.AndroidStylizationSettings
import com.govorun.lite.stylization.AndroidCustomStyles
import com.govorun.lite.stylization.CustomStyleDraftSession
import com.govorun.lite.stylization.CustomStylePresets
import com.govorun.lite.stylization.StylizationConsent
import com.govorun.lite.stylization.StylizationServerMode
import com.govorun.lite.stylization.StylizationServerPreferences
import com.govorun.lite.stylization.StylizationStylePreferences
import com.govorun.lite.stylization.StylizationTerms
import com.govorun.lite.stylization.styleProcessingPresentation
import com.govorun.lite.ui.design.GovorunTheme
import com.govorun.lite.ui.stylization.StylizationScreen
import com.govorun.lite.ui.stylization.StylizationUiState
import com.govorun.lite.util.DictationSurface
import com.govorun.lite.util.DictationSurfaceSettings
import com.govorun.lite.util.Prefs
import com.govorun.lite.util.RecordingModePrefs
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.govorun.lite.stylization.SelfHostedStylePresets

class StylizationActivity : AppCompatActivity() {
    private val officialConfigured = BuildConfig.OFFICIAL_STYLES_API_URL.startsWith("https://") &&
        BuildConfig.ACCOUNT_API_URL.startsWith("https://")
    private val configured = officialConfigured
    private var state by mutableStateOf(StylizationUiState())
    private var customStyleEditorOpen = false
    private var changingServer = false

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        refreshPortablePreferences()
        applyOfficialAccess()
        setContent {
            GovorunTheme {
                StylizationScreen(
                    state = state,
                    openCustomEditorInitially = intent.getBooleanExtra(
                        EXTRA_OPEN_CUSTOM_EDITOR,
                        false,
                    ),
                    onBack = ::finish,
                    onToggle = ::toggleStylization,
                    onHoldPlain = { plain ->
                        RecordingModePrefs.setHoldPlain(this, plain)
                        state = state.copy(holdPlain = plain)
                        (application as com.govorun.lite.LiteApp).keyboardSettingsChanged()
                    },
                    onAutoImprovementExclusions = { startActivity(Intent(this, StylizationAppRulesActivity::class.java)) },
                    onEmojiModeChange = ::setEmojiMode,
                    onReducedPunctuationChange = ::setReducedPunctuationEnabled,
                    onProfanityFilterChange = ::setProfanityFilterEnabled,
                    onStyle = ::selectStyle,
                    onCustomStyle = ::selectCustomStyle,
                    onSaveCustomStyle = ::saveCustomStyle,
                    onDeleteCustomStyle = ::deleteCustomStyle,
                    onCustomEditorVisibilityChange = ::setCustomEditorVisible,
                    onReadTerms = { openOnlineProcessingDocuments(this) },
                    onOpenAccess = ::openAccess,
                    onOpenNetwork = { SettingsActivity.openNetwork(this, it) },
                    onAcceptTerms = ::acceptTerms,
                    onChooseServer = ::chooseServer,
                    onEditServer = { id -> if (!changingServer) startActivity(SelfHostedServerActivity.connection(this, id)) },
                    onSelectPrompt = ::selectPrompt,
                    onEditPrompt = { id -> if (!changingServer) startActivity(SelfHostedServerActivity.prompt(this, id)) },
                    onDismissNotice = {
                        state = state.copy(notice = null)
                    },
                )
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                GovorunAccountRepository.state.collect {
                    refreshPortablePreferences()
                    applyOfficialAccess()
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        CustomStyleDraftSession.setActive(customStyleEditorOpen)
        refreshPortablePreferences()
        applyOfficialAccess()
    }

    override fun onPause() {
        CustomStyleDraftSession.setActive(false)
        super.onPause()
    }

    private fun setCustomEditorVisible(visible: Boolean) {
        customStyleEditorOpen = visible
        CustomStyleDraftSession.setActive(
            visible && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED),
        )
    }

    private fun refreshPortablePreferences() {
        state = state.copy(
            punctuationMode = StylizationStylePreferences.optionsForSelected(this).punctuation,
            emojiMode = StylizationStylePreferences.optionsForSelected(this).resolvedEmojiMode,
            profanityFilterEnabled = StylizationStylePreferences.optionsForSelected(this).profanityFilterEnabled,
            selectedStyle = TextStyle.fromApiId(Prefs.getStylizationStyle(this)),
            customInstruction = Prefs.getStylizationCustomInstruction(this),
            customStyles = CustomStylePresets.list(this),
            canCreateCustomStyle = CustomStylePresets.canCreate(this),
            activeCustomStyleId = CustomStylePresets.activeId(this),
        )
    }

    private fun toggleStylization(requested: Boolean) {
        if (state.selfHosted) {
            updateServerChoice { StylizationServerPreferences.setStylizationEnabled(this, requested); true }
            return
        }
        if (!requested) {
            AndroidStylizationSettings.create(this).setEnabled(false)
            applyOfficialAccess()
        } else {
            StylizationConsent.requestEnable(this, enableAutomatic = true) { applyOfficialAccess() }
        }
    }

    private fun chooseServer(id: String?) {
        if (changingServer) return
        val connection = state.connections.find { it.id == id }
        if (connection != null && !connection.settings.hasConsent) {
            startActivity(SelfHostedServerActivity.connection(this, id, select = true))
            return
        }
        updateServerChoice { StylizationServerPreferences.chooseConnection(this, id) }
    }

    private fun selectPrompt(id: String?) {
        if (changingServer) return
        if (id != null && StylizationServerPreferences.selfHostedRoute(this, manualEdit = true) == null) {
            val active = state.connections.find { it.id == state.activeServerId }
            startActivity(SelfHostedServerActivity.connection(this, active?.id, select = active != null))
            return
        }
        updateServerChoice {
            StylizationServerPreferences.chooseDictationPrompt(this, id, updateEnabled = false)
        }
    }

    private fun updateServerChoice(save: () -> Boolean) {
        changingServer = true
        lifecycleScope.launch {
            try {
                if (withContext(Dispatchers.IO) { save() }) {
                    (application as com.govorun.lite.LiteApp).keyboardSettingsChanged()
                } else state = state.copy(notice = "Не удалось сохранить выбор. Попробуйте ещё раз.")
                applyOfficialAccess()
            } finally { changingServer = false }
        }
    }

    private fun openAccess() {
        if (com.govorun.lite.network.NetworkPolicy.activeRefusal(this) != null) {
            state = state.copy(notice = getString(R.string.stylization_service_temporarily_unavailable))
        } else if (!GovorunAccountRepository.state.value.signedIn) {
            startActivity(Intent(this, AccountActivity::class.java)
                .putExtra(AccountActivity.EXTRA_RETURN_TO_STYLIZATION, true))
        } else {
            startActivity(Intent(this, SubscriptionActivity::class.java))
        }
    }

    private fun applyOfficialAccess() {
        val account = GovorunAccountRepository.state.value
        val localConsent = Prefs.hasStylizationConsent(this, StylizationTerms.CURRENT_VERSION)
        val own = StylizationServerPreferences.mode(this) == StylizationServerMode.SELF_HOSTED
        val enabled = if (own) StylizationServerPreferences.stylizationEnabled(this)
            else officialStyleSelected(Prefs.isStylizationEnabled(this), account)
        val keyboard = DictationSurfaceSettings.current(this) == DictationSurface.KEYBOARD
        val processing = account.styleProcessingPresentation()
        state = state.copy(
            configured = officialConfigured,
            enabled = enabled,
            signedIn = account.signedIn,
            canEnable = account.hasEntitlement,
            selfHosted = own,
            reviewAppRules = !own && com.govorun.lite.stylization.AppDictationImprovement.needsReview(this) &&
                com.govorun.lite.ui.filter.manualRules(this).isNotEmpty(),
            keyboard = keyboard,
            holdPlain = RecordingModePrefs.isHoldPlain(this),
            connections = StylizationServerPreferences.connections(this),
            activeServerId = StylizationServerPreferences.selectedConnectionId(this),
            ownPrompts = if (own) SelfHostedStylePresets.list(this) else emptyList(),
            hasGeneralPrompt = own && StylizationServerPreferences.settings(this).generalPrompt.isNotBlank(),
            selectedOwnPrompt = if (own &&
                StylizationServerPreferences.resolvedPrompt(this) != null) StylizationServerPreferences.selectedStyle(this) else null,
            status = officialStatus(),
            hasAccess = account.hasEntitlement,
            termsAccepted = !currentOnlineTermsActionRequired(localConsent, account),
            processingReady = processing.ready,
            processingMessage = processing.message,
            networkRefusal = account.networkRefusal,
        )
    }

    private fun acceptTerms() {
        StylizationConsent.requestEnable(this) { _ ->
            val account = GovorunAccountRepository.state.value
            val localConsent = Prefs.hasStylizationConsent(this, StylizationTerms.CURRENT_VERSION)
            state = state.copy(
                enabled = Prefs.isStylizationEnabled(this),
                termsAccepted = !currentOnlineTermsActionRequired(localConsent, account),
            )
        }
    }

    private fun officialStatus(): String {
        val account = GovorunAccountRepository.state.value
        if (Prefs.isStylizationEnabled(this) && currentOnlineTermsActionRequired(
                Prefs.hasStylizationConsent(this, StylizationTerms.CURRENT_VERSION),
                account,
            )
        ) {
            return "Примите обновлённые условия, чтобы продолжить стилизацию"
        }
        return when (officialStylizationAccessState(account)) {
            OfficialStylizationAccessState.SIGN_IN_REQUIRED ->
                "Войдите в аккаунт, чтобы включить улучшение текста"
            OfficialStylizationAccessState.ENTITLEMENT_REQUIRED ->
                "Для стилей нужен активный доступ"
            OfficialStylizationAccessState.TERMS_VERSION_MISMATCH ->
                getString(R.string.stylization_service_temporarily_unavailable)
            OfficialStylizationAccessState.ONLINE_CONSENT_REQUIRED ->
                "Примите условия интернет-обработки"
            OfficialStylizationAccessState.PROTOCOL_UNAVAILABLE ->
                getString(R.string.stylization_service_temporarily_unavailable)
            OfficialStylizationAccessState.READY ->
                account.styleProcessingPresentation().message ?: "Официальные стили доступны"
        }
    }

    private fun setProfanityFilterEnabled(enabled: Boolean) {
        if (state.selfHosted) return
        StylizationStylePreferences.setSelectedOptions(
            this,
            StylizationStylePreferences.optionsForSelected(this).copy(
                profanityFilterEnabled = enabled,
            ),
        )
        GovorunAccountRepository.recordPortablePreferenceChange(
            this,
            profanityFilterEnabled = enabled,
        )
        state = state.copy(profanityFilterEnabled = enabled)
    }

    private fun setEmojiMode(mode: EmojiMode) {
        if (state.selfHosted) return
        StylizationStylePreferences.setSelectedOptions(
            this,
            StylizationStylePreferences.optionsForSelected(this).withEmojiMode(mode),
        )
        GovorunAccountRepository.recordPortablePreferenceChange(
            this,
            emojiEnabled = mode.enabled,
            emojiMode = mode.apiId,
        )
        state = state.copy(emojiMode = mode)
    }

    private fun setReducedPunctuationEnabled(enabled: Boolean) {
        if (state.selfHosted) return
        val punctuation = if (enabled) PunctuationMode.LESS else PunctuationMode.NORMAL
        StylizationStylePreferences.setSelectedOptions(
            this,
            StylizationStylePreferences.optionsForSelected(this).copy(
                punctuation = punctuation,
            ),
        )
        GovorunAccountRepository.recordPortablePreferenceChange(
            this,
            reducedPunctuation = enabled,
            punctuationMode = punctuation.apiId,
        )
        state = state.copy(punctuationMode = punctuation)
    }

    private fun selectStyle(style: TextStyle) {
        if (state.selfHosted) return
        if (style == TextStyle.CUSTOM &&
            !CustomStylePolicy.isValid(state.customInstruction)
        ) {
            return
        }
        if (style != TextStyle.CUSTOM) {
            GovorunAccountRepository.recordSyncedContentChange(this)
        }
        Prefs.setStylizationStyle(this, style.apiId)
        if (style != TextStyle.CUSTOM) {
            GovorunAccountRepository.recordPortablePreferenceChange(this, defaultStyle = style.apiId)
        }
        refreshPortablePreferences()
    }

    private fun selectCustomStyle(id: String) {
        if (state.selfHosted) return
        if (!AndroidCustomStyles.create(this).select(id)) return
        refreshPortablePreferences()
    }

    private fun saveCustomStyle(id: String?, name: String, instruction: String, options: com.govorun.lite.model.stylization.StyleOptions) {
        if (state.selfHosted) return
        AndroidCustomStyles.create(this).saveInLibrary(id, name, instruction, options) ?: return
        refreshPortablePreferences()
    }

    private fun deleteCustomStyle(id: String) {
        if (state.selfHosted) return
        AndroidCustomStyles.create(this).delete(id)
        refreshPortablePreferences()
    }

    private fun setCustomInstruction(value: String) {
        val instruction = CustomStylePolicy.normalize(value)
        if (!CustomStylePolicy.isValid(instruction)) return
        AndroidCustomStyles.create(this).saveActiveInstruction(instruction) ?: return
        state = state.copy(
            selectedStyle = TextStyle.CUSTOM,
            customInstruction = instruction,
        )
    }

    companion object {
        const val EXTRA_OPEN_CUSTOM_EDITOR = "open_custom_style_editor"
    }
}
