// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.view.MotionEvent
import ru.govorun.keyboard.KeyboardSurface
import ru.govorun.keyboard.KeyArea
import ru.govorun.keyboard.KeyboardGeometry

internal fun KeyboardSurface.hitKey(x: Float, touchY: Float): KeyArea? =
    KeyboardTouchPolicy.hit(keys, x, touchY, height, touchSlop, emoji, wordSwipeLayout) { key, y ->
        if (!wordSwipeLayout || splitWing > 0f || key.bottom < letterBottom || KeyboardGeometry.landscape(resources)) key
        else KeyboardTouchPolicy.bottomRow(keys, key, x, y, letterBottom, russian, privateField,
            ::isLetter, ::keyFaceInset, englishSpaceBias, preferredBoundaryKey)
    }

internal fun KeyboardSurface.extendsIntoHeader(x: Float, distance: Float): Boolean {
    if (!wordSwipeLayout || x < 0f || x >= width) return false
    val first = keys.firstOrNull() ?: return false
    if (!KeyboardTouchPolicy.topExtension(distance, keyFaceInset(first), touchSlop)) return false
    return keys.any { it.rect.top == first.rect.top && x >= it.rect.left && x < it.rect.right &&
        (isLetter(it) || it.value.digitLabel() != null) }
}

/**
 * Let ViewGroup bind the new finger to the key surface, keeping Android's normal split
 * delivery for the rest of the gesture. Offsetting all pointers would move the other
 * thumb on its release (notably during a space or backspace gesture).
 */
internal fun MotionEvent.withNewFingerAt(yOnSurface: Float): MotionEvent {
    if (pointerCount == 1) return MotionEvent.obtain(this).also { it.setLocation(x, yOnSurface) }
    val properties = Array(pointerCount) { i -> MotionEvent.PointerProperties().also { getPointerProperties(i, it) } }
    val coordinates = Array(pointerCount) { i -> MotionEvent.PointerCoords().also { getPointerCoords(i, it) } }
    coordinates[actionIndex].y = yOnSurface
    return MotionEvent.obtain(downTime, eventTime, action, pointerCount, properties, coordinates,
        metaState, buttonState, xPrecision, yPrecision, deviceId, edgeFlags, source, flags)
}
