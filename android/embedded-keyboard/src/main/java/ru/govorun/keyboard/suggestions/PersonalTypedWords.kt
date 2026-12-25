// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.suggestions

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.ByteArrayOutputStream
import ru.govorun.swipecore.PersonalStorage
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import ru.govorun.swipecore.PersonalWords

/** Pending confirmations and short-lived prefix suggestions. Promoted words use the main personal dictionary. */
internal class PersonalTypedWords(private val storage: PersonalStorage, private val now: () -> Long = System::currentTimeMillis) {
    constructor(file: File, now: () -> Long = System::currentTimeMillis) : this(PersonalStorage.file(file), now)
    private data class Key(val language: String, val word: String, val rejected: String)
    private data class Observation(val typed: Int, val accepted: Int, val first: Long, val last: Long) {
        val count get() = (typed + accepted).coerceAtMost(MAX_COUNT)
    }
    private data class RecentIndex(val entries: Map<Key, Observation>,
        val candidates: Map<String, List<Map.Entry<Key, Observation>>>)
    @Volatile private var recentIndex: RecentIndex? = null
    private val generation = AtomicLong()
    @Volatile private var entries: LinkedHashMap<Key, Observation>? = null

    fun generation() = generation.get()
    fun invalidatePendingLearning() { generation.incrementAndGet() }

    @Synchronized fun prepare() { load() }

    fun rejectionCount(language: String, word: String, replacement: String): Int {
        val key = Key(language, TypedLexicon.key(word), TypedLexicon.key(replacement))
        val entry = entries?.get(key) ?: return 0
        return if (expired(key, entry, now())) 0 else entry.count
    }

    fun prefersLiteral(language: String, word: String, replacement: String): Boolean =
        rejectionCount(language, word, replacement) >= REQUIRED_UNDOS

    fun confirm(language: String, word: String, expected: Long): Boolean =
        observe(confirmationKey(language, word), expected)

    fun learnedFromTyping(language: String, word: String): Boolean =
        (entries?.get(confirmationKey(language, word))?.typed ?: 0) >= REQUIRED_USES

    @Synchronized fun discardTypingConfirmation(language: String, word: String, expected: Long) {
        if (generation() != expected) return
        val key = confirmationKey(language, word)
        val current = load()
        if (key !in current) return
        val next = LinkedHashMap(current)
        next.remove(key)
        storage.write(encode(next))
        entries = next
    }

    fun recentRussianCompletion(prefix: String, allowed: (String) -> Boolean): String? {
        if (prefix.length < RECENT_PREFIX_LENGTH) return null
        val current = entries ?: return null
        val index = recentIndex?.takeIf { it.entries === current } ?: RecentIndex(current,
            current.entries.filter { (key, value) ->
                key.language == "ru" && key.rejected.isEmpty() && key.word.length >= RECENT_WORD_LENGTH &&
                    value.typed in 1 until REQUIRED_USES
            }.groupBy { it.key.word.take(RECENT_PREFIX_LENGTH) }
        ).also { recentIndex = it }
        val typed = TypedLexicon.key(prefix)
        val time = now()
        return index.candidates[typed.take(RECENT_PREFIX_LENGTH)].orEmpty().asReversed()
            .firstOrNull { (key, value) ->
                key.word.length > typed.length && key.word.startsWith(typed) &&
                    time - value.last in 0L until RECENT_SUGGESTION_AGE && allowed(key.word)
            }?.key?.word
    }

    private fun confirmationKey(language: String, word: String) = Key(language, TypedLexicon.key(word), "")

    fun reject(language: String, word: String, replacement: String, expected: Long): Boolean =
        replacement.isNotEmpty() && observe(Key(language, TypedLexicon.key(word), TypedLexicon.key(replacement)), expected)

    private fun expired(key: Key, value: Observation, time: Long): Boolean {
        val age = time - value.last
        val confirmed = if (key.rejected.isEmpty()) value.typed >= REQUIRED_USES else value.count >= REQUIRED_UNDOS
        return age >= if (confirmed) EXPIRATION else UNCONFIRMED_AGE
    }

    @Synchronized private fun observe(key: Key, expected: Long): Boolean {
        if (generation() != expected || !valid(key)) return false
        val next = LinkedHashMap(load())
        val previous = next.remove(key)
        val time = maxOf(now(), previous?.last ?: 0L)
        val retained = previous?.takeUnless { expired(key, it, time) }
        val observation = Observation(((retained?.typed ?: 0) + 1).coerceAtMost(MAX_COUNT),
            retained?.accepted ?: 0, retained?.first ?: time, time)
        next[key] = observation
        next.entries.removeAll { (entry, value) -> expired(entry, value, time) }
        if (next.size > MAX_ENTRIES) {
            val weakest = next.minWith(compareBy<Map.Entry<Key, Observation>> {
                it.key.rejected.isNotEmpty() && it.value.count >= REQUIRED_UNDOS
            }.thenBy {
                val age = (time - it.value.last).coerceAtLeast(0)
                it.value.count shr (age / HALF_LIFE).coerceAtMost(6).toInt()
            }.thenBy { it.value.last })
            next.remove(weakest.key)
        }
        val bytes = encode(next)
        if (generation() != expected) return false
        storage.write(bytes)
        entries = next
        return if (key.rejected.isEmpty()) observation.typed >= REQUIRED_USES else observation.count >= REQUIRED_UNDOS
    }

    @Synchronized fun stageForget(language: String, word: String): () -> Unit {
        val key = TypedLexicon.key(word)
        val next = LinkedHashMap(load())
        if (!next.keys.removeAll { it.language == language && (it.word == key || it.rejected == key) }) return {}
        storage.write(encode(next))
        return { entries = next }
    }

    private fun encode(next: Map<Key, Observation>): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { output ->
            output.writeInt(VERSION)
            output.writeInt(next.size)
            for ((entry, value) in next) {
                output.writeUTF(entry.language)
                output.writeUTF(entry.word)
                output.writeUTF(entry.rejected)
                output.writeByte(value.typed)
                output.writeByte(value.accepted)
                output.writeLong(value.first)
                output.writeLong(value.last)
            }
        }
        return bytes.toByteArray()
    }

    @Synchronized fun reload() {
        invalidatePendingLearning()
        entries = null
        prepare()
    }

    @Synchronized fun clear() {
        invalidatePendingLearning()
        storage.clear()
        entries = linkedMapOf()
    }

    private fun load(): LinkedHashMap<Key, Observation> {
        entries?.let { return it }
        val data = storage.read(MAX_BYTES) ?: return linkedMapOf<Key, Observation>().also { entries = it }
        if (data.size !in 8..MAX_BYTES) throw IOException("Invalid typing history length")
        val loaded = DataInputStream(data.inputStream()).use { input ->
            val version = input.readInt()
            if (version !in 1..VERSION) throw IOException("Invalid typing history version")
            val size = input.readInt()
            if (size !in 0..MAX_ENTRIES) throw IOException("Invalid typing history size")
            val result = linkedMapOf<Key, Observation>()
            repeat(size) {
                val key = Key(input.readUTF(), input.readUTF(), input.readUTF())
                val typed = input.readUnsignedByte()
                val accepted = if (version == 1) 0 else input.readUnsignedByte()
                val value = Observation(typed, accepted, input.readLong(), input.readLong())
                if (typed > MAX_COUNT || accepted > MAX_COUNT || value.count == 0 ||
                    value.first < 0 || value.last < value.first) throw IOException("Invalid typing history entry")
                if (valid(key) && result.put(key, value) != null) throw IOException("Duplicate typing history entry")
            }
            if (input.read() != -1) throw IOException("Invalid typing history end")
            result
        }
        entries = loaded
        return loaded
    }

    private fun valid(key: Key): Boolean {
        val alphabet = when (key.language) {
            "ru" -> 'а'..'я'
            "en" -> 'a'..'z'
            else -> return false
        }
        if (key.rejected.isEmpty() && PersonalSpellings.numberedLabel(key.word, key.language == "ru", requireCapitals = false)) return true
        return key.word.length in 2..32 && key.word.all { it in alphabet } &&
            key.rejected.length <= 32 && key.rejected.all { it in alphabet }
    }

    companion object {
        private const val VERSION = 2
        private const val MAX_ENTRIES = PersonalWords.MAX_WORDS * 2
        private const val MAX_BYTES = 2_000_000
        private const val MAX_COUNT = 64
        private const val REQUIRED_UNDOS = 2
        private const val REQUIRED_USES = 3
        private const val RECENT_PREFIX_LENGTH = 5
        const val RECENT_WORD_LENGTH = 8
        private const val RECENT_SUGGESTION_AGE = 24 * 60 * 60 * 1000L
        private const val UNCONFIRMED_AGE = 30 * 24 * 60 * 60 * 1000L
        private const val HALF_LIFE = 45 * 24 * 60 * 60 * 1000L
        private const val EXPIRATION = HALF_LIFE * 4
    }
}
