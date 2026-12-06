// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import com.adamglin.PhosphorIcons
import com.adamglin.phosphoricons.Regular
import com.adamglin.phosphoricons.regular.Keyboard
import com.product.ui.ProductTokens
import kotlinx.coroutines.flow.first

@Composable
internal fun KeyboardTestButton(openSetupIfNeeded: () -> Boolean) {
    var testing by remember { mutableStateOf(false) }
    val controller = LocalSoftwareKeyboardController.current
    val imeVisible by rememberUpdatedState(WindowInsets.ime.getBottom(LocalDensity.current) > 0)
    Box(Modifier.fillMaxWidth().padding(horizontal = ProductTokens.Settings.RowInset, vertical = ProductTokens.Spacing.Sm),
        contentAlignment = Alignment.CenterEnd) {
        if (testing) {
            val focus = remember { FocusRequester() }
            var text by remember { mutableStateOf("") }
            BasicTextField(text, { text = it }, Modifier.size(1.dp).alpha(0f).focusRequester(focus).clearAndSetSemantics {},
                singleLine = true)
            LaunchedEffect(Unit) {
                focus.requestFocus()
                controller?.show()
                snapshotFlow { imeVisible }.first { it }
                snapshotFlow { imeVisible }.first { !it }
                testing = false
            }
        }
        FloatingActionButton(onClick = {
            if (testing || imeVisible) {
                controller?.hide()
                testing = false
            } else if (!openSetupIfNeeded()) testing = true
        }) {
            Icon(PhosphorIcons.Regular.Keyboard, if (imeVisible) "Скрыть клавиатуру" else "Показать клавиатуру")
        }
    }
}
