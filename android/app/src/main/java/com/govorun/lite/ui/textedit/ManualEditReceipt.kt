package com.govorun.lite.ui.textedit

import com.govorun.lite.model.stylization.StylizationClientOutcome

/** Main-thread state for one preview. Never retains the original or edited text. */
internal class ManualEditReceipt(
    private val finish: (String, StylizationClientOutcome?, String) -> Unit,
) {
    private var pass: String? = null
    private var latency = "unknown"
    private var failed = false

    fun begin(outcomePass: String?, latencyBucket: String) {
        close()
        pass = outcomePass
        latency = latencyBucket
        failed = false
    }

    fun attempted(success: Boolean) {
        if (success) complete(StylizationClientOutcome.DELIVERED)
        else failed = true // The user can still copy after a failed replacement.
    }

    fun close() {
        complete(if (failed) StylizationClientOutcome.INSERTION_FAILED else null)
    }

    private fun complete(outcome: StylizationClientOutcome?) {
        val token = pass ?: return
        pass = null
        finish(token, outcome, latency)
    }
}
