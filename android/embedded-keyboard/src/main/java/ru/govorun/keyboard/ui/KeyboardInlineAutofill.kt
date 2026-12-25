package ru.govorun.keyboard.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Rect
import android.graphics.drawable.Icon
import android.text.InputType
import android.util.Size
import android.view.Gravity
import android.view.inputmethod.InlineSuggestion
import android.view.inputmethod.InlineSuggestionsRequest
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.inline.InlinePresentationSpec
import androidx.autofill.inline.UiVersions
import androidx.autofill.inline.common.TextViewStyle
import androidx.autofill.inline.common.ViewStyle
import androidx.autofill.inline.v1.InlineSuggestionUi
import kotlin.math.roundToInt
import ru.govorun.keyboard.KeyboardTypography
import ru.govorun.keyboard.Palette

/** Hosts provider-rendered views. Android owns their content and handles the autofill action. */
internal class KeyboardInlineAutofill(context: Context, private val onChanged: () -> Unit) :
    HorizontalScrollView(context) {
    private val strip = LinearLayout(context).apply { gravity = Gravity.CENTER }
    private var suggestions = emptyList<InlineSuggestion>()
    private var generation = 0
    val populated: Boolean get() = strip.childCount > 0

    init {
        visibility = GONE
        isFillViewport = true
        isHorizontalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_NEVER
        addView(strip, FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        clipProviderViews()
    }

    override fun onScrollChanged(left: Int, top: Int, oldLeft: Int, oldTop: Int) {
        super.onScrollChanged(left, top, oldLeft, oldTop)
        clipProviderViews()
    }

    fun show(next: List<InlineSuggestion>) {
        if (suggestions === next) return
        suggestions = next
        val token = ++generation
        strip.removeAllViews()
        scrollTo(0, 0)
        onChanged()
        val rendered = sortedMapOf<Int, android.widget.inline.InlineContentView>()
        next.forEachIndexed { index, suggestion ->
            val wrap = LayoutParams.WRAP_CONTENT
            suggestion.inflate(context, Size(wrap, wrap), context.mainExecutor) { content ->
                if (content != null && token == generation) {
                    rendered[index] = content
                    strip.addView(content, rendered.headMap(index).size,
                        LinearLayout.LayoutParams(content.layoutParams).apply { if (index > 0) marginStart = context.dp(4) })
                    onChanged()
                }
            }
        }
    }

    private fun clipProviderViews() {
        for (index in 0 until strip.childCount) {
            val child = strip.getChildAt(index)
            // The embedded surface needs its own crop when it scrolls out of the row.
            val bounds = Rect()
            getDrawingRect(bounds)
            offsetRectIntoDescendantCoords(child, bounds)
            child.clipBounds = bounds
        }
    }

    companion object {
        @SuppressLint("RestrictedApi")
        fun request(context: Context, palette: Palette): InlineSuggestionsRequest {
            val background = Icon.createWithResource(context,
                androidx.autofill.R.drawable.autofill_inline_suggestion_chip_background).setTint(palette.special)
            val chip = ViewStyle.Builder().setBackground(background).build()
            val style = InlineSuggestionUi.newStyleBuilder()
                .setSingleIconChipStyle(chip)
                .setChipStyle(chip)
                .setTitleStyle(TextViewStyle.Builder().setTextColor(palette.text).setTextSize(KeyboardTypography.PANEL_LABEL_SP).build())
                .setSubtitleStyle(TextViewStyle.Builder().setTextColor(palette.text).setTextSize(12f).build())
                .build()
            val styles = UiVersions.newStylesBuilder().addStyle(style).build()
            val maxWidth = (context.resources.displayMetrics.widthPixels - context.dp(108))
                .coerceAtLeast(context.dp(48))
            val height = context.dp(48)
            val spec = InlinePresentationSpec.Builder(Size(context.dp(48), height),
                Size(maxWidth, height)).setStyle(styles).build()
            return InlineSuggestionsRequest.Builder(List(3) { spec }).setMaxSuggestionCount(3).build()
        }
    }
}

internal fun isKeyboardPasswordInput(inputType: Int): Boolean {
    val variation = inputType and InputType.TYPE_MASK_VARIATION
    return when (inputType and InputType.TYPE_MASK_CLASS) {
        // Some raw editors combine TYPE_NULL with password variation bits.
        InputType.TYPE_NULL, InputType.TYPE_CLASS_TEXT -> variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
            variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD || variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
        InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
        else -> false
    }
}

private fun Context.dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
