// SPDX-License-Identifier: MIT
package ru.govorun.swipecore

class SwipeCandidate internal constructor(
    @JvmField val id: Int,
    @JvmField val word: String,
    @JvmField val score: Double,
)
