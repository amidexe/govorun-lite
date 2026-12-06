package com.govorun.lite.ui

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.govorun.lite.R
import com.govorun.lite.account.GovorunAccountRepository
import com.govorun.lite.service.requestDictionaryTile
import com.govorun.lite.transcriber.DictionaryRuleEditor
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
                    regexEnabled = com.govorun.lite.util.DictionaryRegexPrefs.read(this),
                    initialPhonetic = Prefs.dictationPhonetics(this),
                    onPhonetic = { Prefs.setDictationPhonetics(this, it) },
                    initialEnabled = Prefs.isDictionaryEnabled(this),
                    initialShowOnHome = HomePreferences.showDictionaryOnHome(this),
                    onBack = ::finish,
                    onAddTile = { requestDictionaryTile() },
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
                    onQuickSave = { previous, updated -> saveDictionary(previous, updated, showConfirmation = false) },
                )
            }
        }
    }

    private fun saveAndClose(expected: String, value: String) {
        if (saveDictionary(expected, value)) finish()
    }

    private fun saveDictionary(expected: String, value: String, showConfirmation: Boolean = true): Boolean {
        val current = try { DictionaryRuleEditor.saveIfCurrent(this, expected, value) }
        catch (_: Exception) {
            Toast.makeText(this, R.string.dict_invalid, Toast.LENGTH_LONG).show()
            return false
        }
        if (!current) {
            if (showConfirmation) Toast.makeText(this, R.string.dict_changed_externally, Toast.LENGTH_LONG).show()
            return false
        }
        if (showConfirmation) Toast.makeText(this, R.string.dict_saved, Toast.LENGTH_SHORT).show()
        AppLog.log(this, "Dictionary saved")
        return true
    }

}
