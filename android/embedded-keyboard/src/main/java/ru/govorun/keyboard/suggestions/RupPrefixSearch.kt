package ru.govorun.keyboard.suggestions

import java.util.PriorityQueue

/** Matches words in the packed vocabulary with a bit for each reachable column in the edit band. */
internal class RupPrefixSearch(private val table: RupTable) {
    constructor(bytes: ByteArray) : this(RupTable(bytes))

    val size = table.size
    private val maxLength: Int

    data class Hit(val id: Int, val distance: Int, val count: Int)
    data class Result(val hits: List<Hit>, val visited: Int, val complete: Boolean)

    private data class LengthOrder(val ids: IntArray, val starts: IntArray)

    init {
        require(size > 0)
        table.validateRussianWords()
        var longest = 0
        for (id in 0 until size) {
            longest = maxOf(longest, length(id))
        }
        maxLength = longest
    }

    private val lengths by lazy {
        val starts = IntArray(maxLength + 2)
        for (id in 0 until size) starts[length(id) + 1]++
        for (n in 1 until starts.size) starts[n] += starts[n - 1]
        val cursor = starts.copyOf()
        val ids = IntArray(size)
        for (id in 0 until size) ids[cursor[length(id)]++] = id
        LengthOrder(ids, starts)
    }

    // Coarse maximums only overestimate a prefix's frequency at partial blocks.
    private val frequencyBlocks by lazy {
        val blocks = (size + 31) / 32
        val base = maxOf(1, Integer.highestOneBit(blocks - 1) shl 1)
        IntArray(base * 2).also { tree ->
            for (id in 0 until size) {
                val block = base + (id ushr 5)
                tree[block] = maxOf(tree[block], frequency(id))
            }
            for (node in base - 1 downTo 1) tree[node] = maxOf(tree[node * 2], tree[node * 2 + 1])
        }
    }

    private fun canOutrank(first: Int, end: Int, minimum: Int): Boolean {
        val tree = frequencyBlocks
        val base = tree.size / 2
        var left = base + (first ushr 5)
        var right = base + ((end - 1) ushr 5) + 1
        while (left < right) {
            if (left and 1 != 0 && tree[left++] >= minimum) return true
            if (right and 1 != 0 && tree[--right] >= minimum) return true
            left = left ushr 1
            right = right ushr 1
        }
        return false
    }

    private fun length(id: Int) = table.russianLength(id)
    fun frequency(id: Int) = table.frequency(id)
    fun word(id: Int) = table.word(id)
    private fun letter(id: Int, depth: Int) = table.russianLetter(id, depth)

    /** All rows in this interval have the same preceding prefix and a character at depth. */
    private fun childEnd(first: Int, end: Int, depth: Int, ch: Char, ids: IntArray?): Int {
        var low = first + 1
        var high = end
        while (low < high) {
            val middle = (low + high) ushr 1
            if (letter(ids?.get(middle) ?: middle, depth) <= ch) low = middle + 1 else high = middle
        }
        return low
    }

    fun find(surface: String, maxEdits: Int, limit: Int, visitLimit: Int,
        cancelled: () -> Boolean = { false }): Result {
        require(maxEdits in 1..6 && limit > 0 && visitLimit > 0)
        val query = TypedLexicon.key(surface)
        if (query.isEmpty() || query.length > maxLength + maxEdits || query.any { it !in 'а'..'я' }) {
            return Result(emptyList(), 0, true)
        }
        var visited = 0
        var lastComplete: List<Hit>? = null
        val firstRadius = if (query.length < 18) minOf(2, maxEdits) else maxEdits
        for (radius in firstRadius..maxEdits) {
            if (visited == visitLimit || cancelled()) return Result(lastComplete.orEmpty(), visited, false)
            val result = banded(query, radius, limit, visitLimit - visited, lastComplete, cancelled)
            visited += result.visited
            if (!result.complete) return Result(lastComplete ?: result.hits, visited, false)
            if (result.hits.size == limit || radius == maxEdits) return Result(result.hits, visited, true)
            lastComplete = result.hits
        }
        error("Missing search result")
    }

    private fun banded(query: String, radius: Int, limit: Int, visitLimit: Int, priorHits: List<Hit>?,
        cancelled: () -> Boolean): Result {
        val order = compareBy<Hit> { it.distance }.thenByDescending { it.count }.thenBy { it.id }
        val best = PriorityQueue(limit, order.reversed())
        if (priorHits != null) best.addAll(priorHits)
        val firstUnseenDistance = if (priorHits == null) 1 else radius
        val maxDepth = minOf(maxLength, query.length + radius)
        val stride = radius + 1
        val width = 2 * radius
        val rows = IntArray((maxDepth + 1) * stride)
        val matches = IntArray((maxDepth + 1) * 32)
        val valid = IntArray(maxDepth + 1)
        val prefix = CharArray(maxDepth)
        for (edits in 0..radius) rows[edits] = mask(radius, radius + minOf(edits, query.length))
        for (depth in 1..maxDepth) {
            val first = maxOf(0, depth - radius)
            val last = minOf(query.length, depth + radius)
            valid[depth] = mask(first - depth + radius, last - depth + radius)
            for (j in maxOf(1, first)..last) {
                val at = depth * 32 + (query[j - 1] - 'а')
                matches[at] = matches[at] or (1 shl (j - depth + radius))
            }
        }

        // Sparse long lengths can be searched independently while keeping a single shared RUP.
        val lengthOrder = if (radius > 2 && query.length >= 18) lengths else null
        val ids = lengthOrder?.ids
        var visited = 0
        var complete = true
        fun idAt(position: Int) = ids?.get(position) ?: position
        fun threshold() = if (best.size < limit) radius else checkNotNull(best.peek()).distance

        fun walk(start: Int, end: Int, depth: Int, exactLength: Int) {
            var pos = start
            if (depth > 0 && length(idAt(pos)) == depth) {
                val column = query.length - depth + radius
                val bit = if (column in 0..width) 1 shl column else 0
                var distance = 0
                while (distance <= threshold() && rows[depth * stride + distance] and bit == 0) distance++
                var id = idAt(pos++)
                while (pos < end && length(idAt(pos)) == depth) {
                    val other = idAt(pos++)
                    if (frequency(other) > frequency(id)) id = other
                }
                if (distance in firstUnseenDistance..threshold()) {
                    val hit = Hit(id, distance, frequency(id))
                    if (best.size < limit) best.add(hit)
                    else if (order.compare(hit, best.peek()) < 0) { best.poll(); best.add(hit) }
                }
            }
            if (depth == maxDepth || (exactLength > 0 && depth == exactLength) || depth >= query.length + threshold()) return
            val nextDepth = depth + 1
            val prior = depth * stride
            val row = nextDepth * stride
            while (pos < end && complete) {
                if (visited == visitLimit || (visited and 63 == 0 && cancelled())) {
                    complete = false
                    return
                }
                visited++
                val ch = letter(idAt(pos), depth)
                val next = childEnd(pos, end, depth, ch, ids)
                // Word correction ranks letters. Compounds are retained for dictionary lookup.
                if (ch == '-') {
                    pos = next
                    continue
                }
                val equal = matches[nextDepth * 32 + (ch - 'а')]
                val swapped = if (depth == 0) 0 else (equal shl 1) and matches[nextDepth * 32 + (prefix[depth - 1] - 'а')]
                val cap = threshold()
                rows[row] = rows[prior] and equal
                for (edits in 1..cap) {
                    // Bit j in this row represents query position depth - radius + j.
                    // A match, substitution or swap stays in the same column of the moving band.
                    val cheaper = rows[prior + edits - 1]
                    val transpose = if (swapped == 0) 0 else rows[prior - stride + edits - 1] and swapped
                    rows[row + edits] = ((rows[prior + edits] and equal) or cheaper or
                        (cheaper ushr 1) or (rows[row + edits - 1] shl 1) or transpose) and valid[nextDepth]
                }
                val reachable = if (exactLength == 0) rows[row + cap] != 0 else {
                    val center = radius + query.length - exactLength
                    (0..cap).any { edits ->
                        val remaining = cap - edits
                        rows[row + edits] and mask(maxOf(0, center - remaining), minOf(width, center + remaining)) != 0
                    }
                }
                // All closer hits are already known in a widened pass. Only frequency can
                // reorder new hits at the current radius.
                if (reachable && (priorHits == null || best.size < limit ||
                        canOutrank(pos, next, checkNotNull(best.peek()).count))) {
                    prefix[depth] = ch
                    walk(pos, next, nextDepth, exactLength)
                }
                pos = next
            }
        }

        if (lengthOrder == null) walk(0, size, 0, 0) else {
            val starts = lengthOrder.starts
            for (difference in 0..radius) {
                if (!complete || difference > threshold()) break
                val shorter = query.length - difference
                val longer = query.length + difference
                for (n in intArrayOf(shorter, if (difference == 0) 0 else longer)) {
                    if (n in 1..maxLength && starts[n] < starts[n + 1]) walk(starts[n], starts[n + 1], 0, n)
                }
            }
        }
        return Result(best.sortedWith(order), visited, complete && !cancelled())
    }

    private fun mask(first: Int, last: Int): Int =
        if (first > last) 0 else ((1 shl (last + 1)) - 1) xor ((1 shl first) - 1)
}
