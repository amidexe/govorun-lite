package com.govorun.lite.ui

import android.os.Bundle
import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.*
import androidx.lifecycle.lifecycleScope
import com.govorun.lite.LiteApp
import com.govorun.lite.model.stylization.CustomStylePreset
import com.govorun.lite.network.NetworkPolicy
import com.govorun.lite.model.stylization.PunctuationMode
import com.govorun.lite.model.stylization.StylizationInputMode
import com.govorun.lite.model.stylization.TextStyle
import com.govorun.lite.stylization.*
import com.govorun.lite.ui.design.GovorunTheme
import com.govorun.lite.ui.stylization.CustomStyleEditorScreen
import com.product.ui.SettingsCells
import kotlinx.coroutines.*

class SelfHostedServerActivity : ComponentActivity() {
    private var editor by mutableStateOf<SelfHostedConnectionEditor?>(null)
    private val selectAfterSave get() = intent.getBooleanExtra(EXTRA_SELECT, false)
    private var improvementEditor by mutableStateOf<ImprovementEditor?>(null)
    private var connectionJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val id = intent.getStringExtra(EXTRA_ID)
        when (intent.action) {
            ACTION_CONNECTION -> {
                val connection = id?.let { key -> StylizationServerPreferences.connections(this).find { it.id == key } }
                if (id != null && connection == null) { finish(); return }
                val notice = if (selectAfterSave) SelfHostedCheckResult("Разрешите передачу данных",
                    "Сохраните настройки, чтобы использовать этот сервер.") else null
                editor = SelfHostedConnectionEditor(connection, result = notice)
            }
            ACTION_PROMPT -> {
                val general = id == StylizationServerPreferences.GENERAL_STYLE
                val preset = if (general) generalPrompt() else SelfHostedStylePresets.list(this).find { it.id == id }
                if (id != null && preset == null) { finish(); return }
                editImprovement(preset, general)
            }
            else -> {
                startActivity(Intent(this, StylizationActivity::class.java))
                finish()
                return
            }
        }
        setContent {
            GovorunTheme {
                improvementEditor?.let { showImprovementEditor(it) }
                editor?.let { activeEditor ->
                    BackHandler(onBack = ::closeEditor)
                    SelfHostedConnectionScreen(activeEditor,
                        onName = { editor = activeEditor.copy(name = it.take(StylizationServerPreferences.MAX_CONNECTION_NAME_LENGTH)) },
                        onChange = ::editSettings, onCheck = ::checkServer, onCancelCheck = { connectionJob?.cancel() },
                        onSave = ::saveServer, onRemove = ::removeServer, onBack = ::closeEditor,
                        selectAfterSave = selectAfterSave)
                }
            }
        }
    }

    private fun generalPrompt() = CustomStylePreset(
        StylizationServerPreferences.GENERAL_STYLE, "Общий промпт", StylizationServerPreferences.settings(this).generalPrompt,
    )

    private fun editSettings(next: SelfHostedServerSettings) {
        val before = editor ?: return
        if (before.saving || before.testing) return
        editor = before.copy(
            settings = if (next.recipient == before.settings.recipient) next else next.copy(acceptedRecipient = ""),
            result = null,
            checked = null,
        )
    }

    private fun closeEditor() {
        if (editor?.saving == true) return
        connectionJob?.cancel()
        finish()
    }

    private fun saveServer() {
        val draft = editor?.takeIf { it.canSave } ?: return
        editor = draft.copy(saving = true)
        connectionJob = lifecycleScope.launch {
            val saved = withContext(Dispatchers.IO) {
                StylizationServerPreferences.saveConnection(this@SelfHostedServerActivity,
                    draft.original?.id, draft.name, draft.settings, draft.checked)
            }
            if (saved) {
                val requestedId = draft.original?.id
                if (selectAfterSave && requestedId != null) {
                    if (!withContext(Dispatchers.IO) { StylizationServerPreferences.chooseConnection(this@SelfHostedServerActivity, requestedId) }) {
                        editor = draft.copy(saving = false, result = SelfHostedCheckResult(
                            "Сервер сохранён, но не выбран", "Проверьте разрешение на передачу данных."))
                        return@launch
                    }
                }
                publishKeyboardSettings()
                finish()
            } else editor = draft.copy(result = SelfHostedCheckResult("Не удалось сохранить сервер", "Повторите попытку."))
        }
    }

    private fun removeServer() {
        val draft = editor ?: return
        val id = draft.original?.id ?: return
        if (draft.saving || draft.testing) return
        editor = draft.copy(saving = true)
        connectionJob = lifecycleScope.launch {
            val removed = withContext(Dispatchers.IO) {
                StylizationServerPreferences.removeConnection(this@SelfHostedServerActivity, id)
            }
            if (removed) {
                publishKeyboardSettings()
                finish()
            } else editor = draft.copy(result = SelfHostedCheckResult("Не удалось удалить сервер", "Повторите попытку."))
        }
    }

    private fun checkServer() {
        val form = editor?.takeIf { it.canSave && it.settings.hasConsent } ?: return
        val draft = form.copy(settings = form.settings.copy(
            model = form.settings.model.trim(), apiKey = form.settings.apiKey.trim(),
        ))
        if (NetworkPolicy.activeRefusal(this) != null) {
            editor = draft.copy(result = SelfHostedCheckResult("Сеть отключена для Говоруна"))
            return
        }
        val checking = draft.copy(testing = true, result = SelfHostedCheckResult("Проверяем подключение…"))
        editor = checking
        connectionJob = lifecycleScope.launch {
            val started = android.os.SystemClock.elapsedRealtime()
            var outcome = "failed"
            try {
                OpenAiCompatibleStylizationClient(draft.settings).stylize(
                    text = "это проверка подключения завтра встречаемся в 15:30",
                    style = TextStyle.CUSTOM, inputMode = StylizationInputMode.CONFIRM,
                    instruction = "Расставь знаки препинания в проверочной фразе.", punctuationMode = PunctuationMode.NORMAL,
                )
                outcome = "success"
                if (editor === checking) editor = draft.copy(
                    result = SelfHostedCheckResult("Сервер ответил", success = true), checked = draft.settings)
            } catch (error: CancellationException) {
                outcome = "cancelled"
                if (editor === checking) editor = draft.copy(result = SelfHostedCheckResult("Проверка отменена"))
                throw error
            } catch (error: Exception) {
                val httpStatus = (error as? StylizationHttpException)?.statusCode
                val auth = httpStatus == 401 || httpStatus == 403
                if (auth) outcome = "auth_failed"
                val detail = when {
                    auth -> "Проверьте API-ключ и доступ к модели."
                    httpStatus == 400 || httpStatus == 422 -> "Проверьте модель и уровень размышлений."
                    else -> "Проверьте адрес сервера и подключение к сети."
                }
                if (editor === checking) editor = draft.copy(
                    result = SelfHostedCheckResult("Сервер не прошёл проверку", detail), checked = null)
            } finally {
                LocalDiagnosticJournal.recordTiming(this@SelfHostedServerActivity,
                    SelfHostedDiagnostic(outcome, android.os.SystemClock.elapsedRealtime() - started).encode())
            }
        }
    }

    private fun editImprovement(preset: CustomStylePreset?, general: Boolean = false) {
        val effort = if (general) SelfHostedReasoningEffort.DEFAULT else preset?.let {
            StylizationServerPreferences.resolvedPrompt(this, it.id)?.reasoningEffort
        } ?: SelfHostedReasoningEffort.DEFAULT
        improvementEditor = ImprovementEditor(preset, effort, general = general)
    }

    @Composable
    private fun showImprovementEditor(draft: ImprovementEditor) {
        CustomStyleEditorScreen(
            preset = draft.preset, unlimitedInstruction = true, hideName = draft.general,
            showOptions = false, onBack = { if (!draft.saving) finish() },
            onSave = { id, name, instruction, _ ->
                updateImprovement {
                    if (draft.general) StylizationServerPreferences.saveGeneralPrompt(this, instruction)
                    else SelfHostedStylePresets.save(this, id, name, instruction, draft.effort) != null
                }
            },
            onDelete = draft.preset?.takeUnless { draft.general }?.let { preset ->
                { updateImprovement { SelfHostedStylePresets.delete(this, preset.id) } }
            },
            title = when {
                draft.general -> "Общий промпт"
                draft.preset == null -> "Новый промпт"
                else -> "Изменить промпт"
            },
            busy = draft.saving, error = draft.error,
            extraOptions = if (draft.general) null else {{
                SettingsCells(1, title = "Параметры модели") {
                    ReasoningEffortRow(draft.effort, { improvementEditor = draft.copy(effort = it) },
                        enabled = !draft.saving, inheritServer = true)
                }
            }},
        )
    }

    private fun updateImprovement(change: () -> Boolean) {
        val draft = improvementEditor?.takeUnless { it.saving } ?: return
        improvementEditor = draft.copy(saving = true, error = null)
        lifecycleScope.launch {
            if (withContext(Dispatchers.IO) { change() }) {
                publishKeyboardSettings()
                finish()
            } else improvementEditor = draft.copy(error = "Не удалось сохранить изменения. Повторите попытку.")
        }
    }

    private fun publishKeyboardSettings() = (application as LiteApp).keyboardSettingsChanged()

    companion object {
        private const val ACTION_CONNECTION = "edit_connection"
        private const val ACTION_PROMPT = "edit_prompt"
        private const val EXTRA_ID = "id"
        private const val EXTRA_SELECT = "select_after_save"

        internal fun connection(context: Context, id: String?, select: Boolean = false) =
            Intent(context, SelfHostedServerActivity::class.java).setAction(ACTION_CONNECTION)
                .putExtra(EXTRA_ID, id).putExtra(EXTRA_SELECT, select)

        internal fun prompt(context: Context, id: String?) =
            Intent(context, SelfHostedServerActivity::class.java).setAction(ACTION_PROMPT).putExtra(EXTRA_ID, id)
    }

    private data class ImprovementEditor(
        val preset: CustomStylePreset?,
        val effort: SelfHostedReasoningEffort,
        val general: Boolean,
        val saving: Boolean = false,
        val error: String? = null,
    )
}
