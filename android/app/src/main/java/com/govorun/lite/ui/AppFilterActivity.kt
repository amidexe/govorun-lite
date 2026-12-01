package com.govorun.lite.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.*
import com.govorun.lite.ui.design.GovorunTheme
import com.govorun.lite.ui.filter.*
import com.govorun.lite.util.Prefs
import com.product.ui.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class AppFilterActivity : ComponentActivity() {
    private var visit by mutableIntStateOf(0)

    override fun onResume() {
        super.onResume()
        visit++
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent { GovorunTheme { Filter(visit) } }
    }

    @Composable
    private fun Filter(visit: Int) {
        var mode by remember(visit) { mutableStateOf(Prefs.getAppFilterMode(this)) }
        var selected by remember(visit) { mutableStateOf(Prefs.getAppFilterPackages(this)) }
        var apps by remember { mutableStateOf<List<AppRuleItem>?>(null) }
        fun select(pkg: String, add: Boolean) {
            val current = Prefs.getAppFilterPackages(this)
            selected = if (add) current + pkg else current - pkg
            Prefs.setAppFilterPackages(this, selected)
        }
        fun changeMode(value: String) {
            mode = value
            Prefs.setAppFilterMode(this, value)
        }
        val include = mode == Prefs.APP_FILTER_WHITELIST
        AppFilterScreen("Где показывать птичку", if (include) "Показывать в приложениях" else "Скрывать в приложениях",
            apps, selected.associateWith { null }, ::finish, { select(it, true) }, { select(it, false) }) {
            SettingsSection("Показывать птичку") {
                SettingsRadioRow(title = "Кроме выбранных приложений", selected = !include, onClick = { changeMode(Prefs.APP_FILTER_BLACKLIST) })
                ProductDivider()
                SettingsRadioRow(title = "Только в выбранных приложениях", selected = include,
                    summary = if (include && selected.isEmpty()) "Пока список пуст, птичка видна во всех приложениях." else null,
                    onClick = { changeMode(Prefs.APP_FILTER_WHITELIST) })
            }
        }
        LaunchedEffect(visit) { apps = withContext(Dispatchers.IO) { installedRuleApps(this@AppFilterActivity, selected) } }
    }
}
