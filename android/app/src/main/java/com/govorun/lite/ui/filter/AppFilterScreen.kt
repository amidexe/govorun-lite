package com.govorun.lite.ui.filter

import android.content.Context
import android.content.Intent
import android.graphics.drawable.Drawable
import android.widget.ImageView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.viewinterop.AndroidView
import com.adamglin.PhosphorIcons
import com.adamglin.phosphoricons.Regular
import com.adamglin.phosphoricons.regular.PlusCircle
import com.adamglin.phosphoricons.regular.X
import com.product.ui.*

internal data class AppRuleItem(
    val label: String, val packageName: String, val icon: Drawable?,
    val excluded: Boolean = false, val installed: Boolean = true,
)

internal fun installedRuleApps(context: Context, saved: Set<String>): List<AppRuleItem> {
    val manager = context.packageManager
    val launchers = manager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        .associateBy { it.activityInfo.packageName }
    return ((launchers.keys - context.packageName) + saved).map { id ->
        val info = launchers[id]?.activityInfo?.applicationInfo ?: try {
            manager.getApplicationInfo(id, 0)
        } catch (_: android.content.pm.PackageManager.NameNotFoundException) { null }
        AppRuleItem(info?.loadLabel(manager)?.toString() ?: id, id,
            info?.loadIcon(manager), id in saved, info != null)
    }.sortedBy { it.label.lowercase() }
}

internal fun filterAppRules(apps: List<AppRuleItem>, query: String): List<AppRuleItem> =
    apps.filter { it.installed && (it.label.contains(query.trim(), true) || it.packageName.contains(query.trim(), true)) }

@Composable
internal fun AppFilterScreen(
    title: String, section: String, apps: List<AppRuleItem>?, selected: Map<String, String?>,
    onBack: () -> Unit, onAdd: (String) -> Unit, onRemove: (String) -> Unit,
    onEdit: ((String) -> Unit)? = null, before: (@Composable () -> Unit)? = null,
) {
    var picking by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    val closePicker = { picking = false; query = "" }
    BackHandler(enabled = picking, onBack = closePicker)
    ProductSettingsScaffold(if (picking) "Добавить приложение" else title, if (picking) closePicker else onBack) { insets ->
        if (picking) {
            Column(Modifier.fillMaxSize().padding(insets).padding(horizontal = ProductTokens.Spacing.Section)) {
                OutlinedTextField(query, { query = it },
                    Modifier.fillMaxWidth().padding(vertical = ProductTokens.Spacing.Md),
                    label = { Text("Найти приложение") }, singleLine = true)
                val matches = remember(apps, query) { apps?.let { filterAppRules(it, query) } }
                when {
                    matches == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    matches.isEmpty() -> SettingsSection { SettingsInfoRow(title = "Приложения не найдены") }
                    else -> LazyColumn(contentPadding = PaddingValues(bottom = ProductTokens.Spacing.Section),
                        verticalArrangement = Arrangement.spacedBy(ProductTokens.Settings.CellGap)) {
                        itemsIndexed(matches, key = { _, app -> app.packageName }) { index, app ->
                            val top = if (index == 0) ProductTokens.Settings.GroupRadius else ProductTokens.Settings.CellRadius
                            val bottom = if (index == matches.lastIndex) ProductTokens.Settings.GroupRadius else ProductTokens.Settings.CellRadius
                            Surface(shape = RoundedCornerShape(top, top, bottom, bottom), color = MaterialTheme.colorScheme.pageCard) {
                                val added = app.packageName in selected
                                RuleRow(app, if (added) "Добавлено" else null, click = when {
                                    !added -> ({ closePicker(); onAdd(app.packageName) })
                                    onEdit != null -> ({ closePicker(); onEdit(app.packageName) })
                                    else -> null
                                })
                            }
                        }
                    }
                }
            }
        } else {
            LazyColumn(Modifier.fillMaxSize().padding(insets), contentPadding = productSettingsPadding(),
                verticalArrangement = Arrangement.spacedBy(ProductTokens.Settings.GroupGap)) {
                if (before != null) item { before() }
                if (apps != null) item {
                    SettingsSection(section) {
                        for (app in apps.filter { it.packageName in selected }) {
                            RuleRow(app, selected[app.packageName], onEdit?.let { { it(app.packageName) } },
                                remove = { onRemove(app.packageName) })
                            ProductDivider()
                        }
                        SettingsLinkRow(PhosphorIcons.Regular.PlusCircle, "Добавить приложение", onClick = { picking = true })
                    }
                }
                if (apps == null) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            }
        }
    }
}

@Composable
private fun RuleRow(app: AppRuleItem, subtitle: String?, click: (() -> Unit)?, remove: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().heightIn(min = ProductTokens.Settings.Row)
        .then(if (click != null) Modifier.clickable(role = Role.Button, onClick = click) else Modifier)
        .padding(horizontal = ProductTokens.Settings.RowInset, vertical = ProductTokens.Spacing.Sm),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(ProductTokens.Settings.IconGap)) {
        app.icon?.let { icon ->
            AndroidView(factory = { ImageView(it) }, update = { it.setImageDrawable(icon) },
                modifier = Modifier.size(ProductTokens.Settings.LeadingIcon))
        }
        Column(Modifier.weight(1f)) {
            Text(app.label, style = MaterialTheme.typography.bodyLarge)
            if (!app.installed) Text("Не установлено", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (!subtitle.isNullOrBlank()) Text(subtitle, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (remove != null) IconButton(onClick = remove) {
            Icon(PhosphorIcons.Regular.X, "Убрать " + app.label)
        }
    }
}
