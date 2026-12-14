package com.govorun.lite.util

import android.content.Context
import com.govorun.lite.model.GigaAmModel
import com.govorun.lite.storage.GovorunPreferences

internal object RecognitionVariantPrefs {
    const val STOCK = "stock"
    const val DEV = "dev"
    val options = listOf(STOCK, DEV)

    fun read(context: Context): String = GovorunPreferences.of(context, StorageKeys.PREFS_FILE)
        .getString(StorageKeys.Key.RECOGNITION_VARIANT, STOCK)
        .takeIf { it == STOCK || it == DEV } ?: STOCK

    /** Stored choice, falling back to stock when the optional Dev decoder is absent. */
    fun active(context: Context): String {
        val value = read(context)
        return if (value == DEV && !GigaAmModel.isDevDecoderInstalled(context)) STOCK else value
    }

    fun write(context: Context, value: String) {
        require(value == STOCK || value == DEV)
        GovorunPreferences.of(context, StorageKeys.PREFS_FILE).edit()
            .putString(StorageKeys.Key.RECOGNITION_VARIANT, value).apply()
    }

    fun decoderFile(context: Context): String =
        if (active(context) == DEV) GigaAmModel.DECODER_DEV else GigaAmModel.DECODER
}
