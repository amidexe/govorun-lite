// SPDX-License-Identifier: MIT
package ru.govorun.keyboard.editor

import kotlin.math.pow

/** Hold-only acceleration; pointer coordinates never affect destructive editing. */
internal object BackspaceCadence {
    const val START_DELAY = 400L

    fun interval(deletedWords: Int, byWord: Boolean): Long =
        if (byWord) (400 / ((deletedWords.coerceAtLeast(0) / 5.0).pow(1.5) + 1)).toLong() + 1
        else 50L
}
