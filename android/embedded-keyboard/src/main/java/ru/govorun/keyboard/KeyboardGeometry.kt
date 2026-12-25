// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard

import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.RectF
import kotlin.math.roundToInt
import ru.govorun.keyboard.ui.TouchKey

data class KeyArea(
    override val value: String, val rect: RectF,
) : TouchKey {
    override val left get() = rect.left
    override val right get() = rect.right
    override val top get() = rect.top
    override val bottom get() = rect.bottom
}

/** Dimensions of the typing surface, independent of navigation and cutout insets. */
object KeyboardGeometry {
    fun landscape(resources: Resources) = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    internal fun compactRows(resources: Resources) = resources.configuration.screenHeightDp in 1 until 480

    internal fun tabletRows(resources: Resources) = with(resources.configuration) {
        screenWidthDp >= 600 && screenHeightDp >= 600
    }

    internal fun tabletLetterLayout(resources: Resources) = with(resources.configuration) {
        smallestScreenWidthDp >= 600 && screenWidthDp >= 600
    }

    /** A sixth of a ten-column key on the short side, shared by every ordinary key. */
    internal fun keyCornerRadius(resources: Resources): Float {
        val shortSideDp = resources.configuration.smallestScreenWidthDp
        return (shortSideDp / 60f).coerceIn(6f, 11f) * resources.displayMetrics.density
    }

    fun unit(width: Int, resources: Resources): Float {
        if (landscape(resources) || compactRows(resources) || tabletRows(resources)) return resources.displayMetrics.density
        return (width / 393f).coerceAtLeast(.5f)
    }

    internal data class Grid(
        val letterPitch: Float,
        val extraPitch: Float,
        val bottomPitch: Float,
        val gap: Float,
        val firstFace: Float,
        val belowFace: Float,
    ) {
        val faceInset get() = gap / 2f
        val exteriorHeight get() = firstFace + belowFace
        val resizableHeight get() = 3f * letterPitch + extraPitch + bottomPitch - gap
    }

    internal fun floatingGrid(density: Float, numbers: Boolean): Grid {
        val pitch = 46f * density
        val inset = 3f * density
        return Grid(pitch, if (numbers) pitch else 0f, pitch, inset * 2, inset, inset)
    }

    internal fun grid(
        resources: Resources, numbers: Boolean, widthPx: Int, windowHeightPx: Int,
    ): Grid {
        val density = resources.displayMetrics.density
        if (tabletRows(resources)) {
            val rows = if (numbers) 5 else 4
            val body = (if (numbers) 308f else 272f) * density
            val first = 8f * density
            val below = 12f * density
            val gap = (if (numbers) 10f else 12f) * density
            val pitch = (body - first - below + gap) / rows
            return Grid(pitch, if (numbers) pitch else 0f, pitch, gap, first, below)
        }

        val width = widthPx.takeIf { it > 0 }?.toFloat() ?: resources.configuration.screenWidthDp * density
        val windowHeight = windowHeightPx.takeIf { it > 0 }?.toFloat() ?: resources.configuration.screenHeightDp * density
        val portrait = !landscape(resources)
        val firstFace = density
        val pitch: Float
        val normalGap: Float
        val normalBottom: Float
        if (portrait) {
            // Use the available width in dp to choose the phone layout, and cap
            // the typing area on short displays so the editor still has room.
            val bodyDp = if (width <= 400f * density) 204f else 236f
            val body = minOf(bodyDp * density, windowHeight * .4f)
            normalGap = body / 28f
            pitch = (body - firstFace + normalGap) / 4f
            normalBottom = pitch - normalGap / 2f
        } else {
            val widthPitch = (width * .136f).coerceIn(44f * density, 60f * density)
            val comfortablePitch = (windowHeight / 10f).coerceAtLeast(43f * density)
            val shortWindowLimit = (windowHeight * .115f).coerceAtLeast(12f * density)
            pitch = minOf(widthPitch, comfortablePitch, shortWindowLimit)
            normalGap = minOf(8.75f * density, pitch * .25f)
            normalBottom = pitch + minOf(4.5f * density, pitch / 8f)
        }
        val below = normalGap / 2f
        // In phone portrait the faces in the bottom row are half a gap taller than
        // the letters. Share the cost between the other rows within the same height.
        val bottomIncrease = if (portrait) normalGap * 3f / 4f else 0f
        val bottom = normalBottom + bottomIncrease
        if (!numbers) return Grid(pitch - bottomIncrease / 3f, 0f, bottom, normalGap, firstFace, below)

        // The digit row adds part of a pitch. Share the remaining height between letters and digits
        // while keeping the painted space and Enter at their ordinary height.
        val gap = normalGap * .8f
        val letter = (pitch * (3f + .58f) - bottomIncrease) / (3f + .93f)
        return Grid(letter, .93f * letter, bottom - normalGap + gap, gap, firstFace, below)
    }

    // The cutout and the design gutter share space. Use the same safe bounds in the preview.
    internal fun centeredInset(width: Int, left: Int, right: Int, resources: Resources): Int? =
        if (landscape(resources)) maxOf(left, right, landscapeMargin(width, resources)).takeIf { it < width - it }
        else null

    internal fun landscapeMargin(windowWidth: Int, resources: Resources): Int {
        if (tabletLetterLayout(resources)) return 0
        val density = resources.displayMetrics.density
        // Widen the typing block gradually beyond a phone-width column. Its two gutters are
        // relative to the window; the edge key already supplies its own half-gap.
        val faceMargin = (windowWidth - 400f * density).coerceAtLeast(0f) / 7f
        val keyEdge = rowEdge(density, resources, false) + horizontalInset(density, resources, false)
        return (faceMargin - keyEdge).roundToInt().coerceAtLeast(0)
    }

    fun rowEdge(unit: Float, resources: Resources, number: Boolean) = unit * if (compactRows(resources)) { if (number) 2f / 1.4f else 0f } else 2f
    // The reference's number cells have a larger gap and rounded pixel widths than letter cells.
    fun numberWeights(resources: Resources) = if (compactRows(resources))
        listOf(114f, 114f, 115f, 115f, 114.5f, 116f, 114.5f, 115.5f, 115.5f, 114f) else List(10) { 1f }
    fun horizontalInset(unit: Float, resources: Resources, number: Boolean) =
        unit * if (number && compactRows(resources)) 4f / 1.4f else 2.5f

    /** Five phone keys. The outside gutter and all four gaps share one pixel width.
     * Reflect both dividers so the centre remains exact on odd widths too. */
    internal fun centeredBottomEdges(width: Int, gap: Int, faceHeight: Int, landscape: Boolean): FloatArray {
        val halfGap = gap * .5f
        val usable = width - gap
        val side = (usable * .25f).roundToInt()
        // On tall and short keyboards keep at least a letter's pitch for both controls.
        // In landscape keep the usual wide action keys.
        val minPitch = minOf(side / 2, (usable / 11f).roundToInt())
        val action = if (landscape) (usable * .15f).roundToInt()
            else (faceHeight + gap).coerceIn(minPitch, side - minPitch)
        val inner = halfGap + side
        val outer = halfGap + action
        return floatArrayOf(halfGap, outer, inner, width - inner, width - outer, width - halfGap)
    }
}
