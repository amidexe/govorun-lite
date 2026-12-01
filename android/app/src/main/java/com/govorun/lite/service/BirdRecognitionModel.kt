package com.govorun.lite.service

import android.content.Context
import android.util.Log
import com.govorun.lite.model.GigaAmModel
import com.govorun.lite.transcriber.OfflineTranscriber
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Prepares recognition while this connected accessibility service supplies the floating bird. */
internal class BirdRecognitionModel(private val context: Context, private val scope: CoroutineScope) {
    private var standby: Job? = null

    fun update(birdEnabled: Boolean) {
        if (!birdEnabled) {
            standby?.cancel()
            standby = null
        } else if (standby == null) {
            standby = scope.launch(Dispatchers.IO) {
                if (GigaAmModel.isInstalled(context)) {
                    try {
                        OfflineTranscriber.getInstance(context)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        Log.w("LiteAccessibility", "Could not prepare bird recognition", error)
                    }
                }
            }
        }
    }
}
