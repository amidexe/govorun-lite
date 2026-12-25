package com.govorun.lite.ui.onboarding

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import com.adamglin.phosphoricons.regular.Sparkle
import com.product.ui.SettingsMessageCard
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import com.adamglin.PhosphorIcons
import com.adamglin.phosphoricons.Regular
import com.adamglin.phosphoricons.regular.Keyboard
import com.govorun.lite.R
import com.govorun.lite.util.DictationSurface
import com.product.ui.ProductTokens
import com.product.ui.SettingsRadioRow

@Composable
private fun DictationSurfaceChoices(
    state: OnboardingState,
    onSelect: (DictationSurface) -> Unit,
) {
    val showCurrentMethod = state.switchSurface && !state.keyboardInvitation
    val colors = MaterialTheme.colorScheme
    Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(ProductTokens.Settings.GroupGap)) {
        SettingsRadioRow(
            icon = PhosphorIcons.Regular.Keyboard,
            title = DictationSurface.KEYBOARD.title,
            summary = if (showCurrentMethod && state.activeSurface == DictationSurface.KEYBOARD && state.keyboardSelected)
                "Сейчас используется" else stringResource(R.string.onb_surface_keyboard_summary),
            supportingLabel = stringResource(R.string.onb_surface_keyboard_recommendation),
            supportingColor = colors.onSurface,
            selected = state.surface == DictationSurface.KEYBOARD,
            onClick = { onSelect(DictationSurface.KEYBOARD) },
        )
        SettingsRadioRow(
            icon = ImageVector.vectorResource(R.drawable.ic_bird_24),
            title = stringResource(R.string.onb_surface_keep_keyboard),
            summary = if (showCurrentMethod && state.activeSurface == DictationSurface.BIRD &&
                state.otherKeyboardSelected && state.accessibilityReady
            ) "Сейчас используется" else stringResource(R.string.onb_surface_bird_summary),
            supportingColor = colors.onSurface,
            selected = state.surface == DictationSurface.BIRD,
            onClick = { onSelect(DictationSurface.BIRD) },
        )
    }
}

internal enum class SurfacePage { CHOICE, SETUP, IMPROVEMENT }

@Composable
internal fun DictationSurfaceStep(
    page: SurfacePage,
    state: OnboardingState,
    onSurface: (DictationSurface) -> Unit,
    improvementAction: String,
    onTryImprovement: (() -> Unit)?,
) = OnboardingPage {
    val nextSetup = state.nextSurfaceSetup
    val needsBirdKeyboard = nextSetup == SurfaceSetup.ENABLE_OTHER || nextSetup == SurfaceSetup.PICK_OTHER
    val title = when (page) {
        SurfacePage.CHOICE -> stringResource(R.string.onb_surface_title)
        SurfacePage.SETUP -> if (state.surface == DictationSurface.BIRD) "Плавающая кнопка" else DictationSurface.KEYBOARD.title
        SurfacePage.IMPROVEMENT -> if (state.surface == DictationSurface.KEYBOARD) "Клавиатура готова" else "Птичка готова"
    }
    val keyboardReady = page == SurfacePage.SETUP && state.surface == DictationSurface.KEYBOARD && nextSetup == null
    OnboardingHero(title, when {
        page == SurfacePage.SETUP && state.deferredKeyboard ->
            "Печатать можно без микрофона. Для диктовки нажмите на птичку на клавиатуре."
        page == SurfacePage.SETUP && state.keyboardOnlySetup && !keyboardReady ->
            stringResource(R.string.onb_android12_keyboard_only)
        keyboardReady -> stringResource(R.string.onb_surface_keyboard_hold_hint)
        else -> null
    })
    when (page) {
        SurfacePage.CHOICE -> DictationSurfaceChoices(state, onSurface)
        SurfacePage.SETUP -> SettingsMessageCard(
            if (state.surface == DictationSurface.KEYBOARD) PhosphorIcons.Regular.Keyboard else ImageVector.vectorResource(R.drawable.ic_bird_24),
            when {
                needsBirdKeyboard && state.keyboardSelected && state.unfinishedSurfaceSetup ->
                    "По-прежнему выбрана клавиатура Говоруна"
                needsBirdKeyboard && state.keyboardSelected -> "Сейчас выбрана клавиатура Говоруна"
                needsBirdKeyboard -> "Выбор клавиатуры"
                else -> nextSetup?.title ?: "Способ ввода подключён"
            },
        ) {
            nextSetup?.detail?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            if (nextSetup == SurfaceSetup.ACCESSIBILITY && Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                Text(stringResource(R.string.onb_surface_bird_android12_note), style = MaterialTheme.typography.bodyMedium)
            }
            if (state.unfinishedSurfaceSetup && nextSetup != null && !needsBirdKeyboard)
                Text("Шаг пока не завершён. Можно повторить или вернуться к выбору.", style = MaterialTheme.typography.bodyMedium)
        }
        SurfacePage.IMPROVEMENT -> SettingsMessageCard(PhosphorIcons.Regular.Sparkle, "Попробуйте улучшение текста") {
            Text("Говорун уберёт повторы и оговорки и оформит диктовку как связный текст.",
                style = MaterialTheme.typography.bodyMedium)
            onTryImprovement?.let { action ->
                FilledTonalButton(onClick = action) { Text(improvementAction) }
            }
        }
    }
}
