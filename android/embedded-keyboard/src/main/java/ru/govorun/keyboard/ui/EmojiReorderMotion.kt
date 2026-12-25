// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import android.animation.ValueAnimator
import android.graphics.PointF
import android.graphics.RectF
import android.view.animation.DecelerateInterpolator
import ru.govorun.keyboard.KeyboardSurface.EmojiDrag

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

    fun move(cells: List<EmojiCell>, section: String, release: EmojiDrag?, layout: () -> Unit) {
        if (!ValueAnimator.areAnimatorsEnabled()) {
            cancel()
            layout()
            return
        }
        // A new target can arrive while cells are still moving. Resume from what is on screen.
        val before = cells.asSequence().filter { it.section == section }.associate {
            // The lifted emoji is not at its hidden position in the moving grid.
            val start = if (release != null && release.key.value == it.key.value) {
                PointF(release.centerX, release.centerY)
            } else face(it).let { rect -> PointF(rect.centerX(), rect.centerY()) }
            it.key.value to start
        }
        layout()
        animation.cancel()
        remaining = 0f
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
