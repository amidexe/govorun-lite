// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.content.Context
import android.graphics.Canvas
import android.widget.Button

internal class CandidateButton(context: Context) : Button(context) {
    var replacement: String? = null
        set(value) {
            if (field == value) return
            field = value
            drawnReplacement = null
            invalidate()
        }
    var drawnReplacement: String? = null
        private set

    var drawnText: String? = null
        private set

    override fun onDraw(canvas: Canvas) {
        drawnText = text.toString()
        drawnReplacement = replacement
        super.onDraw(canvas)
    }
}
