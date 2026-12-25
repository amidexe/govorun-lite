// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import ru.govorun.keyboard.suggestions.WordBoundaryLexicon
import kotlin.math.*
import ru.govorun.keyboard.KeyboardPage
import ru.govorun.keyboard.editor.SpaceCursorGesture

/** Live layout bounds. The view and the hit test share the same rectangles, even after a resize. */
internal interface TouchKey {
    val value: String
    val left: Float
    val right: Float
    val top: Float
    val bottom: Float
}

private fun TouchKey.covers(x: Float, y: Float) = x >= left && x < right && y >= top && y < bottom

/**
 * One arbitration point for the keyboard and its two seams. No Android events, clocks or timers.
 * The view owns the active pointer and performs the selected action. Ranking is consulted lazily
 * only where a landing can actually mean either a letter or a neighbouring key.
 */
internal object KeyboardTouchPolicy {
    enum class Owner { TAP, SWIPE, DELETE, TRACKPAD, HOLD }
    enum class Handoff { KEEP, SELECT_RANGE, TAKE, FINISH_AND_TAKE }

    fun owner(swiping: Boolean, deleting: Boolean, cursor: Boolean, held: Boolean) = when {
        swiping -> Owner.SWIPE
        deleting -> Owner.DELETE
        cursor -> Owner.TRACKPAD
        held -> Owner.HOLD
        else -> Owner.TAP
    }

    /** A second thumb must not turn a gesture into a tap or commit a cancelled space. */
    fun handoff(
        owner: Owner, hasPointer: Boolean, hasTarget: Boolean,
        settled: Boolean, rejectedSpace: Boolean, nextIsLetter: Boolean,
    ): Handoff = when {
        hasPointer && owner == Owner.TRACKPAD -> Handoff.SELECT_RANGE
        !hasTarget -> Handoff.KEEP
        !hasPointer -> Handoff.TAKE
        owner != Owner.TAP -> Handoff.KEEP
        rejectedSpace -> if (nextIsLetter) Handoff.TAKE else Handoff.KEEP
        settled -> Handoff.FINISH_AND_TAKE
        else -> Handoff.KEEP
    }

    fun topExtension(distance: Float, inset: Float, slop: Float) =
        distance > 0f && distance <= minOf(inset, slop)

    fun leftTapArea(dx: Double, dy: Double, slop: Float) = maxOf(abs(dx), abs(dy)) > slop

    /** Hysteresis for control keys. Distance is measured from the initially pressed key. */
    fun stillOnKey(key: TouchKey, x: Float, y: Float, slop: Float): Boolean {
        val dx = maxOf(key.left - x, 0f, x - key.right)
        val dy = maxOf(key.top - y, 0f, y - key.bottom)
        return dx * dx + dy * dy < slop * slop || key.covers(x, y)
    }

    /** A recent letter suppresses grazing the language key, not a direct
     * tap in its centre. Both contacts must stay inside the central half. */
    fun directLanguageTap(
        key: TouchKey, downX: Float, downY: Float, x: Float, y: Float, slop: Float,
    ): Boolean {
        if (hypot(x - downX, y - downY) > slop) return false
        val insetX = (key.right - key.left) * .25f
        val insetY = (key.bottom - key.top) * .25f
        return min(downX, x) >= key.left + insetX && max(downX, x) < key.right - insetX &&
            min(downY, y) >= key.top + insetY && max(downY, y) < key.bottom - insetY
    }

    fun canEnterSpace(isSpace: Boolean, letter: Boolean, y: Float, bottom: Float, inset: Float) =
        isSpace || letter && y >= bottom - inset

    /** Resolve movement only within the original target. The two thumbs use the same rule. */
    fun settlesBottomTap(
        onSpace: Boolean, hasLetter: Boolean, recentLetter: Boolean, dx: Float, dy: Float,
        slop: Float, nearSpace: Boolean,
    ): Boolean = if (onSpace) {
        recentLetter && SpaceCursorGesture.isHorizontal(dx, dy) && nearSpace
    } else {
        hasLetter && (dy < -slop || !recentLetter && abs(dx) >= 2 * abs(dy))
    }

    /** MOVE and the second thumb must agree about the first finger.
     * During a burst of taps, a short drift into a neighbour must not start
     * another word. Keep the original trace so a continuing swipe loses no points. */
    fun crossedLetter(
        dx: Float, dy: Float, width: Float, height: Float, slop: Float,
        previousGap: Long? = null, elapsed: Long = 0, tapTimeout: Int = 0,
    ): Boolean {
        if (hypot(dx, dy) < slop) return false
        val typing = previousGap != null && previousGap >= 0 && previousGap < tapTimeout &&
            elapsed >= 0 && elapsed < tapTimeout
        return hypot(dx / width, dy / height) >= if (typing) 1f else .72f
    }

    fun isSpaceTap(near: Boolean, dx: Float, dy: Float, density: Float, slop: Float) =
        near && hypot(dx, dy) < max(19 * density, 2 * slop)

    fun spaceSwipeAction(
        page: KeyboardPage, emoji: Boolean, emojiSearching: Boolean, languageSwipe: Boolean,
    ): String? = when {
        emoji && !emojiSearching -> null
        page != KeyboardPage.LETTERS -> if (emoji) null else "АБВ"
        languageSwipe -> "Язык"
        else -> null
    }

    /** Only letters whose live bounds touch the narrow band around the tap
     * compete. At a corner the winner must also beat every other neighbour. */
    inline fun <K : TouchKey> adjacentLetter(
        keys: List<K>, key: K, x: Float, y: Float, isLetter: (K) -> Boolean,
        prefer: (Char, Char, Float) -> Boolean,
    ): K? {
        val width = key.right - key.left
        val height = key.bottom - key.top
        if (width <= 0f || height <= 0f || x < key.left || x >= key.right ||
            y < key.top || y >= key.bottom || !isLetter(key)) return null
        val left = x - key.left
        val right = key.right - x
        val top = y - key.top
        val bottom = key.bottom - y
        val insetX = minOf(left, right) / width
        val insetY = minOf(top, bottom) / height
        val side = insetX <= WordBoundaryLexicon.MAX_INSET
        val row = insetY <= WordBoundaryLexicon.MAX_INSET
        if (!side && !row) return null
        // One key beside us and at most two on a staggered row. Avoid creating a list per tap.
        var across: K? = null
        var nextRow: K? = null
        var staggered: K? = null
        var inset = minOf(insetX, insetY)
        for (other in keys) {
            if (side && other.top == key.top && other.bottom == key.bottom &&
                (if (left < right) other.right == key.left else other.left == key.right)) {
                if (!isLetter(other)) return null
                across = other
                inset = maxOf(inset, insetX)
            } else if (row && (if (top < bottom) other.bottom == key.top else other.top == key.bottom)) {
                val distance = maxOf(other.left - x, x - other.right) / width
                if (distance > WordBoundaryLexicon.MAX_INSET) continue
                if (!isLetter(other) || staggered != null) return null
                if (nextRow == null) nextRow = other else staggered = other
                inset = maxOf(inset, insetY, distance)
            }
        }
        if ((side && across == null) || (row && nextRow == null)) return null
        val hit = key.value.single()
        for (index in 0..2) {
            val other = when (index) {
                0 -> across
                1 -> nextRow
                else -> staggered
            } ?: continue
            val alt = other.value.single()
            if (!prefer(hit, alt, inset)) continue
            if (across != null && across !== other && !prefer(across.value.single(), alt, inset)) continue
            if (nextRow != null && nextRow !== other && !prefer(nextRow.value.single(), alt, inset)) continue
            if (staggered != null && staggered !== other && !prefer(staggered.value.single(), alt, inset)) continue
            return other
        }
        return null
    }

    /** Exact hit first. Only a touch with no key under it may use the outer margins. */
    inline fun <K : TouchKey> hit(
        keys: List<K>, x: Float, touchY: Float, height: Int, slop: Float,
        emoji: Boolean, letters: Boolean, refine: (K, Float) -> K,
    ): K? {
        if (keys.isEmpty()) return null
        val y = when {
            !emoji && touchY >= 0f && touchY < height -> {
                val y = touchY.coerceAtLeast(keys.first().top)
                // A clipped key appended to the list must not move bottom-row taps up to 7.
                if (y < keys.last().bottom) y else y.coerceAtMost(Math.nextDown(keys.maxOf { it.bottom }))
            }
            touchY >= 0f && letters -> maxOf(touchY, keys.first().top)
            else -> touchY
        }
        keys.firstOrNull { it.covers(x, y) }?.let { return refine(it, y) }
        if (emoji) return null
        if (letters) keys.firstOrNull {
            it.value == "Пробел" && x >= it.left && x < it.right && y >= it.bottom && y < it.bottom + slop
        }?.let { return it }
        return keys.firstOrNull {
            y >= it.top && y < it.bottom && x >= it.left - slop && x < it.right + slop
        }
    }

    inline fun <K : TouchKey> bottomRow(
        keys: List<K>, nominal: K, x: Float, y: Float, letterBottom: Float,
        russian: Boolean, privateField: Boolean, isLetter: (K) -> Boolean, inset: (K) -> Float,
        englishSpaceBias: (Char) -> Float, preferredBoundaryKey: (Char) -> Char?,
    ): K {
        if (nominal.bottom < letterBottom) return nominal
        if (russian) {
            // The first pixel of the bottom row belongs to its own key. Match
            // the integer top exposed by accessibility for fractional layouts.
            if (nominal.top >= letterBottom) return nominal
            val seam = floor(letterBottom)
            if (y < seam && (y < seam - inset(nominal) / 2f || !isLetter(nominal))) return nominal
            val below = keys.lastOrNull { it.top == letterBottom && x >= it.left && x < it.right }
                ?: return nominal
            if (y >= seam) return below
            // Only the empty gap directly above Space may confirm a word end.
            // A continuation can never reach into Space or a neighbouring key.
            if (privateField || below.value != "Пробел") return nominal
            return if (preferredBoundaryKey(nominal.value.single()) == ' ') below else nominal
        }
        // Drifting on a drawn letter must never manufacture a separator, including on tall rows.
        if (nominal.top < letterBottom && y < nominal.bottom - inset(nominal)) return nominal
        if (nominal.top >= letterBottom && y > nominal.top + (nominal.bottom - nominal.top) * .35f) return nominal
        val space = keys.lastOrNull { it.value == "Пробел" } ?: return nominal
        if (y >= space.bottom) return nominal
        val below = if (nominal.top == space.top) nominal else
            keys.lastOrNull { it.covers(x, (space.top + space.bottom) / 2f) } ?: return nominal
        val letter = keys.firstOrNull { it.covers(x, space.top - 1f) && isLetter(it) } ?: return nominal
        return englishBottomTarget(nominal, letter, below, space, x, y, inset(space),
            privateField, englishSpaceBias, preferredBoundaryKey)
    }

    /** The language model can refine the target only in the narrow band between rows. */
    private inline fun <K : TouchKey> englishBottomTarget(
        nominal: K, letter: K, below: K, space: K, x: Float, y: Float, inset: Float,
        privateField: Boolean, englishSpaceBias: (Char) -> Float,
        preferredBoundaryKey: (Char) -> Char?,
    ): K {
        val letterWidth = letter.right - letter.left
        val row = letter.bottom - letter.top
        val top = ceil(space.top + inset)
        val globe = below.value == "Язык"
        val lowerTop = if (globe) ceil(space.top + 1.1f * inset) else top
        val left = space.left
        val right = ceil(space.right)
        val side = (letterWidth * .12f).roundToInt()
        val inSpace = x >= left && x <= right
        // In the English letter/Space overlap, use the row seam as the neutral hit target.
        if (inSpace) {
            val seam = floor(space.top)
            val band = row * .08f
            if (y < seam - band) return letter
            if (y >= seam + band) return space
            val character = letter.value.single()
            val bias = if (privateField) 0f else englishSpaceBias(character)
            val edge = seam + band * bias
            return if (y < edge) letter else space
        }
        if (x < left - side && !globe || x > right + letterWidth * .42f) {
            // The bottom-row rectangles extend into the gap above their drawn caps.
            // Keep that strip with its letter all the way across the neighbouring key.
            return if (y < top) letter else nominal
        }
        val raised = (space.top + inset).roundToInt() - row * .10f
        // Subpixel location of the drawn row is retained when its active edge is rasterized.
        val descent = (space.top + 1.1f * inset + row * .10f).roundToInt() -
            (space.top + 1.1f * inset).roundToInt()
        val lowerLimit = lowerTop + descent
        if (y < raised) return letter
        if (x < left - side && y >= lowerLimit) return below
        val character = letter.value.single()
        val choice = if (privateField) null else preferredBoundaryKey(character)
        if (choice != ' ') return if (y < lowerTop) letter else below
        // In the space/globe corner the letter-to-space boundary slopes down to the globe.
        // Opposite it, Space can win above the punctuation key without stealing its center.
        val inBed = x >= left - side && x <= right + side
        if (y >= lowerLimit) return if (inBed) space else below
        if (x < left - side) return letter
        val slope = row / letterWidth
        val leftFraction = ((x - (left - side)) / (1.5f * side.coerceAtLeast(1))).coerceIn(0f, 1f)
        val fromGlobe = lowerLimit - (lowerLimit - raised) * leftFraction
        val fromPeriod = raised + maxOf(0f, x - right - letterWidth * .28f) * slope
        if (x > right + letterWidth * .40f) return if (y < top) letter else below
        return if (y >= maxOf(raised, fromGlobe, fromPeriod)) space else letter
    }
}
