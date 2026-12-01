package com.govorun.lite.ui

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.govorun.lite.R
import com.govorun.lite.account.GovorunAccountRepository
import com.govorun.lite.shared.SharedDictionary
import com.govorun.lite.ui.design.GovorunTheme
import com.govorun.lite.util.AppLog
import com.govorun.lite.util.HomePreferences
import com.govorun.lite.util.Prefs

class DictionaryActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val saved = Prefs.getDictionary(this)
        val initial = if (saved.isBlank()) {
            getString(R.string.dict_starter_template)
        } else {
            saved
        }
        setContent {
            GovorunTheme {
                DictionaryScreen(
                    initialText = initial,
                    initialSavedText = saved,
                    initialPhonetic = Prefs.dictationPhonetics(this),
                    onPhonetic = { Prefs.setDictationPhonetics(this, it) },
                    initialEnabled = Prefs.isDictionaryEnabled(this),
                    initialShowOnHome = HomePreferences.showDictionaryOnHome(this),
                    onBack = ::finish,
                    onEnabled = {
                        GovorunAccountRepository.recordSyncedContentChange(this)
                        Prefs.setDictionaryEnabled(this, it)
                        AppLog.log(this, "Dictionary enabled=$it")
                    },
                    onShowOnHome = {
                        HomePreferences.setShowDictionaryOnHome(this, it)
                        AppLog.log(this, "Dictionary home shortcut visible=$it")
                    },
                    onSave = ::saveAndClose,
                    onQuickSave = { previous, updated ->
                        if (Prefs.getDictionary(this) != previous) false else saveDictionary(updated, showConfirmation = false)
                    },
                )
            }
        }
    }

    private fun saveAndClose(value: String) {
        if (saveDictionary(value)) finish()
    }

    private fun saveDictionary(value: String, showConfirmation: Boolean = true): Boolean {
        try { SharedDictionary.validate(value) }
        catch (_: Exception) {
            Toast.makeText(this, R.string.dict_invalid, Toast.LENGTH_LONG).show()
            return false
        }
        GovorunAccountRepository.recordSyncedContentChange(this)
        Prefs.setDictionary(this, value)
        if (showConfirmation) Toast.makeText(this, R.string.dict_saved, Toast.LENGTH_SHORT).show()
        AppLog.log(this, "Dictionary saved")
        return true
    }

}
