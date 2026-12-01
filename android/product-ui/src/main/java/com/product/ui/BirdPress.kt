// SPDX-License-Identifier: MIT
package com.product.ui

import kotlin.math.abs

/** Touch classification shared by the floating Bird and the keyboard's Bird. */
class BirdPress(private val density: Float) {
    enum class Result { NONE, TAP, HOLD, DRAG }

    private var result = Result.NONE
    private var x = 0f
    private var y = 0f

    fun down(rawX: Float, rawY: Float) {
        x = rawX
        y = rawY
        result = Result.TAP
    }

    fun move(rawX: Float, rawY: Float): Boolean {
        if (result != Result.TAP) return false
        val threshold = DRAG_THRESHOLD_DP * density
        if (abs(rawX - x) <= threshold && abs(rawY - y) <= threshold) return false
        result = Result.DRAG
        return true
    }

    fun hold(): Boolean {
        if (result != Result.TAP) return false
        result = Result.HOLD
        return true
    }

    val holding: Boolean get() = result == Result.HOLD
    val dragging: Boolean get() = result == Result.DRAG

    fun finish(): Result = result.also { result = Result.NONE }

    companion object {
        const val DRAG_THRESHOLD_DP = 10f
        const val HOLD_DELAY_MS = 250L
    }
}
