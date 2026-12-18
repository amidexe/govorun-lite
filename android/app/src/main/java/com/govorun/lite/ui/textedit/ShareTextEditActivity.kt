package com.govorun.lite.ui.textedit

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.lifecycleScope
import com.govorun.lite.ui.StylizationActivity
import com.govorun.lite.ui.SettingsActivity

/** Receives plain text from the Android share sheet. */
class ShareTextEditActivity : ComponentActivity() {
    private var session: ManualTextEditSession? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val text = if (intent.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            runCatching { intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString() }.getOrNull()
        } else null
        if (text.isNullOrBlank()) {
            finish()
            return
        }
        val work = ManualTextEditSession(this, lifecycleScope, text)
        session = work
        enableEdgeToEdge()
        setContent {
            ManualTextEditPanel(work, shared = true, close = ::finish, openNetwork = { SettingsActivity.openNetwork(this, it) }) {
                startActivity(Intent(this, StylizationActivity::class.java))
            }
        }
    }

    override fun onResume() {
        super.onResume()
        session?.refresh()
    }

    override fun onDestroy() {
        session?.close()
        super.onDestroy()
    }
}
