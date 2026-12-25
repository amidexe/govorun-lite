// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

/** A ready row binds the word on DOWN. While an edit is pending only the row
 * drawn for that edit can supply a target, and only before the finger lifts. */
internal class CandidateTap {
    private var revision = 0L
    private var x = 0f
    private var y = 0f
    private var target: String? = null
    private var pending = false
    var active = false
        private set

    fun begin(edit: Long, x: Float, y: Float, drawn: String?, ready: Boolean = true, bound: String? = drawn) {
        revision = edit
        this.x = x
        this.y = y
        target = drawn
        // The model can publish between frames. Binding a new label does not mean
        // it was already on the screen when the finger went down.
        pending = !ready || drawn != bound
        active = true
    }

    fun move(x: Float, y: Float, slop: Float) {
        if (KeyboardTouchPolicy.leftTapArea((x - this.x).toDouble(), (y - this.y).toDouble(), slop)) cancel()
    }

    // A word that survived the edit may have moved to another slot before UP.
    // Resolve against the live offer, never against a saved click listener.
    fun resolve(hit: Int, find: (String) -> Int): Int {
        if (!active || hit < 0) return -1
        val label = target ?: return hit
        val index = find(label)
        if (index >= 0) return index
        if (!pending) return -1
        target = null
        return hit
    }

    fun release(edit: Long, label: String?, drawn: String?, ready: Boolean): Boolean {
        val pick = active && ready && revision == edit && !label.isNullOrEmpty() &&
            drawn == label && (target == null || target == label)
        cancel()
        return pick
    }

    fun cancel() {
        target = null
        pending = false
        active = false
    }
}

internal fun wordHit(localX: Float, width: Int, left: Int, right: Int): Boolean =
    localX >= 0f && localX < width && localX >= left && localX < right
