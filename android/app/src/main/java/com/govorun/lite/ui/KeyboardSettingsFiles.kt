package com.govorun.lite.ui

import android.app.Application
import android.net.Uri
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.adamglin.PhosphorIcons
import com.adamglin.phosphoricons.Regular
import com.adamglin.phosphoricons.regular.Archive
import com.adamglin.phosphoricons.regular.DownloadSimple
import com.adamglin.phosphoricons.regular.UploadSimple
import com.govorun.lite.transfer.*
import com.product.ui.ProductAlertDialog
import com.product.ui.ProductModalSheet
import com.product.ui.ProductTokens
import com.product.ui.SettingsDestination
import com.product.ui.SettingsDestinationList
import kotlinx.coroutines.*
import java.time.LocalDate

@Composable
internal fun keyboardBackupDestination(owner: ComponentActivity, onChanged: () -> Unit): SettingsDestination {
    var showActions by rememberSaveable { mutableStateOf(false) }
    val model = remember(owner) { ViewModelProvider(owner)[KeyboardFileModel::class.java] }
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json"), model::save)
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument(), model::open)
    LaunchedEffect(model.state) {
        when (val state = model.state) {
            is FileState.Create -> {
                model.state = FileState.Picking(state.bytes)
                try {
                    create.launch("Моя клавиатура " + LocalDate.now() + ".json")
                } catch (_: Exception) {
                    model.pickerFailed()
                }
            }
            is FileState.Done -> {
                if (state.refresh) onChanged()
                Toast.makeText(owner, state.message, Toast.LENGTH_SHORT).show()
                model.state = FileState.Idle
            }
            else -> Unit
        }
    }
    if (showActions && model.state == FileState.Idle) {
        KeyboardBackupSheet(
            onDismiss = { showActions = false },
            onSave = {
                showActions = false
                model.start()
            },
            onRestore = {
                showActions = false
                try {
                    open.launch(arrayOf("*/*"))
                } catch (_: Exception) {
                    model.pickerFailed()
                }
            },
        )
    }
    val cancel = { model.state = FileState.Idle }
    when (val state = model.state) {
        is FileState.Confirm -> ProductAlertDialog(
            onDismissRequest = cancel,
            title = { Text("Заменить настройки клавиатуры?") },
            text = if (state.personal || state.plan.skipped) ({
                Text(listOfNotNull(
                    "Личные эмодзи из файла заменят текущие.".takeIf { state.personal },
                    "Часть настроек будет пропущена.".takeIf { state.plan.skipped },
                ).joinToString(" "))
            }) else null,
            confirmButton = { TextButton({ model.restore(state.plan) }) { Text("Восстановить") } },
            dismissButton = { TextButton(cancel) { Text("Отмена") } },
        )
        else -> Unit
    }
    return SettingsDestination(
        "Резервная копия", PhosphorIcons.Regular.Archive, "Сохранить или восстановить настройки",
    ) { if (model.state == FileState.Idle) showActions = true }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun KeyboardBackupSheet(onDismiss: () -> Unit, onSave: () -> Unit, onRestore: () -> Unit) {
    ProductModalSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = ProductTokens.Spacing.Section, vertical = ProductTokens.Spacing.Xl),
            verticalArrangement = Arrangement.spacedBy(ProductTokens.Spacing.Xl),
        ) {
            Text("Резервная копия", style = MaterialTheme.typography.titleLarge)
            SettingsDestinationList(listOf(
                SettingsDestination(
                    "Сохранить в файл", PhosphorIcons.Regular.DownloadSimple,
                    "Оформление, параметры набора, кнопки панели, наборы символов и избранные эмодзи",
                    onSave,
                ),
                SettingsDestination(
                    "Восстановить из файла", PhosphorIcons.Regular.UploadSimple,
                    "Настройки клавиатуры изменятся только после подтверждения",
                    onRestore,
                ),
            ))
            Text(
                "Личный словарь и содержимое буфера обмена в копию не входят.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

internal sealed interface FileState {
    data object Idle : FileState
    data object Busy : FileState
    class Create(val bytes: ByteArray) : FileState
    class Picking(val bytes: ByteArray) : FileState
    class Confirm(val plan: Restore, val personal: Boolean) : FileState
    class Done(val message: String, val refresh: Boolean = false) : FileState
}

// Keep pending contents in memory across rotation. Never put user data in saved instance state.
internal class KeyboardFileModel(app: Application) : AndroidViewModel(app) {
    var state by mutableStateOf<FileState>(FileState.Idle)
    private val files by lazy { KeyboardFiles(app) }

    private fun runTask(error: String, task: () -> FileState) {
        if (state == FileState.Busy) return
        state = FileState.Busy
        viewModelScope.launch {
            state = try {
                withContext(Dispatchers.IO) { task() }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: SettingsChanged) {
                FileState.Done("Настройки изменились. Откройте файл ещё раз.", true)
            } catch (_: IncompleteRestore) {
                FileState.Done("Восстановление прервано. Проверьте настройки.", true)
            } catch (_: Exception) {
                FileState.Done(error)
            }
        }
    }

    fun pickerFailed() { state = FileState.Done("Не удалось открыть выбор файла") }

    fun start() {
        if (state != FileState.Idle) return
        runTask("Не удалось собрать настройки") {
            FileState.Create(SettingsFile.keyboard(files.snapshot()))
        }
    }

    fun save(uri: Uri?) {
        val pending = state as? FileState.Picking
        if (uri == null) { state = FileState.Idle; return }
        runTask("Не удалось сохранить файл") {
            files.save(uri, checkNotNull(pending).bytes)
            FileState.Done("Настройки сохранены")
        }
    }

    fun open(uri: Uri?) {
        if (uri == null) return
        runTask("Не удалось открыть файл") {
            val plan = files.open(uri) ?: return@runTask FileState.Done("Файл повреждён или не поддерживается")
            if (plan.after.isEmpty()) FileState.Done(
                if (plan.skipped) "Нет подходящих изменений" else "Настройки уже совпадают"
            )
            else FileState.Confirm(plan, plan.after.keys.any { SettingFields.find(it)?.scope == Scope.PERSONAL })
        }
    }

    fun restore(plan: Restore) = runTask("Не удалось восстановить настройки") {
        files.apply(plan)
        FileState.Done("Настройки восстановлены", true)
    }
}
