package com.govorun.lite.stylization

import android.content.Context
import com.govorun.lite.BuildConfig
import com.govorun.lite.account.GovorunAccountRepository
import com.govorun.lite.account.officialStylizationActive
import com.govorun.lite.model.stylization.EmojiMode
import com.govorun.lite.model.stylization.PunctuationMode
import com.govorun.lite.model.stylization.StylizationClientOutcome
import com.govorun.lite.model.stylization.StylizationInputMode
import com.govorun.lite.model.stylization.StylizationResponse
import com.govorun.lite.model.stylization.StylizationRequestStyle

internal interface StylizationClient {
    suspend fun stylize(
        text: String,
        style: StylizationRequestStyle,
        inputMode: StylizationInputMode,
        instruction: String? = null,
        punctuationMode: PunctuationMode = PunctuationMode.NORMAL,
        emojiEnabled: Boolean = false,
        profanityFilterEnabled: Boolean = false,
        emojiMode: EmojiMode = EmojiMode.fromApiId(null, emojiEnabled),
        preparationMillis: Long = 0,
    ): StylizationResponse

    suspend fun checkpointUsage() = Unit

    suspend fun reportClientOutcome(
        outcomePass: String,
        outcome: StylizationClientOutcome,
        latencyBucket: String,
    ) = Unit
}

/** Local request origin. A style chosen explicitly during dictation still belongs to dictation. */
internal enum class ImprovementSource(val code: String) : kotlin.coroutines.CoroutineContext.Element {
    DICTATION("dictation"), TEXT("text");
    companion object Key : kotlin.coroutines.CoroutineContext.Key<ImprovementSource>
    override val key get() = Key
}

/** Current Promo transport. The removed shared-token endpoint is not a
 * fallback: all online text uses anonymous one-use passes and the official
 * provider disclosure. */
internal class ConfiguredStylizationClient(
    @Suppress("UNUSED_PARAMETER") appContext: Context, private val explicitEdit: Boolean = false,
) : StylizationClient {
    override suspend fun stylize(
        text: String, style: StylizationRequestStyle, inputMode: StylizationInputMode, instruction: String?,
        punctuationMode: PunctuationMode, emojiEnabled: Boolean, profanityFilterEnabled: Boolean,
        emojiMode: EmojiMode, preparationMillis: Long,
    ): StylizationResponse {
        val payload = org.json.JSONObject().put("text", text).put("style", style.apiId)
            .put("inputMode", inputMode.apiId).put("punctuationMode", punctuationMode.apiId)
            .put("reducedPunctuation", punctuationMode == PunctuationMode.LESS)
            .put("emojiEnabled", emojiEnabled).put("emojiMode", emojiMode.apiId)
            .put("profanityFilterEnabled", profanityFilterEnabled)
        if (explicitEdit) payload.put("explicitEdit", true)
        if (instruction != null) payload.put("instruction", instruction)
        kotlinx.coroutines.currentCoroutineContext()[ProductLabel]?.let { payload.put("product", it.value) }
        kotlinx.coroutines.currentCoroutineContext()[TextOperation]?.let {
            payload.put("textOperation", it.name).put("requestClass", it.requestClass)
        }
        val connectionId = kotlinx.coroutines.currentCoroutineContext()[PreparedStylesConnection]?.requestId()
        // This is a local core command field. Never attach it to the provider payload.
        val origin = kotlinx.coroutines.currentCoroutineContext()[ImprovementSource]
        val result = GovorunAccountRepository.sharedAccountCommand(org.json.JSONObject()
            .put("operation", "stylizationProcess")
            .put("improvementSource", origin?.code)
            .put("sessionGeneration", GovorunAccountRepository.state.value.sessionGeneration)
            .put("preparationMillis", preparationMillis).put("payload", payload)
            .put("requestId", connectionId ?: org.json.JSONObject.NULL))
        return StylizationResponse(result.getString("text"),
            result.optString("outcomePass").takeUnless { result.isNull("outcomePass") },
            result.getString("latencyBucket"))
    }

    override suspend fun checkpointUsage() {
        GovorunAccountRepository.sharedAccountCommand(org.json.JSONObject()
            .put("operation", "stylizationCheckpointUsage")
            .put("sessionGeneration", GovorunAccountRepository.state.value.sessionGeneration))
    }

    override suspend fun reportClientOutcome(outcomePass: String, outcome: StylizationClientOutcome, latencyBucket: String) {
        GovorunAccountRepository.sharedAccountCommand(org.json.JSONObject()
            .put("operation", "stylizationOutcome")
            .put("sessionGeneration", GovorunAccountRepository.state.value.sessionGeneration)
            .put("pass", outcomePass).put("outcome", outcome.apiId).put("latencyBucket", latencyBucket))
    }
}

internal class StylizationHttpException(
    val statusCode: Int,
    val responseBody: String = "",
    val retryAfterMillis: Long? = null,
) :
    Exception("Stylization HTTP $statusCode")
