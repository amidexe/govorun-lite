// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.suggestions

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.security.KeyStore
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import kotlin.math.pow
import kotlin.math.roundToInt
import ru.govorun.keyboard.KeyboardTextContext
import ru.govorun.swipecore.PersonalStorage

/** Local next-word history. Recent observations are available to suggestions before they reach disk. */
internal class PersonalContinuations(
    private val storage: PersonalStorage,
    private val privateKey: (String) -> String? = { null },
    private val now: () -> Long = System::currentTimeMillis,
    private val hiddenStorage: PersonalStorage? = null,
) {
    constructor(file: File, privateKey: (String) -> String? = { null }, now: () -> Long = System::currentTimeMillis) :
        this(PersonalStorage.file(file), privateKey, now, PersonalStorage.file(File(file.path + ".hidden")))

    data class Prediction(val word: String, val strength: Double, val lastUsed: Long,
        val leadStrip: Boolean = false, val freshRepeat: Boolean = false)

    // An integer unit is a tenth of one observation. A settled single use is evidence for a later repeat.
    private data class Observation(val spelling: String, val units: Int, val time: Long, val agedAt: Long)
    private data class Recent(val contexts: List<List<String>>, val word: String, val time: Long, val generation: Long)

    private val generation = AtomicLong()
    private var entries: Map<List<String>, Map<String, Observation>>? = null
    private val recent = ArrayDeque<Recent>()
    private var lastCommit: Long? = null
    private var maintenanceDue = Long.MAX_VALUE
    private var legacyFormat = false
    private var hidden: Set<String>? = null

    fun generation() = generation.get()
    fun invalidatePendingLearning() { generation.incrementAndGet() }

    @Synchronized fun remember(history: List<String>, word: String, expected: Long,
        privateWords: Set<String> = emptySet(), retyped: Boolean = false) {
        val next = TypedLexicon.key(word)
        if (generation() != expected || !valid(next)) return
        val contexts = contexts(history, privateWords).filter { matchesLanguage(it, next) }
        if (contexts.isEmpty()) return
        val blocked = hidden(contexts.last(), next, retyped)
        if (blocked && !retyped) return
        val time = now()
        recent.addLast(Recent(contexts, word, time, expected))
        if (lastCommit?.let { time - it in 0L until SAVE_INTERVAL } != true) flush(expected)
        while (recent.size > MAX_RECENT) recent.removeFirst()
    }

    @Synchronized fun flush(expected: Long, editorFinished: Boolean = false) {
        if (generation() != expected) return
        recent.removeAll { it.generation != expected }
        val time = now()
        val ready = recent.filter { editorFinished || time - it.time >= RECENT_MILLIS }
        if (ready.isEmpty() && time < maintenanceDue && !legacyFormat) return
        val updated = LinkedHashMap(load())
        for (item in ready) for (context in item.contexts) {
            val words = updated[context].orEmpty().toMutableMap()
            add(words, item.word, item.time)
            updated[context] = strongest(words, item.time)
        }
        for ((context, words) in updated.toMap()) {
            val kept = strongest(words, time)
            if (kept.isEmpty()) updated.remove(context) else updated[context] = kept
        }
        val excess = updated.values.sumOf(Map<String, Observation>::size) - MAX_ENTRIES
        if (excess > 0) {
            val weakest = updated.flatMap { (context, words) ->
                words.map { (key, observation) -> Triple(context, key, observation) }
            }.sortedWith(compareBy<Triple<List<String>, String, Observation>> { it.third.units }
                .thenBy { it.third.time }).take(excess)
            for ((context, key) in weakest) {
                val kept = updated.getValue(context) - key
                if (kept.isEmpty()) updated.remove(context) else updated[context] = kept
            }
        }
        if (save(updated, expected)) {
            recent.removeAll(ready.toSet())
            lastCommit = time
        }
    }

    fun suggestions(history: List<String>, prefix: String = "", privateWords: Set<String> = emptySet(),
        limit: Int = 3, allowed: (String) -> Boolean = { true }): List<String> =
        predictions(history, prefix, privateWords, limit, allowed = allowed).map(Prediction::word)

    @Synchronized fun predictions(history: List<String>, prefix: String = "", privateWords: Set<String> = emptySet(),
        limit: Int = 3, minimumContextWords: Int = 1, minimumStrength: Double = 0.0,
        allowed: (String) -> Boolean = { true }): List<Prediction> {
        if (history.isEmpty() || limit <= 0) return emptyList()
        val time = now()
        val current = generation()
        val prefixKey = TypedLexicon.key(prefix)
        val seen = mutableSetOf<String>()
        val selected = ArrayList<Prediction>(limit.coerceAtMost(MAX_PER_CONTEXT))
        val stored = try { load() } catch (_: IOException) { return emptyList() }
        val contexts = contexts(history, privateWords)
        val exact = contexts.lastOrNull() ?: return emptyList()
        val hidden = if (prefix.isEmpty()) runCatching { hiddenWords(exact) }.getOrDefault(emptySet()) else emptySet()
        val namedContext = KeyboardTextContext.nameContextLength(history) != null
        for (context in contexts.asReversed()) {
            if (context.size < minimumContextWords) break
            if (namedContext && context.size < exact.size && context.size == 1) break
            val primaryContext = selected.isEmpty()
            val words = stored[context].orEmpty().toMutableMap()
            for (item in recent) if (item.generation == current && context in item.contexts)
                add(words, item.word, item.time)
            val candidates = words.entries.asSequence()
                .filter { (key, value) -> key.startsWith(prefixKey) && key !in hidden && allowed(value.spelling) }
                .map { (_, value) -> Prediction(value.spelling, unitsAt(value, time).toDouble() / UNIT, value.time) }
                .filter { it.strength > 0 && it.strength >= minimumStrength }.toList()
            val strongest = candidates.maxOfOrNull(Prediction::strength) ?: continue
            val total = candidates.sumOf(Prediction::strength)
            val ranked = candidates.mapNotNull { candidate ->
                // A shorter context cannot reinstate a weak choice rejected by a more specific one.
                if (!seen.add(TypedLexicon.key(candidate.word))) return@mapNotNull null
                val share = candidate.strength / total
                val fresh = time - candidate.lastUsed < DAY_MILLIS
                val freshRepeat = fresh && candidate.strength > 1.0
                if (share < MIN_SHARE && candidate.strength < strongest && !(primaryContext && freshRepeat))
                    return@mapNotNull null
                val freshness = if (fresh) 1.0 else OLDER_PRIORITY
                if (prefixKey.isEmpty() && candidate.strength * freshness < MIN_PRIORITY) null
                else candidate.copy(strength = share * strongest * freshness, freshRepeat = freshRepeat)
            }.sortedWith(compareByDescending(Prediction::strength)
                .thenByDescending(Prediction::lastUsed).thenBy { TypedLexicon.key(it.word) })
            val preferred = if (primaryContext && prefixKey.isEmpty()) ranked.drop(1)
                .filter(Prediction::freshRepeat).maxByOrNull(Prediction::lastUsed) else null
            val ordered = if (preferred == null) ranked else listOf(ranked.first(), preferred) +
                ranked.drop(1).filterNot { it == preferred }
            val choices = ordered.take(limit - selected.size)
            selected.addAll(choices.mapIndexed { index, candidate ->
                if (preferred != null && index < 2 && strongest >= 2.0) candidate.copy(leadStrip = true) else candidate
            })
            if (selected.size == limit) return selected
        }
        return selected
    }

    @Synchronized fun discardInvalidated() {
        val current = generation()
        recent.removeAll { it.generation != current }
    }

    @Synchronized fun hideAfter(history: List<String>, privateWords: Set<String>, word: String, expected: Long): Boolean {
        if (generation() != expected) return false
        val context = contexts(history, privateWords).lastOrNull() ?: return false
        val spelling = TypedLexicon.key(word)
        if (spelling.length !in 1..64 || spelling.any(Char::isISOControl)) return false
        val key = contextKey(context) + spelling
        val current = loadHidden()
        if (key !in current) writeHidden((current + key).toList().takeLast(MAX_HIDDEN).toSet())
        return true
    }

    @Synchronized fun hiddenAfter(history: List<String>, privateWords: Set<String>): Set<String> =
        contexts(history, privateWords).lastOrNull()?.let(::hiddenWords).orEmpty()

    private fun hiddenWords(context: List<String>): Set<String> {
        val current = loadHidden()
        if (current.isEmpty()) return emptySet()
        val prefix = contextKey(context)
        return current.asSequence().filter { it.startsWith(prefix) }.map { it.removePrefix(prefix) }.toSet()
    }

    private fun hidden(context: List<String>, word: String, retyped: Boolean): Boolean {
        val current = loadHidden()
        if (current.isEmpty()) return false
        val key = contextKey(context) + word
        if (key !in current) return false
        if (retyped) writeHidden(current - key)
        return true
    }

    private fun contextKey(context: List<String>): String {
        val bytes = context.joinToString("\u0000").toByteArray(Charsets.UTF_8)
        return java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { HEX[(it.toInt() ushr 4) and 15].toString() + HEX[it.toInt() and 15] } + ":"
    }

    private fun loadHidden(): Set<String> {
        hidden?.let { return it }
        val data = hiddenStorage?.read(MAX_HIDDEN_BYTES)
        val rows = data?.toString(Charsets.UTF_8)?.lineSequence()?.filter(String::isNotEmpty)?.toList().orEmpty()
        if (rows.size > MAX_HIDDEN || rows.any { it.length !in 66..129 || it[64] != ':' ||
                it.take(64).any { ch -> ch !in HEX } || it.any(Char::isISOControl) })
            throw IOException("Invalid hidden continuation data")
        return rows.toSet().also { hidden = it }
    }

    private fun writeHidden(updated: Set<String>) {
        hiddenStorage?.write(updated.joinToString("\n").toByteArray(Charsets.UTF_8))
        hidden = updated
    }

    @Synchronized fun forget(word: String) = stageForget(word).invoke()

    @Synchronized fun stageForget(word: String): () -> Unit {
        val key = TypedLexicon.key(word)
        val privateToken = privateKey(key)
        fun containsWord(context: List<String>) = key in context || privateToken != null && privateToken in context
        val previous = load()
        val kept = previous.filterKeys { !containsWord(it) }.mapValues { (_, words) -> words - key }.filterValues { it.isNotEmpty() }
        val publish = if (kept == previous) null else stageSave(kept, null)
        return {
            publish?.invoke()
            recent.removeAll { TypedLexicon.key(it.word) == key || it.contexts.any(::containsWord) }
        }
    }

    @Synchronized fun reload() {
        invalidatePendingLearning()
        recent.clear()
        entries = null
        lastCommit = null
        maintenanceDue = Long.MAX_VALUE
        legacyFormat = false
        hidden = null
    }

    @Synchronized fun clear() {
        invalidatePendingLearning()
        recent.clear()
        storage.clear()
        hiddenStorage?.clear()
        hidden = emptySet()
        entries = emptyMap()
        lastCommit = null
        maintenanceDue = Long.MAX_VALUE
        legacyFormat = false
    }

    private fun contexts(history: List<String>, privateWords: Set<String>): List<List<String>> {
        val words = history.takeLast(3).map(TypedLexicon::key)
        val anchor = words.lastOrNull { !KeyboardTextContext.isSingleDigit(it) } ?: return emptyList()
        val letters = alphabet(anchor)
        val protected = privateWords.map(TypedLexicon::key).toSet()
        val safe = words.takeLastWhile { it.length <= MAX_CONTEXT_WORD_LENGTH && (valid(it) || it in protected) &&
            (it.firstOrNull(Char::isLetter) in letters || KeyboardTextContext.isSingleDigit(it)) }
            .map { if (it in protected) privateKey(it) else it }.takeLastWhile { it != null }.filterNotNull()
        return (1..safe.size).map(safe::takeLast).filter { context -> context.any { !KeyboardTextContext.isSingleDigit(it) } }
    }

    private fun periods(observation: Observation, time: Long) =
        (time - observation.agedAt).coerceAtLeast(0) / INTERVAL_MILLIS

    private fun unitsAt(observation: Observation, time: Long) =
        (observation.units - minOf(periods(observation, time), UNIT.toLong()).toInt()).coerceAtLeast(0)

    private fun age(observation: Observation, time: Long): Observation {
        val steps = periods(observation, time)
        if (steps == 0L) return observation
        return observation.copy(units = unitsAt(observation, time),
            agedAt = observation.agedAt + steps * INTERVAL_MILLIS)
    }

    private fun add(words: MutableMap<String, Observation>, word: String, time: Long) {
        val key = TypedLexicon.key(word)
        val old = words[key]
        val updatedAt = maxOf(time, old?.time ?: time)
        val prior = old?.let { unitsAt(it, updatedAt) } ?: 0
        words[key] = Observation(word, (prior + UNIT).coerceAtMost(MAX_UNITS), updatedAt, maxOf(updatedAt, old?.agedAt ?: updatedAt))
    }

    private fun strongest(words: Map<String, Observation>, time: Long): Map<String, Observation> =
        words.mapValues { (_, obs) -> age(obs, time) }.entries.filter { it.value.units > 0 }
            .sortedWith(compareByDescending<Map.Entry<String, Observation>> { it.value.units }.thenByDescending { it.value.time })
            .take(MAX_PER_CONTEXT).associate { it.key to it.value }

    private fun scheduleMaintenance(table: Map<List<String>, Map<String, Observation>>) {
        val oldest = table.values.minOfOrNull { words -> words.values.minOf { it.agedAt } }
        maintenanceDue = if (oldest == null || oldest > Long.MAX_VALUE - INTERVAL_MILLIS) Long.MAX_VALUE
            else oldest + INTERVAL_MILLIS
    }

    private fun save(updated: Map<List<String>, Map<String, Observation>>, expected: Long): Boolean {
        val publish = stageSave(updated, expected) ?: return false
        publish()
        return true
    }

    private fun stageSave(updated: Map<List<String>, Map<String, Observation>>, expected: Long?): (() -> Unit)? {
        if (!legacyFormat && entries.orEmpty() == updated) {
            if (expected != null && generation() != expected) return null
            return { entries = updated; scheduleMaintenance(updated) }
        }
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { output ->
            output.writeInt(VERSION)
            output.writeInt(updated.values.sumOf(Map<String, Observation>::size))
            for ((context, words) in updated) for (observation in words.values) {
                output.writeByte(context.size)
                context.forEach(output::writeUTF)
                output.writeUTF(observation.spelling)
                output.writeShort(observation.units)
                output.writeLong(observation.time)
                output.writeLong(observation.agedAt)
            }
        }
        if (expected != null && generation() != expected) return null
        storage.write(bytes.toByteArray())
        return { entries = updated; legacyFormat = false; scheduleMaintenance(updated) }
    }

    private fun load(): Map<List<String>, Map<String, Observation>> {
        entries?.let { return it }
        val data = storage.read(MAX_BYTES)
        val loaded = if (data == null) emptyMap() else try { readEntries(data) } catch (_: IOException) { emptyMap() }
        entries = loaded
        scheduleMaintenance(loaded)
        return loaded
    }

    private fun readEntries(data: ByteArray): Map<List<String>, Map<String, Observation>> =
        DataInputStream(data.inputStream()).use { input ->
            val version = input.readInt()
            val size = input.readInt()
            if (version !in 1..VERSION || size !in 0..MAX_ENTRIES) throw IOException("Invalid continuation record")
            val result = linkedMapOf<List<String>, MutableMap<String, Observation>>()
            repeat(size) {
                val context = if (version == 1) {
                    listOf(input.readUTF(), input.readUTF()).filter(String::isNotEmpty)
                } else {
                    val length = input.readUnsignedByte()
                    if (length !in 1..3) throw IOException("Invalid continuation record")
                    List(length) { input.readUTF() }
                }
                val word = input.readUTF()
                val count = when (version) {
                    1 -> input.readUnsignedByte().toDouble()
                    2 -> input.readDouble()
                    else -> input.readUnsignedShort().toDouble() / UNIT
                }
                val time = if (version == 1) input.readInt().toLong() * DAY_MILLIS else input.readLong()
                val anchor = if (version == VERSION) input.readLong() else maxOf(now(), time)
                val next = TypedLexicon.key(word)
                if (!valid(next) || context.any { !valid(it) } || !matchesLanguage(context, next) ||
                    !(count > 0.0 && count <= MAX_UNITS.toDouble() / UNIT) || time < 0 || anchor < time)
                    throw IOException("Invalid continuation record")
                val effective = if (version == VERSION) count else {
                    // Preserve the visibility of the old encrypted profile at migration, including its expiry.
                    val previous = count * .5.pow((anchor - time) / (30.0 * DAY_MILLIS))
                    if (previous < .75) return@repeat
                    previous
                }
                val words = result.getOrPut(context, ::linkedMapOf)
                if (words.put(next, Observation(word, (effective * UNIT).roundToInt(), time, anchor)) != null)
                    throw IOException("Invalid continuation record")
            }
            if (input.read() != -1) throw IOException("Trailing continuation data")
            legacyFormat = version != VERSION
            result
        }

    companion object {
        private const val VERSION = 3
        private const val MAX_ENTRIES = 4_096
        private const val MAX_HIDDEN = 256
        private const val MAX_HIDDEN_BYTES = 70_000
        private const val HEX = "0123456789abcdef"
        private const val MAX_PER_CONTEXT = 8
        private const val MAX_CONTEXT_WORD_LENGTH = 24
        private const val MAX_RECENT = 512
        private const val MAX_BYTES = 1_500_000
        private const val UNIT = 10
        private const val MAX_UNITS = 64 * UNIT
        private const val DAY_MILLIS = 86_400_000L
        private const val INTERVAL_MILLIS = 7 * DAY_MILLIS
        private const val MIN_SHARE = 0.25
        private const val OLDER_PRIORITY = 0.5
        private const val MIN_PRIORITY = 0.75

        private const val PUBLIC_MASS = 16.0

        /** Merge the personal observations with a reciprocal-rank distribution over the bundled candidates. */
        fun withPublicWords(general: List<String>, personal: List<Prediction>, minimumPublicLead: Int = 0): List<String> {
            if (personal.isEmpty()) return general
            if (general.isEmpty()) return personal.map(Prediction::word)
            val scale = PUBLIC_MASS / general.indices.sumOf { 1.0 / (it + 1) }
            val words = ArrayList<String>(general.size + personal.size)
            val spellings = personal.associate { TypedLexicon.key(it.word) to it.word }
            var i = 0
            fun addGeneral() {
                val word = general[i++]
                words.add(spellings[TypedLexicon.key(word)] ?: word)
            }
            for (choice in personal) {
                while (i < general.size && (i < minimumPublicLead || !choice.leadStrip &&
                    (!choice.freshRepeat || i < 2) && scale / (i + 1) >= choice.strength)) addGeneral()
                words.add(choice.word)
            }
            while (i < general.size) addGeneral()
            return words.distinctBy(TypedLexicon::key)
        }

        private const val SAVE_INTERVAL = 15_000L
        private const val KEY_ALIAS = "govorun_personal_continuations_v1"
        const val RECENT_MILLIS = 120_000L

        private fun alphabet(word: String) = if (word.firstOrNull(Char::isLetter) in 'a'..'z') 'a'..'z' else 'а'..'я'
        private fun valid(word: String): Boolean {
            val letters = alphabet(word)
            return KeyboardTextContext.isSingleDigit(word) || word.length in 1..32 && word.all { it in letters }
        }

        private fun matchesLanguage(context: List<String>, next: String): Boolean {
            val anchor = context.lastOrNull { !KeyboardTextContext.isSingleDigit(it) } ?: return false
            val letters = alphabet(anchor)
            return (KeyboardTextContext.isSingleDigit(next) || next.first() in letters) &&
                context.all { KeyboardTextContext.isSingleDigit(it) || it.first() in letters }
        }

        internal fun open(model: KeyboardPersonalModel): PersonalContinuations {
            return PersonalContinuations(
                model.section(KeyboardPersonalModel.CONTINUATIONS),
                privateKey = privateToken(),
                hiddenStorage = model.section(KeyboardPersonalModel.HIDDEN_CONTINUATIONS),
            )
        }

        private fun privateToken(): (String) -> String? {
            var mac: Mac? = null
            return { word ->
                runCatching {
                    val signer = mac ?: Mac.getInstance("HmacSHA256").apply { init(privateSigningKey()) }.also { mac = it }
                    val digest = signer.doFinal(word.toByteArray(Charsets.UTF_8))
                    val first = alphabet(word).first
                    // A 32-letter token fits the existing file format and exceeds the typed-word limit.
                    buildString(32) {
                        for (index in 0 until 16) {
                            val byte = digest[index].toInt()
                            append(first + ((byte ushr 4) and 15))
                            append(first + (byte and 15))
                        }
                    }
                }.getOrNull()
            }
        }

        @Synchronized private fun privateSigningKey(): SecretKey {
            val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            return store.getKey(KEY_ALIAS, null) as? SecretKey ?: KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_HMAC_SHA256, "AndroidKeyStore",
            ).apply {
                init(KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_SIGN).build())
            }.generateKey()
        }
    }
}
