// SPDX-License-Identifier: MIT
package ru.govorun.swipecore

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Collections
import java.util.Locale
import java.util.function.LongSupplier
import java.util.function.Predicate

/** Bounded correction memory. Publish a new snapshot only after it is persisted. */
class PersonalWords private constructor(
    private val storage: PersonalStorage,
    private val alphabet: String,
    private val clock: LongSupplier,
    private val spellings: Predicate<String>?,
) {
    class Entry internal constructor(
        @JvmField val word: String,
        @JvmField val previousKey: String,
        @JvmField val corrections: Int,
        @JvmField val sequence: Long,
        @JvmField val lastSeen: Long,
        internal val strength: Double,
    ) {
        @JvmField val key = WordIndex.fold(word)
        internal val expiresAt = lastSeen + HALF_LIFE_MILLIS * Math.log(strength / MIN_WEIGHT) / Math.log(2.0)
        fun weightAt(time: Long) = strength * Math.pow(0.5, maxOf(0L, time - lastSeen) / HALF_LIFE_MILLIS)
    }

    // Spelling checks can read the published snapshot during an encrypted write.
    @Volatile private var snapshot: Map<String, Entry> = emptyMap()
    private var ranked: List<Entry> = emptyList()
    private var rankedRevision = -1L
    private var rankedAt = 0L
    private var nextExpiry = 0.0
    private var loadError: IOException? = null
    private var sequence = 0L
    private var revision = 0L
    private var resetGeneration = 0L

    @JvmOverloads constructor(path: File, alphabet: String = GestureInput.ALPHABET) :
        this(PersonalStorage.file(path), alphabet)
    @JvmOverloads constructor(storage: PersonalStorage, alphabet: String, clock: LongSupplier = LongSupplier(System::currentTimeMillis)) :
        this(storage, alphabet, clock, null)

    init {
        require(alphabet == GestureInput.ALPHABET || alphabet == GestureInput.ENGLISH_ALPHABET) { "Unsupported personal word alphabet" }
        try {
            read()
        } catch (e: Exception) {
            if (e !is IOException && e !is RuntimeException) throw e
            loadError = IOException("Personal word memory is unreadable; original file preserved", e)
        }
    }

    @Synchronized @Throws(IOException::class)
    fun reload() {
        resetGeneration++
        revision++
        snapshot = emptyMap()
        ranked = emptyList()
        sequence = 0
        try {
            read()
            loadError = null
        } catch (e: IOException) {
            loadError = e
            throw e
        }
    }

    @Synchronized fun available() = loadError == null
    fun now() = clock.asLong
    @Synchronized fun hasEntries() = entries().isNotEmpty()
    @Synchronized fun revision() = revision
    @Synchronized fun resetGeneration() = resetGeneration
    @Synchronized fun invalidatePendingLearning() { resetGeneration++ }

    @Synchronized
    fun entries(): List<Entry> {
        val time = now()
        if (rankedRevision == revision && time >= rankedAt && time <= nextExpiry) return ranked
        val active = ArrayList<Entry>()
        nextExpiry = Double.POSITIVE_INFINITY
        for (entry in snapshot.values) {
            if (spellings == null && time > entry.expiresAt) continue
            active.add(entry)
            // The clock may move backwards and put past observations in the future.
            if (spellings == null) nextExpiry = if (entry.lastSeen > time) Double.NEGATIVE_INFINITY else minOf(nextExpiry, entry.expiresAt)
        }
        active.sortWith(compareByDescending<Entry> { it.expiresAt - maxOf(0L, it.lastSeen - time) }.thenByDescending { it.sequence })
        ranked = Collections.unmodifiableList(active)
        rankedRevision = revision
        rankedAt = time
        return ranked
    }

    fun contains(word: String): Boolean {
        val entry = snapshot[WordIndex.fold(word)] ?: return false
        return (spellings != null || now() <= entry.expiresAt) && typedKey(entry.word) == typedKey(word)
    }

    fun accepts(word: String?) = if (spellings == null) validWord(word, alphabet) else word != null && spellings.test(word)

    @JvmOverloads @Synchronized @Throws(IOException::class)
    fun learn(word: String, previous: String? = null) {
        loadError?.let { throw IOException("Personal learning is disabled until explicit reset", it) }
        require(accepts(word)) { "Unsupported personal word" }
        val now = now()
        val next = LinkedHashMap(snapshot)
        if (spellings == null) next.values.removeIf { now > it.expiresAt }
        val key = WordIndex.fold(word)
        val old = next.remove(key)
        val source = if (previous != null && accepts(previous)) WordIndex.fold(previous) else old?.previousKey.orEmpty()
        val time = maxOf(now, old?.lastSeen ?: 0L)
        val strength = if (old == null) 1.0 else minOf(old.weightAt(time) + 1, 64.0)
        val spelling = if (spellings == null && old != null && hasInnerUppercase(old.word) && !hasInnerUppercase(word)) old.word else word
        next[key] = Entry(spelling, source, minOf((old?.corrections ?: 0) + 1, 64), sequence + 1, time, strength)
        if (next.size > MAX_WORDS) next.remove(next.values.minBy { it.weightAt(time) }.key)
        persist(next)
        snapshot = next
        sequence++
        revision++
    }

    @Synchronized @Throws(IOException::class)
    fun learnIfUnchanged(word: String, generation: Long) = learnIfUnchanged(word, null, generation)

    @Synchronized @Throws(IOException::class)
    fun learnIfUnchanged(word: String, previous: String?, generation: Long): Boolean {
        if (generation != resetGeneration) return false
        learn(word, previous)
        return true
    }

    /** Caller holds this monitor through the transaction and runs the returned change after commit. */
    @Synchronized @Throws(IOException::class)
    fun stageForget(word: String): Runnable {
        loadError?.let { throw it }
        val key = WordIndex.fold(word)
        val next = LinkedHashMap(snapshot)
        var changed = next.remove(key) != null
        for (row in next.entries) {
            val entry = row.value
            if (entry.previousKey == key) {
                row.setValue(Entry(entry.word, "", entry.corrections, entry.sequence, entry.lastSeen, entry.strength))
                changed = true
            }
        }
        if (!changed) return Runnable {}
        persist(next)
        return Runnable {
            snapshot = next
            revision++
        }
    }

    @Synchronized @Throws(IOException::class)
    fun clear() {
        persist(emptyMap())
        snapshot = emptyMap()
        ranked = emptyList()
        sequence = 0
        loadError = null
        revision++
        resetGeneration++
    }

    private fun persist(next: Map<String, Entry>) {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeInt(MAGIC)
            out.writeInt(VERSION)
            out.writeInt(next.size)
            for (entry in next.values) {
                out.writeUTF(entry.word)
                out.writeUTF(entry.previousKey)
                out.writeInt(entry.corrections)
                out.writeLong(entry.sequence)
                out.writeLong(entry.lastSeen)
                out.writeDouble(entry.strength)
            }
        }
        val payload = bytes.toByteArray()
        if (payload.size + 32 > MAX_BYTES) throw IOException("Personal memory size bound")
        bytes.write(digest(payload))
        storage.write(bytes.toByteArray())
    }

    private fun read() {
        val bytes = storage.read(MAX_BYTES) ?: return
        if (bytes.size !in 44..MAX_BYTES) throw IOException("Personal memory size")
        val payload = bytes.copyOf(bytes.size - 32)
        if (!MessageDigest.isEqual(digest(payload), bytes.copyOfRange(payload.size, bytes.size))) throw IOException("Personal memory checksum")
        val loaded = LinkedHashMap<String, Entry>()
        var previous = 0L
        DataInputStream(ByteArrayInputStream(payload)).use { input ->
            if (input.readInt() != MAGIC) throw IOException("Personal memory header")
            val version = input.readInt()
            if (version !in 1..VERSION) throw IOException("Personal memory version")
            val count = input.readInt()
            if (count !in 0..MAX_WORDS) throw IOException("Personal memory count")
            val migratedAt = now()
            repeat(count) {
                val word = input.readUTF()
                val source = if (version == 1) "" else input.readUTF()
                val corrections = input.readInt()
                val order = input.readLong()
                val lastSeen = if (version < 3) migratedAt else input.readLong()
                val strength = if (version < 3) corrections.toDouble() else input.readDouble()
                if (!accepts(word) || corrections !in 1..64 || order <= previous || lastSeen < 0 ||
                    !strength.isFinite() || strength <= 0 || strength > 64) throw IOException("Personal memory entry")
                if (source.isNotEmpty() && (!accepts(source) || source != WordIndex.fold(source))) throw IOException("Personal correction key")
                val entry = Entry(word, source, corrections, order, lastSeen, strength)
                if (loaded.put(entry.key, entry) != null) throw IOException("Duplicate personal key")
                previous = order
            }
            if (input.read() != -1) throw IOException("Personal memory trailing data")
        }
        snapshot = loaded
        sequence = previous
    }

    companion object {
        const val MAX_WORDS = 2048
        const val HALF_LIFE_MILLIS = 45.0 * 86_400_000
        const val MIN_WEIGHT = 1.0 / 32
        private const val MAGIC = 0x47575031
        private const val VERSION = 3
        private const val MAX_BYTES = 524288

        @JvmStatic
        fun forExactSpellings(storage: PersonalStorage, alphabet: String, spellings: Predicate<String>) =
            PersonalWords(storage, alphabet, LongSupplier(System::currentTimeMillis), spellings)

        @JvmStatic fun validWord(word: String?) = validWord(word, GestureInput.ALPHABET)

        private fun validWord(word: String?, alphabet: String): Boolean {
            if (word == null || word.length !in 1..32) return false
            val key = WordIndex.fold(word)
            var states = key.length
            for (i in key.indices) {
                if (key[i] !in alphabet) return false
                if (i > 0 && key[i] == key[i - 1]) states++
            }
            return states <= 32
        }

        private fun hasInnerUppercase(word: String) = word.codePoints().skip(1).anyMatch(Character::isUpperCase)
        private fun typedKey(word: String) = word.lowercase(Locale.ROOT).replace('ё', 'е')
        private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
    }
}
