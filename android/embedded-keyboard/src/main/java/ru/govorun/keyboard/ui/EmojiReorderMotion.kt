// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.animation.ValueAnimator
import android.graphics.PointF
import android.graphics.RectF
import android.view.animation.DecelerateInterpolator

internal class EmojiReorderMotion(invalidateFrame: () -> Unit) {
    private var section: String? = null
    private var remaining = 0f
    private var offsets = emptyMap<String, PointF>()
    private val translated = RectF()
    private val animation = ValueAnimator.ofFloat(1f, 0f).apply {
        duration = 120L
        interpolator = DecelerateInterpolator()
        addUpdateListener {
            remaining = it.animatedValue as Float
            invalidateFrame()
        }
    }

    fun move(cells: List<EmojiCell>, section: String, layout: () -> Unit) {
        if (!ValueAnimator.areAnimatorsEnabled()) {
            cancel()
            layout()
            return
        }
        // A new target can arrive while cells are still moving. Resume from what is on screen.
        val before = cells.asSequence().filter { it.section == section }.associate {
            val face = face(it)
            it.key.value to PointF(face.centerX(), face.centerY())
        }
        layout()
        animation.cancel()
        this.section = section
        offsets = buildMap {
            for (cell in cells) {
                if (cell.section != section) continue
                val old = before[cell.key.value] ?: continue
                val dx = old.x - cell.face.centerX()
                val dy = old.y - cell.face.centerY()
                if (dx != 0f || dy != 0f) put(cell.key.value, PointF(dx, dy))
            }
        }
        if (offsets.isNotEmpty()) animation.start()
    }

    fun face(cell: EmojiCell): RectF {
        if (remaining == 0f || cell.section != section) return cell.face
        val offset = offsets[cell.key.value] ?: return cell.face
        translated.set(cell.face)
        translated.offset(offset.x * remaining, offset.y * remaining)
        return translated
    }

    fun cancel() {
        animation.cancel()
        remaining = 0f
        offsets = emptyMap()
    }
}
