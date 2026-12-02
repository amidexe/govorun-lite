// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.product.ui.ProductTokens
import ru.govorun.keyboard.Appearance
import ru.govorun.keyboard.KeyboardSurface

@Composable
internal fun KeyboardAppearancePreview(mode: String, color: String, borders: Boolean, height: Int, font: Int, weight: Int) {
    val context = LocalContext.current
    val palette = Appearance.palette(context, mode, color)
    val russian = Appearance.prefs(context).getString("language", "ru") != "en"
    val fontScale = LocalConfiguration.current.fontScale
    val dimensions = listOf(height, font, weight, fontScale)
    Column(Modifier.widthIn(max = 480.dp).fillMaxWidth().padding(bottom = ProductTokens.Spacing.Md)) {
        Text("Предпросмотр", style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(horizontal = ProductTokens.Spacing.Section, vertical = ProductTokens.Spacing.Sm))
        AndroidView(
            factory = {
                KeyboardSurface(it, action = {}, swipe = {}, cursor = {}, startDeleteRepeat = { null }).apply {
                    this.russian = russian
                    isFocusable = false
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                    setOnTouchListener { _, _ -> true }
                }
            },
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                .background(themeBrush(color, palette))
                .semantics { contentDescription = "Предпросмотр клавиатуры" },
            update = { keyboard ->
                keyboard.setThemePreview(palette, borders)
                if (keyboard.tag != dimensions) {
                    keyboard.tag = dimensions
                    keyboard.requestLayout()
                    keyboard.invalidate()
                }
            },
        )
    }
}
