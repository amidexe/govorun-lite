package com.govorun.lite.ui

import android.Manifest.permission.RECORD_AUDIO
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import com.govorun.lite.ui.design.GovorunTheme
import com.govorun.lite.util.HomePreferences
import com.product.ui.ProductAlertDialog

/** Permission only. Never retain the editor or replay the tap that requested access. */
class KeyboardMicrophoneActivity : ComponentActivity() {
    private val request = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        HomePreferences.setMicrophoneSettingsRequired(this, !granted && !shouldShowRequestPermissionRationale(RECORD_AUDIO))
        if (granted) HomePreferences.deferMicrophone(this, false)
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (checkSelfPermission(RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            finish()
            return
        }
        if (!HomePreferences.microphoneSettingsRequired(this) || shouldShowRequestPermissionRationale(RECORD_AUDIO)) {
            if (savedInstanceState == null) request.launch(RECORD_AUDIO)
            return
        }
        setContent {
            GovorunTheme {
                ProductAlertDialog(
                    onDismissRequest = ::finish,
                    title = { Text("Микрофон для диктовки") },
                    text = { Text("Откройте «Разрешения» и разрешите Говоруну доступ к микрофону.") },
                    confirmButton = {
                        TextButton(onClick = {
                            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.fromParts("package", packageName, null))
                            try { startActivity(intent) } catch (_: android.content.ActivityNotFoundException) {
                                startActivity(Intent(Settings.ACTION_SETTINGS))
                            }
                            finish()
                        }) { Text("Открыть настройки") }
                    },
                    dismissButton = { TextButton(onClick = ::finish) { Text("Позже") } },
                )
            }
        }
    }
}
