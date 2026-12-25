// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.*
import androidx.compose.ui.zIndex
import com.adamglin.PhosphorIcons
import com.adamglin.phosphoricons.Regular
import com.adamglin.phosphoricons.regular.PlusCircle
import com.product.ui.ProductTokens

@Composable
internal fun SymbolKeys(
    keys: List<String>,
    active: Int,
    enabled: Boolean,
    choose: (Int) -> Unit,
    move: (Int, Int) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val bounds = remember(keys.size) { mutableMapOf<Int, Rect>() }
    val onMove by rememberUpdatedState(move)
    var from by remember { mutableIntStateOf(-1) }
    var to by remember { mutableIntStateOf(-1) }
    var delta by remember { mutableStateOf(Offset.Zero) }
    fun clear() { from = -1; to = -1; delta = Offset.Zero }
    fun at(point: Offset) = bounds.entries.firstOrNull { it.value.contains(point) }?.key ?: -1
    val drag = if (!enabled) Modifier else Modifier.pointerInput(keys.size) {
        try {
            detectDragGesturesAfterLongPress(
                onDragStart = { from = at(it) },
                onDrag = { change, distance ->
                    if (from >= 0) {
                        change.consume()
                        delta += distance
                        to = at(change.position)
                    }
                },
                onDragEnd = {
                    if (from >= 0 && to >= 0 && from != to) onMove(from, to)
                    clear()
                },
                onDragCancel = ::clear,
            )
        } finally { clear() }
    }
    FlowRow(modifier = Modifier.fillMaxWidth().then(drag), horizontalArrangement = Arrangement.Center) {
        keys.forEachIndexed { index, glyph ->
            val moving = index == from
            val selected = index == active
            val tint = when {
                moving || selected -> colors.primary
                index == to -> colors.secondaryContainer
                else -> colors.surfaceContainerHigh
            }
            Box(
                Modifier.size(ProductTokens.Size.TouchTarget)
                    .onGloballyPositioned { bounds[index] = it.boundsInParent() }
                    .zIndex(if (moving) 1f else 0f)
                    .semantics {
                        this.selected = selected
                        if (enabled) customActions = buildList {
                            if (index > 0) add(CustomAccessibilityAction("Переместить раньше") { move(index, index - 1); true })
                            if (index < keys.lastIndex) add(CustomAccessibilityAction("Переместить позже") { move(index, index + 1); true })
                        }
                    }
                    .clickable(enabled = enabled || selected, role = Role.Button) { choose(index) },
            ) {
                Surface(
                    modifier = Modifier.fillMaxSize().padding(ProductTokens.Spacing.Xs).graphicsLayer {
                        translationX = if (moving) delta.x else 0f
                        translationY = if (moving) delta.y else 0f
                    },
                    color = tint,
                    contentColor = if (moving || selected) colors.onPrimary else colors.onSurface,
                    shape = RoundedCornerShape(ProductTokens.Radius.Md),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(glyph, style = MaterialTheme.typography.titleLarge, maxLines = 1)
                    }
                }
            }
        }
        if (keys.size < MAX_ROW_SYMBOLS) {
            IconButton(onClick = { choose(keys.size) }, enabled = enabled) {
                Icon(PhosphorIcons.Regular.PlusCircle, "Добавить символ", tint = colors.primary)
            }
        }
    }
}
