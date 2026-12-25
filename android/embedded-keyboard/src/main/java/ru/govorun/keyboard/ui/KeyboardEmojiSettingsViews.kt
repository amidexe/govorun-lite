package ru.govorun.keyboard.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.product.ui.FeedCard
import com.product.ui.ProductDivider
import com.product.ui.ProductTokens
import com.product.ui.SettingsLinkRow
import com.product.ui.SettingsLinkSwitchRow
import com.product.ui.productFeedCard
import kotlinx.coroutines.delay
import ru.govorun.keyboard.R

@Composable
internal fun EmojiCategoryRow(title: String, preview: String, enabled: Boolean, open: () -> Unit, toggle: (Boolean) -> Unit) {
    SettingsLinkSwitchRow(title, preview, enabled, "Показывать «$title» в списке категорий", open, toggle)
}

@Composable
internal fun EmojiSettingsBrowser(
    modifier: Modifier,
    search: KeyboardEmojiSearch,
    all: List<String>,
    category: List<String>?,
    selected: Set<String>,
    destination: String,
    onToggle: (String) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val results = remember(query, category, all) {
        if (query.isBlank()) category ?: all else search.find(query, all)
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(ProductTokens.Spacing.Lg)) {
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(),
            singleLine = true, label = { Text("Поиск эмодзи") })
        Text("Отметьте эмодзи для набора «$destination»", style = MaterialTheme.typography.bodySmall)
        if (results.isEmpty()) Text("Ничего не найдено", style = MaterialTheme.typography.bodyMedium)
        val cell = ProductTokens.Size.TouchTarget
        LazyVerticalGrid(GridCells.Adaptive(cell), Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(ProductTokens.Spacing.Sm),
            verticalArrangement = Arrangement.spacedBy(ProductTokens.Spacing.Sm)) {
            gridItems(results, key = { it }) { emoji ->
                val checked = emoji in selected
                Surface(
                    color = if (checked) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = RoundedCornerShape(ProductTokens.Radius.Sm),
                    modifier = Modifier.height(cell).toggleable(checked, role = Role.Checkbox, onValueChange = { onToggle(emoji) })
                        .semantics { contentDescription = search.label(emoji) },
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(emoji, fontSize = 24.sp)
                        if (checked) Icon(painterResource(R.drawable.ic_done), contentDescription = null,
                            modifier = Modifier.align(Alignment.TopEnd).padding(ProductTokens.Spacing.Xs)
                                .size(ProductTokens.Size.SlotIcon))
                    }
                }
            }
        }
    }
}

@Composable
internal fun EmojiSettingsOrder(
    modifier: Modifier,
    ordered: List<String>,
    search: KeyboardEmojiSearch,
    onBrowse: () -> Unit,
    onRemove: (String) -> Unit,
    onMove: (String, String) -> Unit,
) {
    val state = rememberLazyListState()
    val move by rememberUpdatedState(onMove)
    var dragged by remember { mutableStateOf<String?>(null) }
    var dragY by remember { mutableFloatStateOf(0f) }
    val edge = with(LocalDensity.current) { 36.dp.toPx() }
    val handle = with(LocalDensity.current) { ProductTokens.Size.TouchTarget.toPx() }
    fun itemAt(y: Float) = state.layoutInfo.visibleItemsInfo.firstOrNull { y >= it.offset && y < it.offset + it.size }
        ?.key as? String
    val target = if (dragged != null) itemAt(dragY) else null
    val direction = when {
        dragged == null -> 0
        dragY < state.layoutInfo.viewportStartOffset + edge -> -1
        dragY > state.layoutInfo.viewportEndOffset - edge -> 1
        else -> 0
    }
    LaunchedEffect(dragged, direction) {
        if (direction == 0) return@LaunchedEffect
        while (dragged != null && state.scrollBy(direction * edge / 5) != 0f) delay(16)
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(ProductTokens.Spacing.Lg)) {
        FeedCard { SettingsLinkRow(title = "Добавить эмодзи", onClick = onBrowse) }
        if (ordered.isEmpty()) Text("Пока здесь нет эмодзи", style = MaterialTheme.typography.bodyMedium)
        else Text("Перетащите эмодзи за ручку слева", style = MaterialTheme.typography.bodySmall)
        LazyColumn(state = state, modifier = Modifier.productFeedCard()
            .clip(RoundedCornerShape(ProductTokens.Radius.Card))
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .pointerInput(state, handle) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                if (down.position.x !in 0f..handle) return@awaitEachGesture
                val from = itemAt(down.position.y) ?: return@awaitEachGesture
                down.consume()
                dragged = from
                dragY = down.position.y
                try {
                    while (true) {
                        val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id }
                            ?: break
                        if (change.isConsumed) break
                        dragY = change.position.y
                        change.consume()
                        if (!change.pressed) {
                            itemAt(dragY)?.let { move(from, it) }
                            break
                        }
                    }
                } finally {
                    dragged = null
                }
            }
        }) {
            items(ordered, key = { it }) { emoji ->
                val index = ordered.indexOf(emoji)
                val actions = buildList {
                    ordered.getOrNull(index - 1)?.let { target ->
                        add(CustomAccessibilityAction("Переместить выше") { onMove(emoji, target); true })
                    }
                    ordered.getOrNull(index + 1)?.let { target ->
                        add(CustomAccessibilityAction("Переместить ниже") { onMove(emoji, target); true })
                    }
                }
                Row(Modifier.fillMaxWidth().heightIn(min = ProductTokens.Size.Row)
                    .background(if (emoji == target) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow)
                    .semantics { customActions = actions },
                    verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.width(ProductTokens.Size.TouchTarget), contentAlignment = Alignment.Center) {
                        Icon(painterResource(R.drawable.ic_emoji_drag), contentDescription = null,
                            modifier = Modifier.size(ProductTokens.Size.TopBarActionIcon),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(emoji, fontSize = 24.sp, modifier = Modifier.padding(end = ProductTokens.Spacing.Xxl))
                    Text(search.label(emoji), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    IconButton(onClick = { onRemove(emoji) }) {
                        Icon(painterResource(R.drawable.ic_close), "Убрать ${search.label(emoji)}",
                            Modifier.size(ProductTokens.Size.TopBarActionIcon))
                    }
                }
                if (index != ordered.lastIndex) ProductDivider()
            }
        }
    }
}
