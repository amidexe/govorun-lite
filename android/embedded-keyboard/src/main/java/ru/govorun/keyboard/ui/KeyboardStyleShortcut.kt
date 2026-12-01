// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.content.Context
import android.graphics.Color
import androidx.core.graphics.ColorUtils
import ru.govorun.keyboard.editor.keyboardTextEditIcon
import ru.govorun.keyboard.KeyboardCommand
import ru.govorun.keyboard.KeyboardEditStyle
import ru.govorun.keyboard.Palette
import ru.govorun.keyboard.R

internal enum class ShortcutIcon(val drawable: Int, val label: Int) {
    SPARKLES(com.product.ui.R.drawable.ic_keyboard_text_official, R.string.keyboard_shortcut_icon_sparkles),
    PEN(R.drawable.ic_keyboard_text_pen, R.string.keyboard_shortcut_icon_pen),
    CHECK(R.drawable.ic_keyboard_text_check, R.string.keyboard_shortcut_icon_check),
    LETTERS(R.drawable.ic_emoji_letters, R.string.keyboard_shortcut_icon_letters),
}

internal enum class ShortcutTone(val label: Int, private val light: Int, private val dark: Int) {
    THEME(R.string.keyboard_shortcut_tone_theme, 0, 0),
    BLUE(R.string.keyboard_shortcut_tone_blue, 0x22579C, 0xB2CDFF),
    GREEN(R.string.keyboard_shortcut_tone_green, 0x246641, 0xAAE1BF),
    PURPLE(R.string.keyboard_shortcut_tone_purple, 0x714699, 0xDFC2F4),
    ROSE(R.string.keyboard_shortcut_tone_rose, 0x9D385E, 0xF6B8CA);

    fun ink(palette: Palette): Int {
        if (this == THEME) return palette.muted
        val color = (if (Color.luminance(palette.background) < .5f) dark else light) or Color.BLACK
        return color.takeIf { ColorUtils.calculateContrast(it, palette.background) >= 4.5 } ?: palette.text
    }
}

internal data class KeyboardStyleShortcut(
    val style: KeyboardEditStyle,
    val icon: ShortcutIcon = ShortcutIcon.SPARKLES,
    val tone: ShortcutTone = ShortcutTone.THEME,
) {
    val key get() = "style:" + style.id
    val drawable get() = if (style.selfHosted) com.product.ui.R.drawable.ic_keyboard_text_own else icon.drawable
}

internal sealed interface KeyboardToolbarItem {
    val key: String
    val icon: Int
    fun name(context: Context): String
    fun ink(palette: Palette): Int = palette.muted

    data class Command(val command: KeyboardCommand, val selfHosted: Boolean = false) : KeyboardToolbarItem {
        override val key get() = command.name
        override val icon get() = if (command == KeyboardCommand.IMPROVE)
            keyboardTextEditIcon(selfHosted) else command.icon
        override fun name(context: Context) = context.getString(command.label)
    }

    data class Style(val shortcut: KeyboardStyleShortcut) : KeyboardToolbarItem {
        override val key get() = shortcut.key
        override val icon get() = shortcut.drawable
        override fun name(context: Context) = shortcut.style.name
        override fun ink(palette: Palette) = shortcut.tone.ink(palette)
    }
}
