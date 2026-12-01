// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.adamglin.PhosphorIcons
import com.adamglin.phosphoricons.Regular
import com.adamglin.phosphoricons.regular.DotsSixVertical
import com.product.ui.ProductTokens
import com.product.ui.SettingsCells
import kotlin.math.abs
import ru.govorun.keyboard.R

@Composable
internal fun <T : Any> KeyboardReorderRows(
    items: List<T>,
    title: String? = null,
    label: @Composable (T) -> String,
    move: (Int, Int) -> Unit,
    row: @Composable (T, Modifier, @Composable () -> Unit) -> Unit,
) {
    val centers = remember(items) { mutableMapOf<Int, Float>() }
    var dragging by remember(items) { mutableIntStateOf(-1) }
    var target by remember(items) { mutableIntStateOf(-1) }
    var position by remember(items) { mutableFloatStateOf(0f) }
    SettingsCells(items.size, title = title) { index ->
        val item = items[index]
        key(item) {
            val background = if (target == index) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent
            val modifier = Modifier.background(background).onGloballyPositioned {
                centers[index] = it.positionInRoot().y + it.size.height / 2f
            }
            row(item, modifier) {
                val name = label(item)
                val handle = stringResource(R.string.keyboard_command_reorder, name)
                val moveUp = stringResource(R.string.keyboard_command_up, name)
                val moveDown = stringResource(R.string.keyboard_command_down, name)
                val actions = buildList {
                    if (index > 0) add(CustomAccessibilityAction(moveUp) { move(index, index - 1); true })
                    if (index < items.lastIndex) add(CustomAccessibilityAction(moveDown) { move(index, index + 1); true })
                }
                Box(
                    Modifier.size(ProductTokens.Size.TouchTarget)
                        .semantics(mergeDescendants = true) { contentDescription = handle; customActions = actions }
                        .focusable()
                        .pointerInput(items, index) {
                            detectDragGestures(
                                onDragStart = {
                                    dragging = index
                                    target = index
                                    position = centers[index] ?: 0f
                                },
                                onDragEnd = {
                                    if (target >= 0 && target != index) move(index, target)
                                    dragging = -1
                                    target = -1
                                },
                                onDragCancel = {
                                    dragging = -1
                                    target = -1
                                },
                            ) { change, delta ->
                                change.consume()
                                position += delta.y
                                target = centers.minByOrNull { abs(it.value - position) }?.key ?: index
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(PhosphorIcons.Regular.DotsSixVertical, null, Modifier.size(20.dp),
                        tint = if (dragging == index) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}
