package com.govorun.lite.keyboard

import android.content.Context
import android.os.ParcelFileDescriptor

internal interface KeyboardRecordedAudio {
    val allowStyles: Boolean
    suspend fun recognize(context: Context, session: KeyboardDictationCapture, source: ParcelFileDescriptor): String
}
