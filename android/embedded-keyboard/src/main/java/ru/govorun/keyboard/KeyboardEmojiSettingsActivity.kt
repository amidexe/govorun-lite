package ru.govorun.keyboard

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import com.product.ui.ProductAlertDialog
import com.product.ui.ProductChoiceSheet
import com.product.ui.ProductDivider
import com.product.ui.ProductSettingsScaffold
import com.product.ui.ProductTokens
import com.product.ui.ProductTopAction
import com.product.ui.SettingsLinkRow
import com.product.ui.SettingsSection
import com.product.ui.SettingsSwitchRow
import com.product.ui.productSettingsPadding
import ru.govorun.keyboard.ui.*

class KeyboardEmojiSettingsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val catalog = KeyboardEmojiCatalog.load(assets)
        val prefs = KeyboardEmojiPreferences(this)
        val search by lazy { KeyboardEmojiSearch(assets) }
        setContent {
            (application as EmbeddedVoiceProvider).KeyboardSettingsTheme {
                EmojiSettings(catalog, { search }, prefs, ::finish)
            }
        }
    }
}

@Composable
private fun EmojiSettings(
    catalog: KeyboardEmojiCatalog,
    search: () -> KeyboardEmojiSearch,
    prefs: KeyboardEmojiPreferences,
    finish: () -> Unit,
) {
    val categories = remember(catalog) {
        EmojiCategory.entries.associateWith(catalog::categoryItems).filterValues { it.isNotEmpty() }
    }
    val all = remember(catalog) { catalog.entries.map { it.text }.distinct() }
    val sizeTitle = "Размер эмодзи"
    var emojiSize by remember { mutableStateOf(prefs.size) }
    var choosingSize by rememberSaveable { mutableStateOf(false) }
    var hidden by remember { mutableStateOf(prefs.hidden) }
    var pins by remember { mutableStateOf(prefs.pins) }
    var collections by remember { mutableStateOf(prefs.collections) }
    var editor by rememberSaveable { mutableStateOf<String?>(null) }
    var browser by rememberSaveable { mutableStateOf<String?>(null) }
    var editingName by rememberSaveable { mutableStateOf(false) }
    var choosingIcon by rememberSaveable { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf("") }
    var deleting by rememberSaveable { mutableStateOf(false) }
    var hasRecent by remember { mutableStateOf(prefs.recent.isNotEmpty()) }
    var showRecents by remember { mutableStateOf(prefs.showRecents) }
    var clearingRecent by rememberSaveable { mutableStateOf(false) }
    val collection = collections.firstOrNull { it.id == editor }
    val ordered = collection?.items ?: pins
    val category = categories.keys.firstOrNull { it.id == browser }
    val back = {
        when {
            browser != null -> browser = null
            editor != null -> editor = null
            else -> finish()
        }
    }
    fun update(collection: EmojiCollection) {
        prefs.saveCollection(collection)
        collections = prefs.collections
    }
    fun editItems(change: (List<String>) -> List<String>) {
        val target = collections.firstOrNull { it.id == editor }
        if (target != null) update(target.copy(items = change(target.items)))
        else {
            val values = change(pins)
            prefs.setPins(values)
            pins = values
        }
    }

    BackHandler(browser != null || editor != null, onBack = back)
    val title = when {
        browser != null -> category?.title ?: "Каталог эмодзи"
        editor != null -> collection?.title ?: "Закреплённые"
        else -> "Эмодзи клавиатуры"
    }
    val actions = if (editor != null && browser == null && collection != null) listOf(
        ProductTopAction(ImageVector.vectorResource(collection.icon(catalog)), "Выбрать значок набора") {
            choosingIcon = true
        },
        ProductTopAction(ImageVector.vectorResource(R.drawable.ic_clipboard_edit), "Переименовать категорию") {
            name = collection.title
            editingName = true
        },
        ProductTopAction(ImageVector.vectorResource(R.drawable.ic_record_trash), "Удалить категорию") {
            deleting = true
        },
    ) else emptyList()
    ProductSettingsScaffold(title, onBack = back, actions = actions) { padding ->
        val body = Modifier.fillMaxSize().padding(padding).imePadding()
        when {
            browser != null -> key(browser) {
                EmojiSettingsBrowser(body.padding(productSettingsPadding()), search(), all, category?.let(categories::get), ordered.toSet(),
                    collection?.title ?: "Закреплённые") { emoji ->
                    editItems { toggleEmojiItem(it, emoji) }
                }
            }
            editor != null -> EmojiSettingsOrder(
                body.padding(productSettingsPadding()), ordered, search(), onBrowse = { browser = ALL_EMOJI },
                onRemove = { emoji -> editItems { it - emoji } },
                onMove = { item, target -> editItems { moveEmojiItem(it, item, target) } },
            )
            else -> LazyColumn(
                modifier = body,
                contentPadding = productSettingsPadding(),
                verticalArrangement = Arrangement.spacedBy(ProductTokens.Spacing.Md),
            ) {
                item {
                    SettingsSection("Каталог") {
                        SettingsLinkRow(title = sizeTitle, summary = emojiSize.title, onClick = { choosingSize = true })
                        ProductDivider()
                        SettingsLinkRow(title = "Поиск по каталогу", summary = "По всем эмодзи, включая скрытые категории",
                            onClick = { browser = ALL_EMOJI })
                    }
                }
                item {
                    SettingsSection("Мои наборы") {
                        SettingsLinkRow(title = "Закреплённые", summary = emojiPreview(pins),
                            onClick = { editor = FAVORITES })
                        collections.forEach { item ->
                            ProductDivider()
                            EmojiCategoryRow(item.title, emojiPreview(item.items), item.enabled,
                                open = { editor = item.id }, toggle = { update(item.copy(enabled = it)) })
                        }
                        ProductDivider()
                        SettingsLinkRow(title = "Создать категорию", onClick = { name = ""; editingName = true })
                    }
                }
                item {
                    SettingsSection("Недавние") {
                        SettingsSwitchRow(title = "Показывать недавние эмодзи", checked = showRecents, onCheckedChange = {
                            prefs.showRecents = it
                            showRecents = it
                        })
                        if (hasRecent) {
                            ProductDivider()
                            SettingsLinkRow(title = "Очистить недавние эмодзи", onClick = { clearingRecent = true })
                        }
                    }
                }
                item {
                    SettingsSection("Готовые категории") {
                        categories.entries.forEachIndexed { index, (item, values) ->
                            if (index > 0) ProductDivider()
                            EmojiCategoryRow(item.title, emojiPreview(values), item.id !in hidden,
                                open = { browser = item.id },
                                toggle = { enabled ->
                                    prefs.setCategory(item, enabled)
                                    hidden = prefs.hidden
                                })
                        }
                    }
                }
            }
        }
    }
    if (choosingSize) ProductChoiceSheet(sizeTitle, emojiSize, EmojiSize.entries, EmojiSize::title,
        onSelected = {
            prefs.size = it
            emojiSize = it
            choosingSize = false
        },
        onDismissRequest = { choosingSize = false },
    )
    if (editingName) {
        val save = {
            val title = name.trim()
            if (collection == null) {
                editor = prefs.addCollection(title).id
                collections = prefs.collections
                browser = ALL_EMOJI
            } else update(collection.copy(title = title))
            editingName = false
        }
        ProductAlertDialog(onDismissRequest = { editingName = false },
            title = { Text(if (collection == null) "Новая категория" else "Название категории") },
            text = {
                OutlinedTextField(name, { name = it.take(28) }, singleLine = true, label = { Text("Название") })
            },
            confirmButton = { TextButton(onClick = save, enabled = name.isNotBlank()) { Text("Сохранить") } },
            dismissButton = { TextButton(onClick = { editingName = false }) { Text("Отмена") } })
    }
    if (choosingIcon && collection != null) {
        fun choose(icon: String?) {
            update(collection.copy(icon = icon))
            choosingIcon = false
        }
        ProductAlertDialog(onDismissRequest = { choosingIcon = false }, title = { Text("Значок набора") },
            text = {
                Column {
                    EmojiCategory.entries.chunked(4).forEach { group ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                            for (choice in group) {
                                IconButton(onClick = { choose(choice.id) }) {
                                    Icon(ImageVector.vectorResource(choice.icon), contentDescription = choice.title)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { choose(null) }) { Text("Автоматически") } },
            dismissButton = { TextButton(onClick = { choosingIcon = false }) { Text("Отмена") } })
    }
    if (clearingRecent) {
        ProductAlertDialog(onDismissRequest = { clearingRecent = false }, title = { Text("Очистить недавние эмодзи?") },
            confirmButton = { TextButton(onClick = {
                prefs.clearRecent()
                hasRecent = false
                clearingRecent = false
            }) { Text("Очистить") } },
            dismissButton = { TextButton(onClick = { clearingRecent = false }) { Text("Отмена") } })
    }
    if (deleting && collection != null) {
        ProductAlertDialog(onDismissRequest = { deleting = false }, title = { Text("Удалить категорию «${collection.title}»?") },
            confirmButton = { TextButton(onClick = {
                prefs.deleteCollection(collection.id)
                collections = prefs.collections
                deleting = false
                editor = null
            }) { Text("Удалить") } },
            dismissButton = { TextButton(onClick = { deleting = false }) { Text("Отмена") } })
    }
}

private fun emojiPreview(values: List<String>) =
    values.take(5).joinToString("  ").ifEmpty { "Пока пусто" }

private const val ALL_EMOJI = "all"
private const val FAVORITES = "favorites"
