// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.content.SharedPreferences
import ru.govorun.keyboard.R

internal const val CLIPBOARD_HISTORY = "keyboard_clipboard_history"
internal const val MAX_CLIPBOARD_TEXT = 4_096

internal object KeyboardClipboardPreferences {
    const val QUICK_PASTE = "keyboard_show_quick_paste"
    const val CLOSE_AFTER_PASTE = "keyboard_clipboard_close_after_paste"
    const val SIZE = "keyboard_clipboard_history_size"
    const val RETENTION = "keyboard_clipboard_history_retention"
    const val FONT = "keyboard_clipboard_history_font"

    val sizes = listOf(25, 50)
    val keys = setOf(CLIPBOARD_HISTORY, QUICK_PASTE, SIZE, RETENTION, FONT)

    enum class Retention(val millis: Long, val label: Int) {
        HOUR(3_600_000L, R.string.keyboard_clipboard_retention_hour),
        DAY(86_400_000L, R.string.keyboard_clipboard_retention_day),
        THREE_DAYS(259_200_000L, R.string.keyboard_clipboard_retention_three_days),
    }

    enum class Font(val sp: Float, val label: Int) {
        SMALL(13f, R.string.keyboard_clipboard_font_small),
        NORMAL(15f, R.string.keyboard_clipboard_font_normal),
        LARGE(18f, R.string.keyboard_clipboard_font_large),
    }

    data class Values(
        val enabled: Boolean,
        val size: Int,
        val retention: Retention,
        val font: Font,
        val quickPaste: Boolean,
        val closeAfterPaste: Boolean,
    )

    fun read(prefs: SharedPreferences) = Values(
        prefs.getBoolean(CLIPBOARD_HISTORY, false), size(prefs), retention(prefs), font(prefs), prefs.getBoolean(QUICK_PASTE, true),
        closeAfterPaste(prefs),
    )

    fun closeAfterPaste(prefs: SharedPreferences) = prefs.getBoolean(CLOSE_AFTER_PASTE, false)

    fun size(prefs: SharedPreferences) = prefs.getInt(SIZE, sizes.first())
        .takeIf { it in sizes } ?: sizes.first()

    fun retention(prefs: SharedPreferences) = Retention.entries.firstOrNull {
        it.name == prefs.getString(RETENTION, null)
    } ?: Retention.THREE_DAYS

    fun font(prefs: SharedPreferences) = Font.entries.firstOrNull {
        it.name == prefs.getString(FONT, null)
    } ?: Font.NORMAL
}
