package com.govorun.lite.stylization

import android.content.Context
import com.govorun.lite.BuildConfig
import com.govorun.lite.R
import com.govorun.lite.account.GovorunAccountRepository
import com.govorun.lite.account.officialStylizationAccessState
import com.govorun.lite.model.stylization.OfficialStylizationSnapshot
import com.govorun.lite.model.stylization.EmojiMode
import com.govorun.lite.model.stylization.PunctuationMode
import com.govorun.lite.model.stylization.StyleOptions
import com.govorun.lite.model.stylization.StylizationClientOutcome
import com.govorun.lite.model.stylization.StylizationFallbackReason
import com.govorun.lite.model.stylization.StylizationInputMode
import com.govorun.lite.model.stylization.StylizationRequestFailure
import com.govorun.lite.model.stylization.StylizationRequestStyle
import com.govorun.lite.model.stylization.StylizationResponse
import com.govorun.lite.model.stylization.StylizationResult
import com.govorun.lite.model.stylization.StylizationSelection
import com.govorun.lite.model.stylization.StylizationSkipReason
import com.govorun.lite.model.stylization.TextStyle
import com.govorun.lite.stylization.SelfHostedStylePresets.KEYBOARD_STYLE_PREFIX
import com.govorun.lite.util.AppLog
import com.govorun.lite.util.HomePreferences
import com.govorun.lite.util.Prefs
import kotlinx.coroutines.CancellationException

/** Android composition and adapters for the SDK-independent processing scenario. */
internal class StylizationCoordinator(
    context: Context,
    client: StylizationClient? = null,
    private val selfHostedClientFactory: (SelfHostedServerSettings) -> StylizationClient =
        { OpenAiCompatibleStylizationClient(it) },
    private val hasInternet: (Context) -> Boolean = NetworkAvailability::hasUsableNetwork,
) {
    private val appContext = context.applicationContext
    private val explicitClient = client ?: ConfiguredStylizationClient(appContext, explicitEdit = true)
    private val client = client ?: ConfiguredStylizationClient(appContext)

    suspend fun process(
        recognizedText: String,
        inputMode: StylizationInputMode,
        packageName: String? = null,
        styleValue: String? = null,
        /** Another product's request ([ProductLabel.ECHO] for Echo's): Govorun's server only, whatever the person chose for
         *  dictation, counted under that product's own line. */
        product: String? = null,
    ): StylizationResult = process(recognizedText, inputMode, packageName, styleValue, product, keyboardEdit = false)

    suspend fun processAutomaticDictation(text: String, mode: StylizationInputMode, app: String) =
        process(text, mode, app, null, null, keyboardEdit = false, appRule = app, source = ImprovementSource.DICTATION)

    suspend fun processManualEdit(text: String, styleId: String, packageName: String? = null): StylizationResult =
        process(text, StylizationInputMode.CONFIRM, packageName, styleId, null, keyboardEdit = true, manualEdit = true,
            source = ImprovementSource.TEXT)

    suspend fun processDictationOverride(text: String, styleId: String, appRule: String? = null): StylizationResult =
        if (styleId == ManualTextStyles.DICTATION) process(text, StylizationInputMode.CONFIRM, appRule,
            styleValue = null, product = null, keyboardEdit = false, manualEdit = true, showDictationFeedback = true,
            appRule = appRule, source = ImprovementSource.DICTATION)
        else process(text, StylizationInputMode.CONFIRM, null, styleId, null, keyboardEdit = true,
            manualEdit = true, showDictationFeedback = true, source = ImprovementSource.DICTATION)

    private suspend fun process(
        recognizedText: String,
        inputMode: StylizationInputMode,
        packageName: String?,
        styleValue: String?,
        product: String?,
        keyboardEdit: Boolean,
        manualEdit: Boolean = false,
        showDictationFeedback: Boolean = !manualEdit && product == null,
        appRule: String? = null,
        source: ImprovementSource? = null,
    ): StylizationResult = DiagnosticAttempt.collect(appContext) {
        val ports = AndroidPorts(styleValue, product, keyboardEdit, manualEdit, appRule, source)
        if (keyboardEdit && styleValue != null && styleValue != ManualTextStyles.DICTATION &&
            styleValue.startsWith(KEYBOARD_STYLE_PREFIX) != ports.selfHostedSelected()) {
            return@collect StylizationResult(recognizedText, skipReason = StylizationSkipReason.STYLIZATION_DISABLED)
        }
        val ticket = StyleProcessingFeedback.begin(ports.sessionGeneration(), ports.selfHostedSelected(), showDictationFeedback)
        try {
            SharedStylizationExecutor(ports).process(recognizedText, inputMode, packageName,
                digest = kotlin.coroutines.coroutineContext[TextOperation]?.requestClass == "digest", product = product != null).also {
                if (it.skipReason != null) StyleProcessingFeedback.cancel(ticket)
                else StyleProcessingFeedback.finish(ticket,
                    if (it.usedFallback) it.fallbackReason ?: StylizationFallbackReason.REQUEST_FAILED else null)
            }
        } finally { StyleProcessingFeedback.cancel(ticket) }
    }

    suspend fun reportClientOutcome(
        outcomePass: String?, outcome: StylizationClientOutcome?, latencyBucket: String,
    ) {
        if (outcomePass == null) return
        try {
            // No delivery attempt: settle usage without sending an outcome to Styles.
            if (outcome == null) client.checkpointUsage()
            else client.reportClientOutcome(outcomePass, outcome, latencyBucket)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            AppLog.log(appContext, "Stylization: client outcome report failed error=${error.javaClass.simpleName}")
        }
    }

    private inner class AndroidPorts(private val styleValue: String?, private val product: String?,
                                     private val keyboardEdit: Boolean, private val manualEdit: Boolean, private val appRule: String?,
                                     private val source: ImprovementSource?) : SharedStylizationPorts {
        private var preparationMilliseconds = 0L
        private val typedTextServer = if (keyboardEdit) StylizationServerPreferences.mode(appContext) else null
        private val ownRoute = StylizationServerPreferences.selfHostedRoute(appContext, manualEdit)
        override fun selfHostedEnabled() = manualEdit || StylizationServerPreferences.stylizationEnabled(appContext)
        override fun storageAvailable() = GovorunAccountRepository.state.value.secureStorageProblem == null
        override fun sessionGeneration() = GovorunAccountRepository.state.value.sessionGeneration
        override suspend fun prepareAccess(requiredCredits: Int) {
            preparationMilliseconds = GovorunAccountRepository.joinDictationPreparation(requiredCredits)
        }
        override fun customDraftActive() = CustomStyleDraftSession.isActive()
        // Only the person's refusal counts: a server in the home network keeps working without internet.
        override fun networkRefused() = com.govorun.lite.network.NetworkPolicy.activeRefusal(appContext) != null
        override fun selfHostedSelected() =
            (typedTextServer ?: StylizationServerPreferences.mode(appContext)) == StylizationServerMode.SELF_HOSTED

        override fun officialState(): OfficialStylizationSnapshot {
            val account = GovorunAccountRepository.state.value
            return OfficialStylizationSnapshot(
                enabled = manualEdit || Prefs.isStylizationEnabled(appContext),
                acceptedTermsVersion = Prefs.getStylizationConsentVersion(appContext),
                currentTermsVersion = StylizationTerms.CURRENT_VERSION,
                accessState = officialStylizationAccessState(account),
                serviceAvailable = account.onlineService.available,
                starter = account.styleAccess.type == "starter",
            )
        }

        override fun officialConfigured() = BuildConfig.OFFICIAL_STYLES_API_URL.isNotBlank()
        override fun hasInternet() = hasInternet(appContext)
        override fun resolveStyle(packageName: String?): StylizationSelection {
            if (keyboardEdit && (styleValue == null || styleValue == ManualTextStyles.PROOFREAD)) {
                return StylizationSelection(true, StylizationRequestStyle.Proofread, null,
                    StyleOptions(emojiMode = EmojiMode.OFF), appContext.getString(R.string.manual_edit_fix))
            }
            val currentDictationStyle = styleValue == ManualTextStyles.DICTATION
            val resolved = StylizationStylePreferences.resolve(appContext, appRule,
                styleValue.takeUnless { currentDictationStyle }, explicitDictationStyle = currentDictationStyle, forAutomaticDictation = appRule != null)
            return StylizationSelection(resolved.enabled, resolved.style,
                resolved.customPreset?.instruction ?: if (resolved.style == TextStyle.CUSTOM) {
                    Prefs.getStylizationCustomInstruction(appContext)
                } else null, resolved.options,
                resolved.displayName(appContext))
        }

        override suspend fun request(text: String, mode: StylizationInputMode,
                                     selection: StylizationSelection, characters: Int): StylizationResponse = try {
            if (typedTextServer != null) check(typedTextServer == StylizationServerPreferences.mode(appContext))
            DiagnosticAttempt.current?.recordRequestCharacters(text.length)
            // A product label selects the existing product allowance; the operation context is forwarded unchanged.
            kotlinx.coroutines.withContext(product?.let(::ProductLabel) ?: source ?: kotlin.coroutines.EmptyCoroutineContext) {
                (if (manualEdit) explicitClient else client).stylize(text, selection.style, mode, selection.instruction,
                    selection.options.punctuation, selection.options.emojiEnabled,
                    selection.options.profanityFilterEnabled, selection.options.resolvedEmojiMode,
                    preparationMillis = preparationMilliseconds)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            throw StylizationRequestFailure(requestFailureReason(error))
        }

        override suspend fun processSelfHosted(text: String, mode: StylizationInputMode): StylizationResult {
            if (typedTextServer != null &&
                (typedTextServer != StylizationServerPreferences.mode(appContext) || !selfHostedEnabled())) {
                return StylizationResult(text, skipReason = StylizationSkipReason.STYLIZATION_DISABLED)
            }
            val route = ownRoute
            if (route == null || StylizationServerPreferences.selfHostedRoute(appContext, manualEdit) != route)
                return StylizationResult(text, skipReason = StylizationSkipReason.STYLIZATION_DISABLED)
            val settings = route.settings
            val presetId = styleValue?.takeIf { keyboardEdit && it != ManualTextStyles.DICTATION }
                ?.removePrefix(KEYBOARD_STYLE_PREFIX)
                ?: appRule?.let { DictationAppRules.ownPrompts(appContext)[it] }
                    ?.takeIf { id -> ManualTextStyles.catalog(appContext).any { it.id == id } }
                    ?.removePrefix(KEYBOARD_STYLE_PREFIX)
            val prompt = StylizationServerPreferences.resolvedPrompt(appContext, presetId)
                ?: return StylizationResult(text, skipReason = StylizationSkipReason.STYLIZATION_DISABLED)
            val effort = prompt.reasoningEffort.takeUnless { it == SelfHostedReasoningEffort.DEFAULT }
                ?: settings.reasoningEffort
            return SelfHostedProcessing.process(text, styleName = prompt.displayName(appContext),
                record = { LocalDiagnosticJournal.recordTiming(appContext, it.encode()) },
            ) {
                require(settings.isComplete && settings.hasConsent)
                selfHostedClientFactory(settings.copy(reasoningEffort = effort)).stylize(text = text, style = TextStyle.CUSTOM,
                    inputMode = mode, instruction = prompt.instruction,
                    punctuationMode = PunctuationMode.NORMAL, emojiEnabled = false,
                    profanityFilterEnabled = false)
            }.takeIf { StylizationServerPreferences.selfHostedRoute(appContext, manualEdit) == route }
                ?: StylizationResult(text, skipReason = StylizationSkipReason.STYLIZATION_DISABLED)
        }

        override fun didStyle(starter: Boolean) {
            if (product == null) HomePreferences.recordImprovementUse(appContext)
            if (starter) HomePreferences.dismissStarterGuidance(appContext)
        }

        override fun recordResult(result: StylizationResult) {
            val outcome = when {
                result.usedFallback -> StylizationDiagnosticOutcome.FALLBACK
                result.skipReason != null -> StylizationDiagnosticOutcome.SKIPPED
                else -> StylizationDiagnosticOutcome.STYLED
            }
            val reason = result.fallbackReason?.let(::diagnosticReason)
                ?: result.skipReason?.let { StylizationDiagnosticReason.valueOf(it.name) }
                ?: StylizationDiagnosticReason.SUCCESS
            StylizationDiagnosticsStore.record(appContext, outcome, reason)
            GovorunAccountRepository.recordStyleFailure(reason.apiId)
            AppLog.log(appContext, "Stylization: outcome=${outcome.name} reason=${reason.name}")
        }
    }
}
