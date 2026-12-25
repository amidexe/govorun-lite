// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import ru.govorun.keyboard.ui.KeyboardStarterTheme

data class Palette(val background: Int, val key: Int, val special: Int, val text: Int, val accent: Int,
    val onAccent: Int = Color.rgb(0,44,70), val muted: Int = Color.GRAY, val pressed: Int = accent,
    val coloredContrast: Boolean = false, val accentEnter: Boolean = true,
    val neutralOverlays: Boolean = coloredContrast, val recordingHazeColor: Int? = null)
object Appearance {
    internal const val FILE = "appearance"
    fun prefs(c: Context) = c.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    fun palette(c: Context, mode: String? = null, color: String? = null): Palette {
        val p = prefs(c)
        val dark = when (mode ?: p.getString("mode", "system")) {
            "dark" -> true; "light" -> false
            else -> c.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        }
        val theme = color ?: p.getString("color", "dynamic")
        KeyboardStarterTheme.palette(theme, dark)?.let { return it }
        val legacyAccent = when (theme) {
            "green" -> "#C4EAD2"
            "plum" -> "#EBD2F2"
            "blue" -> "#D3E3FD"
            else -> null
        }
        if (legacyAccent == null && theme != "rose" && Build.VERSION.SDK_INT >= 31) return Palette(
            c.getColor(if (dark) android.R.color.system_neutral1_900 else android.R.color.system_neutral1_50),
            c.getColor(if (dark) android.R.color.system_neutral1_800 else android.R.color.system_neutral1_0),
            c.getColor(if (dark) android.R.color.system_neutral2_700 else android.R.color.system_neutral2_100),
            c.getColor(if (dark) android.R.color.system_neutral1_50 else android.R.color.system_neutral1_900),
            c.getColor(if (dark) android.R.color.system_accent1_200 else android.R.color.system_accent1_100),
            c.getColor(android.R.color.system_accent1_900),
            c.getColor(if (dark) android.R.color.system_neutral2_300 else android.R.color.system_neutral2_600),
            c.getColor(if (dark) android.R.color.system_neutral2_600 else android.R.color.system_neutral2_200))
        if(theme=="rose") return if(dark) Palette(Color.rgb(42,35,35),Color.rgb(61,51,51),Color.rgb(75,62,62),Color.rgb(246,233,233),Color.rgb(223,194,193),Color.rgb(55,33,34),Color.rgb(193,171,171),Color.rgb(99,77,77))
            else Palette(Color.rgb(246,236,235),Color.WHITE,Color.rgb(235,224,222),Color.rgb(55,49,49),Color.rgb(235,224,222),Color.rgb(55,49,49),Color.rgb(107,96,96),Color.rgb(221,204,202))
        val accent = Color.parseColor(legacyAccent ?: "#D3E3FD")
        return if (dark) Palette(Color.rgb(32,33,36), Color.rgb(48,49,52), Color.rgb(60,64,67), Color.rgb(232,234,237), accent,
            Color.rgb(27,44,67),Color.rgb(171,176,181),Color.rgb(80,85,92))
        else Palette(Color.rgb(231,233,236), Color.WHITE, Color.rgb(216,222,230), Color.rgb(32,33,36), accent,
            Color.rgb(27,44,67),Color.rgb(95,99,104),Color.rgb(200,211,228))
    }
    fun mix(from: Int, to: Int, amount: Float): Int {
        fun channel(a: Int, b: Int) = (a + (b - a) * amount).toInt()
        return Color.rgb(channel(Color.red(from), Color.red(to)), channel(Color.green(from), Color.green(to)),
            channel(Color.blue(from), Color.blue(to)))
    }
    fun background(color: Int, radius: Float) = GradientDrawable().apply { setColor(color); cornerRadius = radius }
}
