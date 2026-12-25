// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.ui

import java.security.MessageDigest

/** Only a bounded list of plain Russian exercises can extend the packaged
 * catalogue. The server cannot supply scoring rules, UI, links or code. */
class TowerCourse private constructor(
    val revision: String,
    val text: String,
    val order: List<Int>,
    val offset: Int,
    internal val additions: List<List<String>>,
    val page: Int? = null,
    val proof: String? = null,
    val labels: Map<Int, String> = emptyMap(),
) {
    // See cardSlot in the collector. Change the stride on each lap while
    // preserving all four words of a phrase and the complete 100-card deck.
    internal fun slot(step: Int): Int {
        require(step >= offset)
        val assigned = step - offset
        if (page != null) return assigned / 4 % CARDS
        val lap = assigned / TrainingCatalog.MAX_WORDS
        val stride = 1 + 10 * (lap % 10)
        return (assigned / 4 % CARDS * stride + 7 * (lap - 1).coerceAtLeast(0)) % CARDS
    }

    fun startingAt(localStep: Int, remoteStep: Int): TowerCourse {
        require(remoteStep in 0 until LIMIT && localStep in remoteStep..Int.MAX_VALUE - LIMIT)
        require(page == null || remoteStep in page until page + TrainingCatalog.MAX_WORDS)
        return restore(localStep - remoteStep, emptyMap())
    }

    /** At most the six labels already displayed on the player's tower.
     * Always derived from public exercises, never from their actual input. */
    fun restore(offset: Int, visible: Map<Int, String>): TowerCourse {
        require(offset in 0..Int.MAX_VALUE - LIMIT)
        require(visible.size <= TowerProgress.KEPT && visible.all { (i, label) ->
            i >= 0 && label.length >= 3 && token.matches(label)
        })
        return TowerCourse(revision, text, order, offset, additions, page, proof, visible.toMap())
    }

    fun carry(previous: TowerCourse?, packaged: List<List<String>>, step: Int, score: String?): TowerCourse {
        if (previous == null || packaged.isEmpty()) return this
        val earned = TowerProgress.restore(score, step).floors
        if (earned.isEmpty()) return this
        val deck = TowerDeck(packaged, previous.order, previous)
        return restore(offset, earned.associateWith(deck::target))
    }

    companion object {
        const val LIMIT = 30_000 // Entire closed pilot. The server can close admission earlier.
        private const val CARDS = TrainingCatalog.MAX_WORDS / 4
        private val token = TrainingCatalog.profile.token
        private val revisionFormat = Regex("[0-9a-f]{20}")

        fun parse(baseRevision: String, packaged: Int, revision: String, text: String, order: List<Int>,
                  page: Int? = null, proof: String? = null): TowerCourse {
            require(revisionFormat.matches(revision) && revisionFormat.matches(baseRevision))
            require(text.length in 1..24576 && text.endsWith('\n') && text.toByteArray().size <= 24576)
            val hash = MessageDigest.getInstance("SHA-256")
            require((page == null) == (proof == null))
            if (page != null) {
                require(page in 0 until LIMIT && page % TrainingCatalog.MAX_WORDS == 0)
                hash.update("tower/page/v1\n$baseRevision\n$revision\n$page\n".toByteArray())
            } else hash.update("tower/pack/v1\n$baseRevision\n".toByteArray())
            val digest = hash.digest(text.toByteArray()).take(10).joinToString("") { "%02x".format(it) }
            require((proof ?: revision) == digest)
            val additions = text.dropLast(1).split('\n', limit = CARDS + 1).map { it.split(' ', limit = 10) }
            require(additions.size in 1..CARDS && additions.all { row ->
                row.size in 4..9 && row.all(token::matches) && row.count { it.length >= 3 } == 4
            })
            require(additions.distinctBy { row -> row.filter { it.length >= 3 } }.size == additions.size)
            require(packaged in CARDS..100_000 && order.size == CARDS && order.distinct().size == CARDS)
            require(order.all { it in 0 until packaged + additions.size })
            require(additions.indices.all { order[it * CARDS / additions.size] == packaged + it })
            require(page == null || additions.size == CARDS)
            return TowerCourse(revision, text, order.toList(), 0, additions, page, proof)
        }
    }
}
