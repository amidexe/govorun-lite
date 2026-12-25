// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

/** Aggregate returned with the assignment or its receipt. No per-person ranking. */
data class SharedTower(
    val stage: Int,
    val goal: Int,
    val total: Int,
    val open: Boolean,
    val previous: String? = null,
) {
    init {
        require(stage in 1..32 && goal in 1..1_500_000 && total in 0..1_500_000)
        require(!open || total < goal)
        require(if (stage == 1) previous == null else previous != null && previous.length in 1..360 &&
            previous.none { it.isISOControl() } && previous.isNotBlank())
    }

    val fraction get() = if (open) total.toFloat() / goal else 1f
}
