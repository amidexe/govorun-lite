package ru.govorun.keyboard.ui

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import ru.govorun.keyboard.Appearance
import ru.govorun.keyboard.Palette

internal enum class KeyboardStarterTheme(
    val id: String,
    val displayName: String,
    private val light: Palette,
    private val dark: Palette = light,
    private val lightEnd: Int? = null,
    private val darkEnd: Int? = null,
) {
    MINT("mint", "Мята",
        Palette(
            background = 0xFFCFE9DC.toInt(), key = 0xFFF4FCF7.toInt(), special = 0xFFBFE2CF.toInt(),
            text = 0xFF17362C.toInt(), accent = 0xFFA2D4BD.toInt(), onAccent = 0xFF143B2F.toInt(),
            muted = 0xFF40574D.toInt(), pressed = 0xFFA9D3BC.toInt(),
        ),
        Palette(
            background = 0xFF142821.toInt(), key = 0xFF263E34.toInt(), special = 0xFF315043.toInt(),
            text = 0xFFE6F8EE.toInt(), accent = 0xFF9CD5BA.toInt(), onAccent = 0xFF163A2C.toInt(),
            muted = 0xFFB6CCBF.toInt(), pressed = 0xFF3A594D.toInt(),
        ),
    ),
    AZURE("azure", "Лазурь",
        Palette(
            background = 0xFFBAD7F4.toInt(), key = 0xFFE9F4FE.toInt(), special = 0xFFC9E1F8.toInt(),
            text = 0xFF17364E.toInt(), accent = 0xFF7CAFD9.toInt(), onAccent = 0xFF102A45.toInt(),
            muted = 0xFF3D536B.toInt(), pressed = 0xFFAAC9EC.toInt(),
        ),
        Palette(
            background = 0xFF15263E.toInt(), key = 0xFF273D59.toInt(), special = 0xFF34506D.toInt(),
            text = 0xFFE7F3FF.toInt(), accent = 0xFF9ACAF1.toInt(), onAccent = 0xFF152E48.toInt(),
            muted = 0xFFB9CEE4.toInt(), pressed = 0xFF3A5672.toInt(),
        ),
    ),
    PEONY("peony", "Пион",
        Palette(
            background = 0xFFF9EDF2.toInt(), key = 0xFFFFF9FC.toInt(), special = 0xFFF5DBE6.toInt(),
            text = 0xFF482C39.toInt(), accent = 0xFFEAC1D2.toInt(), onAccent = 0xFF492635.toInt(),
            muted = 0xFF65515C.toInt(), pressed = 0xFFE8D8E0.toInt(),
        ),
        Palette(
            background = 0xFF2A1D27.toInt(), key = 0xFF3F2A39.toInt(), special = 0xFF533447.toInt(),
            text = 0xFFFFEBF5.toInt(), accent = 0xFFE2B4CC.toInt(), onAccent = 0xFF432438.toInt(),
            muted = 0xFFDCC1D2.toInt(), pressed = 0xFF63445C.toInt(),
        ),
    ),
    PORCELAIN("porcelain", "Фарфор",
        Palette(
            background = 0xFFF1EAE0.toInt(), key = 0xFFFFFDFA.toInt(), special = 0xFFE8DCCE.toInt(),
            text = 0xFF302820.toInt(), accent = 0xFFEDDFCA.toInt(), onAccent = 0xFF443424.toInt(),
            muted = 0xFF594C3E.toInt(), pressed = 0xFFD8BFA1.toInt(),
        ),
        Palette(
            background = 0xFF29241F.toInt(), key = 0xFF3B332C.toInt(), special = 0xFF514336.toInt(),
            text = 0xFFF4EBDF.toInt(), accent = 0xFF51412F.toInt(), onAccent = 0xFFFFF0DA.toInt(),
            muted = 0xFFD3C3B1.toInt(), pressed = 0xFF5B4A39.toInt(),
        ),
    ),
    CASHMERE("cashmere", "Кашемир",
        Palette(
            background = 0xFFE7D3BA.toInt(), key = 0xFFF9F0E4.toInt(), special = 0xFFDEC5A5.toInt(),
            text = 0xFF3C2C1D.toInt(), accent = 0xFFCDA77F.toInt(), onAccent = 0xFF3B2516.toInt(),
            muted = 0xFF544532.toInt(), pressed = 0xFFD3B593.toInt(),
        ),
        Palette(
            background = 0xFF2E231C.toInt(), key = 0xFF47362B.toInt(), special = 0xFF574230.toInt(),
            text = 0xFFF9EDDF.toInt(), accent = 0xFFDDBA94.toInt(), onAccent = 0xFF412C1E.toInt(),
            muted = 0xFFD6C1AB.toInt(), pressed = 0xFF5D4A37.toInt(),
        ),
    ),
    GRAPHITE("graphite", "Графит",
        Palette(
            background = 0xFFDEE1E4.toInt(), key = 0xFFFBFCFD.toInt(), special = 0xFFD0D5DB.toInt(),
            text = 0xFF22272E.toInt(), accent = 0xFFA8B5C4.toInt(), onAccent = 0xFF192531.toInt(),
            muted = 0xFF48525E.toInt(), pressed = 0xFFBDC8D7.toInt(),
        ),
        Palette(
            background = 0xFF171919.toInt(), key = 0xFF292C2F.toInt(), special = 0xFF343A40.toInt(),
            text = 0xFFEFF1F2.toInt(), accent = 0xFF9EABB8.toInt(), onAccent = 0xFF1B232B.toInt(),
            muted = 0xFFBBC3CC.toInt(), pressed = 0xFF45505E.toInt(),
        ),
    ),
    CONTRAST("true_black", "Контраст",
        Palette(
            background = 0xFFFFFFFF.toInt(), key = 0xFFF3F3F3.toInt(), special = 0xFFE6E6E6.toInt(),
            text = 0xFF171717.toInt(), accent = 0xFF212121.toInt(), onAccent = 0xFFFFFFFF.toInt(),
            muted = 0xFF4F4F4F.toInt(), pressed = 0xFFD4D4D4.toInt(), accentEnter = false, neutralOverlays = true,
            recordingHazeColor = 0xFFC8C8C8.toInt(),
        ),
        Palette(
            background = 0xFF000000.toInt(), key = 0xFF191919.toInt(), special = 0xFF292929.toInt(),
            text = 0xFFF5F5F5.toInt(), accent = 0xFFE0E0E0.toInt(), onAccent = 0xFF171717.toInt(),
            muted = 0xFFB3B3B3.toInt(), pressed = 0xFF444444.toInt(), accentEnter = false, neutralOverlays = true,
        ),
    ),
    CONTRAST_BLUE("contrast_blue", "Глубокий синий",
        coloredContrastPalette(Color.WHITE, 0xFFD8E2EF.toInt(), 0xFF334969.toInt(), 0xFFBDCCE1.toInt()),
        coloredContrastPalette(Color.BLACK, 0xFF283B55.toInt(), 0xFF334969.toInt(), 0xFF405A7C.toInt()),
    ),
    CONTRAST_BURGUNDY("contrast_burgundy", "Бордовый",
        coloredContrastPalette(Color.WHITE, 0xFFEADDE3.toInt(), 0xFF60394D.toInt(), 0xFFDCC6D1.toInt()),
        coloredContrastPalette(Color.BLACK, 0xFF482E3C.toInt(), 0xFF60394D.toInt(), 0xFF754B60.toInt()),
    ),
    IRIS("iris", "Ирис",
        Palette(
            background = 0xFFDED4F6.toInt(), key = 0xFFF1EEFB.toInt(), special = 0xFFDBDAF2.toInt(),
            text = 0xFF30274D.toInt(), accent = 0xFFA7A6D9.toInt(), onAccent = 0xFF292247.toInt(),
            muted = 0xFF524667.toInt(), pressed = 0xFFC1B7E4.toInt(),
        ),
        Palette(
            background = 0xFF302643.toInt(), key = 0xFF403750.toInt(), special = 0xFF3F4663.toInt(),
            text = 0xFFF3EEFF.toInt(), accent = 0xFFBBAFE5.toInt(), onAccent = 0xFF34274E.toInt(),
            muted = 0xFFC9BFE2.toInt(), pressed = 0xFF56466D.toInt(),
        ),
        lightEnd = 0xFFB5C7EF.toInt(), darkEnd = 0xFF1B2B47.toInt(),
    ),
    LAGOON("lagoon", "Лагуна",
        Palette(
            background = 0xFFBCE7DB.toInt(), key = 0xFFE6F8F5.toInt(), special = 0xFFBBE4E1.toInt(),
            text = 0xFF123A42.toInt(), accent = 0xFF7BBEC4.toInt(), onAccent = 0xFF123037.toInt(),
            muted = 0xFF355760.toInt(), pressed = 0xFF9BCCCD.toInt(),
        ),
        Palette(
            background = 0xFF163C36.toInt(), key = 0xFF294755.toInt(), special = 0xFF315365.toInt(),
            text = 0xFFE7F6F7.toInt(), accent = 0xFF8ACDCB.toInt(), onAccent = 0xFF123439.toInt(),
            muted = 0xFFB3CECF.toInt(), pressed = 0xFF426072.toInt(),
        ),
        lightEnd = 0xFF93C9DB.toInt(), darkEnd = 0xFF152A44.toInt(),
    ),
    OPAL("opal", "Опал",
        Palette(
            background = 0xFFE6E4F0.toInt(), key = 0xFFF4F4FA.toInt(), special = 0xFFD4E1EE.toInt(),
            text = 0xFF27344C.toInt(), accent = 0xFF9DB2D2.toInt(), onAccent = 0xFF24354F.toInt(),
            muted = 0xFF45556C.toInt(), pressed = 0xFFB9C9E0.toInt(),
        ),
        Palette(
            background = 0xFF25293D.toInt(), key = 0xFF363F55.toInt(), special = 0xFF3E5066.toInt(),
            text = 0xFFEEF1FA.toInt(), accent = 0xFFAEBDE1.toInt(), onAccent = 0xFF273550.toInt(),
            muted = 0xFFBFC8DD.toInt(), pressed = 0xFF4C5C77.toInt(),
        ),
        lightEnd = 0xFFB6D1E4.toInt(), darkEnd = 0xFF1A3446.toInt(),
    ),
    MALACHITE("malachite", "Малахит",
        Palette(
            background = 0xFFDCEADB.toInt(), key = 0xFFF2F9F1.toInt(), special = 0xFFCFE4D3.toInt(),
            text = 0xFF253D34.toInt(), accent = 0xFF91BAA3.toInt(), onAccent = 0xFF203B30.toInt(),
            muted = 0xFF374F43.toInt(), pressed = 0xFFB0CBB8.toInt(),
        ),
        Palette(
            background = 0xFF22302C.toInt(), key = 0xFF34483E.toInt(), special = 0xFF40574B.toInt(),
            text = 0xFFE9F5ED.toInt(), accent = 0xFFA4C9AE.toInt(), onAccent = 0xFF244135.toInt(),
            muted = 0xFFB9CEC0.toInt(), pressed = 0xFF506859.toInt(),
        ),
        lightEnd = 0xFFA9CCB4.toInt(), darkEnd = 0xFF1D3E34.toInt(),
    ),
    GARNET("garnet", "Гранат",
        Palette(
            background = 0xFFF2E0DB.toInt(), key = 0xFFFCF4F4.toInt(), special = 0xFFEBD3D9.toInt(),
            text = 0xFF472D39.toInt(), accent = 0xFFC99AAA.toInt(), onAccent = 0xFF412A38.toInt(),
            muted = 0xFF604650.toInt(), pressed = 0xFFDDB6C3.toInt(),
        ),
        Palette(
            background = 0xFF35272C.toInt(), key = 0xFF483440.toInt(), special = 0xFF58414C.toInt(),
            text = 0xFFFAEDF2.toInt(), accent = 0xFFD5A8BD.toInt(), onAccent = 0xFF432B3A.toInt(),
            muted = 0xFFD6BAC8.toInt(), pressed = 0xFF694C5C.toInt(),
        ),
        lightEnd = 0xFFDDB8C7.toInt(), darkEnd = 0xFF472937.toInt(),
    );

    fun gradientEnd(background: Int): Int? = when (background) {
        light.background -> lightEnd
        dark.background -> darkEnd
        else -> null
    }

    companion object {
        fun find(id: String?) = entries.firstOrNull { it.id == id }

        fun palette(id: String?, dark: Boolean): Palette? {
            val theme = find(id) ?: return null
            return if (dark) theme.dark else theme.light
        }
    }
}

private fun coloredContrastPalette(background: Int, key: Int, accent: Int, pressed: Int): Palette {
    val text = if (background == Color.WHITE) accent else Color.WHITE
    return Palette(background, key, key, text, accent, onAccent = Color.WHITE, muted = text,
        pressed = pressed, coloredContrast = true, accentEnter = false)
}

internal fun keyboardTheme(context: Context) =
    KeyboardStarterTheme.find(Appearance.prefs(context).getString("color", "dynamic"))

internal fun keyboardThemeBackground(start: Int, end: Int?, radius: Float) =
    if (end == null) Appearance.background(start, radius)
    else GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(start, end)).apply { cornerRadius = radius }
