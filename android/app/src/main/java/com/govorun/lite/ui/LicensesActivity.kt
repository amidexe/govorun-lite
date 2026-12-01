package com.govorun.lite.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.govorun.lite.ui.design.GovorunTheme
import com.product.ui.ProductSettingsScaffold
import com.product.ui.ProductTokens
import com.product.ui.SettingsLinkRow
import com.product.ui.SettingsSection
import com.product.ui.productSettingsPadding
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class LicensesActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            GovorunTheme {
                val catalog by produceState<List<LicenseDocument>?>(null) {
                    value = withContext(Dispatchers.IO) { LicenseCatalog(assets).documents() }
                }
                LicenseBrowser(catalog, ::finish)
            }
        }
    }
}

@Composable
private fun LicenseBrowser(catalog: List<LicenseDocument>?, close: () -> Unit) {
    var group by rememberSaveable { mutableStateOf<String?>(null) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var search by rememberSaveable { mutableStateOf("") }
    val document = catalog?.firstOrNull { it.title == selected }
    val back: () -> Unit = {
        when {
            selected != null -> selected = null
            group != null -> { group = null; search = "" }
            else -> close()
        }
    }
    BackHandler(enabled = selected != null || group != null, onBack = back)
    val groups = remember(catalog) { catalog.orEmpty().map { it.group }.distinct() }
    val rows = remember(catalog, group, search) {
        catalog.orEmpty().filter { (group == null || it.group == group) && it.title.contains(search.trim(), ignoreCase = true) }
            .sortedBy { it.title.lowercase() }
    }
    val listState = key(group, search) { rememberLazyListState() }
    ProductSettingsScaffold(title = selected ?: group ?: "Лицензии", onBack = back) { padding ->
        val screen = Modifier.fillMaxSize().padding(padding)
        if (document != null) {
            key(document.title) { LicenseText(document, screen) }
        } else if (catalog != null) {
            Column(screen.padding(productSettingsPadding()), verticalArrangement = Arrangement.spacedBy(ProductTokens.Spacing.Md)) {
                OutlinedTextField(
                    value = search, onValueChange = { search = it }, singleLine = true,
                    label = { Text("Найти компонент") }, modifier = Modifier.fillMaxWidth(),
                )
                LazyColumn(state = listState, verticalArrangement = Arrangement.spacedBy(ProductTokens.Spacing.Sm)) {
                    if (group == null && search.isBlank()) {
                        items(groups, key = { it }) { name ->
                            SettingsSection { SettingsLinkRow(title = name) { group = name } }
                        }
                    } else {
                        items(rows, key = { it.title }) { row ->
                            SettingsSection { SettingsLinkRow(title = row.title) { selected = row.title } }
                        }
                        if (rows.isEmpty()) item { Text("Компонент не найден") }
                    }
                }
            }
        }
    }
}

@Composable
private fun LicenseText(document: LicenseDocument, modifier: Modifier) {
    val blocks by produceState<List<String>>(emptyList(), document) {
        value = withContext(Dispatchers.IO) {
            try {
                document.read().lineSequence().chunked(32).map { it.joinToString("\n") }.toList()
            } catch (_: IOException) {
                listOf("Документ недоступен")
            }
        }
    }
    LazyColumn(modifier, contentPadding = productSettingsPadding()) {
        items(blocks) { block ->
            SelectionContainer { Text(block, style = MaterialTheme.typography.bodyMedium) }
        }
    }
}
