package com.govorun.lite.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.govorun.lite.account.GovorunAccountRepository
import com.govorun.lite.stylization.*
import com.govorun.lite.account.officialStyleSelected
import com.govorun.lite.ui.design.GovorunTheme
import com.govorun.lite.ui.filter.*
import com.product.ui.SettingsSection
import com.product.ui.SettingsSwitchRow
import com.product.ui.ProductChoiceSheet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class StylizationAppRulesActivity : ComponentActivity() {
    private var visit by mutableIntStateOf(0)

    override fun onResume() {
        super.onResume()
        visit++
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            GovorunTheme {
                val connection = remember(visit) { DictationAppRules.connection(this) }
                key(connection) { Rules(connection, visit) }
            }
        }
    }

    @Composable
    private fun Rules(connection: String?, visit: Int) {
        var apps by remember { mutableStateOf<List<AppRuleItem>?>(null) }
        var rules by remember(visit) { mutableStateOf(manualRules(this)) }
        val serverName = if (connection == null) "Говорун" else StylizationServerPreferences.activeConnectionTitle(this) ?: "Свой сервер"
        val choices = remember(visit) {
            buildMap {
                put("off", "Без улучшения")
                ManualTextStyles.catalog(this@StylizationAppRulesActivity)
                    .filterNot { it.id == ManualTextStyles.DICTATION || it.fixesErrors }
                    .forEach { put(it.id, it.name) }
            }
        }
        fun officialProfiles() = if (connection == null) StylizationStylePreferences.appProfiles(this) else emptyMap()
        var profiles by remember(visit) { mutableStateOf(officialProfiles()) }
        fun save(id: String, style: String?) {
            if (connection != DictationAppRules.connection(this)) { finish(); return }
            DictationAppRules.save(this, id, style)
            rules = manualRules(this)
            profiles = officialProfiles()
        }
        var chats by remember(visit) { mutableStateOf(DictationAppRules.chats(this)) }
        val account by GovorunAccountRepository.state.collectAsStateWithLifecycle()
        val automatic = if (connection != null) StylizationServerPreferences.stylizationEnabled(this)
            else officialStyleSelected(com.govorun.lite.util.Prefs.isStylizationEnabled(this),
                account)
        var editing by rememberSaveable { mutableStateOf<String?>(null) }
        val summaries = rules.mapValues { (pkg, value) ->
            val label = choices[value] ?: "Стиль по умолчанию"
            val profile = profiles[pkg]
            if (pkg in chats && value != "off") "$label · пропуск ИИ-чатов включён"
            else if (profile != null && (profile.emojiMode != null || profile.emojiEnabled != null || profile.reducedPunctuationEnabled != null))
                label + " · свои параметры" else label
        }
        AppFilterScreen("Правила для приложений", serverName, apps, summaries, ::finish,
            onAdd = { editing = it }, onRemove = { save(it, null) }, onEdit = { editing = it }, before = {
                val catalog = apps
                if (automatic && catalog != null) {
                    val installed = remember(catalog) { installedPopularChats(catalog) }
                    if (installed.isNotEmpty() || chats.isNotEmpty()) {
                        val names = appRuleNames(catalog, if (chats.isEmpty()) installed else chats.intersect(installed))
                        SettingsSection {
                            SettingsSwitchRow(title = "Пропускать ИИ-чаты",
                                summary = names.joinToString().ifEmpty { "Выбранные чаты не установлены" },
                                checked = chats.isNotEmpty(), onCheckedChange = { checked ->
                                    if (connection == DictationAppRules.connection(this)) {
                                        DictationAppRules.setChats(this, if (checked) installed else emptySet())
                                        chats = DictationAppRules.chats(this)
                                    } else finish()
                                })
                        }
                    }
                }
            })
        editing?.let { id ->
            ProductChoiceSheet(title = apps?.find { it.packageName == id }?.label ?: id,
                selected = rules[id] ?: "", options = listOf("") + choices.keys,
                optionLabel = { choices[it] ?: "Стиль по умолчанию" },
                onSelected = { save(id, it.ifEmpty { null }) }, onDismissRequest = { editing = null })
        }
        LaunchedEffect(visit) {
            apps = withContext(Dispatchers.IO) { installedRuleApps(this@StylizationAppRulesActivity, rules.keys + chats) }
            if (connection == null) AppDictationImprovement.reviewed(this@StylizationAppRulesActivity)
        }
    }
}
