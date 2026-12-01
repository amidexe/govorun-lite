// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard

import android.content.SharedPreferences
import androidx.compose.animation.core.Spring
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sign
import kotlin.math.sqrt
import ru.govorun.keyboard.ui.KeyboardPreferences

const val DELETE_DICTATION_GESTURE = "delete_dictation_gesture"
internal const val KEYBOARD_PANEL_SWIPE = "keyboard_panel_swipe"

internal fun SharedPreferences.spaceCursorEnabled() = getBoolean(KeyboardPreferences.CURSOR, true)
internal fun SharedPreferences.keyboardPanelGesturesEnabled() =
    getBoolean(KEYBOARD_PANEL_SWIPE, getBoolean(DELETE_DICTATION_GESTURE, true))


/** Gesture thresholds and motion for keyboard dictation. */
object RecordingMotion {
    const val CANCEL_ANIMATION_MS = 550L
    internal const val RETURN_STIFFNESS = Spring.StiffnessMedium

    fun isSwipeFromBird(dx: Float, dy: Float, distance: Float, birdOnLeft: Boolean): Boolean {
        val inward = towardCancel(dx, birdOnLeft)
        return inward > distance && inward > abs(dy) * 1.2f
    }

    fun cancelDistance(widthPx: Int, density: Float) = min(widthPx * 0.35f, 140f * density)

    internal fun birdOffset(
        deltaX: Float, start: Float, distance: Float, touchSlop: Float, birdOnLeft: Boolean,
        awayLimit: Float = 0f,
    ): Float {
        val inward = towardCancel(deltaX, birdOnLeft)
        val travel = when {
            start != 0f -> towardCancel(start, birdOnLeft) + inward
            inward < -touchSlop -> inward + touchSlop
            else -> (inward - touchSlop).coerceAtLeast(0f) * distance / (distance - touchSlop).coerceAtLeast(1f)
        }
        return towardCancel(travel.coerceIn(-awayLimit, distance), birdOnLeft)
    }

    internal fun returnVelocity(offset: Float, velocity: Float): Float {
        val side = sign(offset)
        // Limit the speed toward the edge so the critically damped spring never crosses it.
        return side * (velocity * side).coerceIn(-abs(offset) * sqrt(RETURN_STIFFNESS), 0f)
    }

    /** The visual warning starts after a deliberate slide, well before actual cancellation. */
    fun cancelCue(progress: Float): Float {
        val t = ((progress - .18f) / .82f).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    internal fun crossesCancelThreshold(
        previousX: Float, deltaX: Float, deltaY: Float, distance: Float, birdOnLeft: Boolean,
    ): Boolean =
        distance > 0f && towardCancel(previousX, birdOnLeft) < distance && towardCancel(deltaX, birdOnLeft) >= distance &&
            isSwipeFromBird(deltaX, deltaY, 0f, birdOnLeft)

    internal fun towardCancel(deltaX: Float, birdOnLeft: Boolean) = if (birdOnLeft) deltaX else -deltaX
}
