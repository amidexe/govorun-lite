// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.product.ui.SettingsSliderRow
import kotlin.math.roundToInt
import ru.govorun.keyboard.KeyboardHeight
import ru.govorun.keyboard.R

@Composable
internal fun KeyboardHeightSlider(landscape: Boolean, percent: Int, onChange: (Int) -> Unit) {
    val heights = KeyboardHeight.percentages
    SettingsSliderRow(
        title = stringResource(if (landscape) R.string.keyboard_height_landscape else R.string.keyboard_height_portrait),
        valueText = "${percent}%",
        value = percent.toFloat(),
        range = heights.first.toFloat()..heights.last.toFloat(),
        steps = (heights.last - heights.first) / KeyboardHeight.STEP - 1,
    ) { onChange(it.roundToInt()) }
}
