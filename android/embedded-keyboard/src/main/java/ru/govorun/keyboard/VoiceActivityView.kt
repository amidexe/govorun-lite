// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.SystemClock
import android.view.View
import kotlin.math.sin

/** Three breathing status dots. This indicates a session state, never partial ASR text. */
class VoiceActivityView(context: Context) : View(context) {
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
    var color=0;set(value) { field=value;invalidate() }
    init { importantForAccessibility=IMPORTANT_FOR_ACCESSIBILITY_NO }
    override fun onDraw(canvas: Canvas) {
        val d=resources.displayMetrics.density;val t=SystemClock.uptimeMillis()/280.0
        for(n in 0..2) {
            paint.color=color;paint.alpha=(125+110*(sin(t-n*0.9)+1)/2).toInt()
            canvas.drawCircle(width/2f+(n-1)*6*d,height/2f,1.4f*d,paint)
        }
        if(isShown) postInvalidateOnAnimation()
    }
}
