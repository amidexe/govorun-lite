// SPDX-License-Identifier: MIT
package ru.govorun.swipecore

class SwipeCandidate @JvmOverloads internal constructor(
    @JvmField val id: Int,
    @JvmField val word: String,
    @JvmField val score: Double,
    // Preserve provenance through exact rescoring, including a saved spelling with a dictionary ID.
    internal val personal: Boolean = false,
)
