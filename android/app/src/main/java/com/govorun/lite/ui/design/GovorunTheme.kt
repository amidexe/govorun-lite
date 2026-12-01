package com.govorun.lite.ui.design

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import com.govorun.lite.util.UiAppearance
import com.govorun.lite.util.UiAppearancePrefs
import com.govorun.lite.model.settings.UiThemeMode
import com.product.ui.ProductTheme
import com.product.ui.ProductTokens

@Composable
fun GovorunTheme(
    content: @Composable () -> Unit,
) {
    val appearance by UiAppearancePrefs.appearance
    GovorunTheme(appearance, content)
}

@Composable
internal fun GovorunTheme(appearance: UiAppearance, content: @Composable () -> Unit) {
    val darkTheme = when (appearance.themeMode) {
        UiThemeMode.LIGHT -> false
        UiThemeMode.DARK -> true
        UiThemeMode.SYSTEM -> isSystemInDarkTheme()
    }
    GovorunTheme(darkTheme, appearance.dynamicColor, content)
}

/** Explicit appearance for isolated previews; the normal entry point uses saved preferences. */
@Composable
internal fun GovorunTheme(darkTheme: Boolean, dynamicColor: Boolean, content: @Composable () -> Unit) {
    ProductTheme(darkTheme = darkTheme, dynamicColor = dynamicColor, content = content)
}

object GovorunSpacing {
    val xSmall = ProductTokens.Spacing.Xxs
    val small = ProductTokens.Spacing.Sm
    val medium = ProductTokens.Spacing.Md
    val large = ProductTokens.Spacing.Lg
    val xLarge = ProductTokens.Spacing.Section
    val xxLarge = ProductTokens.Spacing.Screen
}
