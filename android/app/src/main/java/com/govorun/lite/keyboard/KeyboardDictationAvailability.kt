// SPDX-License-Identifier: GPL-3.0-only
package com.govorun.lite.keyboard

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.view.inputmethod.EditorInfo
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Job
import com.govorun.lite.service.InputFieldFilter

internal fun keyboardDictationUnavailable(context: Context, target: EditorInfo?): String? = when {
    target?.packageName.isNullOrEmpty() || InputFieldFilter.isPasswordField(target) ->
        "Голос недоступен для этого поля"
    context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED ->
        "Разрешите микрофон в настройках Говоруна"
    else -> null
}


internal const val MICROPHONE_READY_TIMEOUT_MS = 15_000L
// Rebinding the IME creates a new session while the previous recorder may
// still own the process-wide recognition engine during cancellation.
internal val cancelledKeyboardRecording = AtomicReference<Job?>()

internal fun trackCancelledKeyboardRecording(job: Job?) {
    if (job == null || job.isCompleted) return
    cancelledKeyboardRecording.set(job)
    job.invokeOnCompletion { cancelledKeyboardRecording.compareAndSet(job, null) }
}
