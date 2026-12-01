package com.govorun.lite

import android.app.Application
import com.govorun.lite.account.GovorunAccountRepository
import com.govorun.lite.model.GigaAmModel
import com.govorun.lite.service.VolumeDictationTarget
import com.govorun.lite.util.AppLog
import com.govorun.lite.util.DictationSurfaceSettings
import com.govorun.lite.util.UiAppearancePrefs
import kotlin.concurrent.thread

open class LiteApp : Application() {
    internal open fun keyboardSettingsChanged() = Unit

    internal open fun keyboardVolumeTarget(): VolumeDictationTarget? = null

    protected open fun shouldInitializeMainProcess() = true

    override fun onCreate() {
        super.onCreate()
        if (!shouldInitializeMainProcess()) return
        DictationSurfaceSettings.migrateExclusiveMode(this)
        com.govorun.lite.stylization.AppDictationImprovement.migrate(this)
        UiAppearancePrefs.initialize(this)
        com.govorun.lite.diagnostics.AppLifecycleDiagnostics.collectPreviousExits(this)
        GovorunAccountRepository.initialize(this)
        com.govorun.lite.notifications.NotificationRepository.initialize(this)
        // Apps' smart tasks kept from before this start are tried at once.
        com.govorun.lite.api.smart.SmartRuntime.resume(this)

        // Extract the bundled GigaAM model from APK assets to filesDir on a
        // background thread. ONNX Runtime uses filesystem paths; assets are
        // read-only. Runs in parallel with welcome/permission onboarding
        // steps so by the time the user reaches the try-it step the copy is
        // already done on all but the slowest devices.
        thread(name = "model-extract", isDaemon = true, priority = Thread.NORM_PRIORITY - 1) {
            try {
                GigaAmModel.ensureInstalled(this)
            } catch (t: Throwable) {
                AppLog.log(this, "Model extract failed: ${t.message}")
            }
        }
    }
}
