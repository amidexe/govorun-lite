// SPDX-License-Identifier: MIT
package ru.govorun.keyboard.suggestions

import android.content.res.AssetManager
import android.util.Log
import java.io.IOException

/** Shared immutable binary buffers per IME process; loaded only by background dictionary work. */
internal object TypingCompletionData {
    private val dictionaries = HashMap<String, TypedLexicon?>()
    private var russianHyphens: RussianHyphens? = null
    private var russianLiteralForms: RussianLiteralForms? = null
    private var literalFormsLoaded = false
    private var contextLoaded = false
    private var context: RussianWordContext? = null
    private var conversationLoaded = false
    private var conversation: RussianWordContext? = null
    private var casesLoaded = false
    private var cases: RussianCaseCompletions? = null
    private var dialogueLoaded = false
    private var dialogue: RussianDialoguePredictions? = null

    fun get(assets: AssetManager, language: String = "ru"): TypedLexicon? = synchronized(dictionaries) {
        if (language in dictionaries) return dictionaries[language]
        val (filename, alphabet) = when (language) {
            "ru" -> "russian-suggestions.rup" to ('а'..'я')
            "en" -> "english-suggestions.rup" to ('a'..'z')
            else -> return null
        }
        val dictionary = try {
            val predictions = if (language == "ru") {
                assets.open("keyboard/russian-prediction-exclusions.tsv").bufferedReader().useLines { PredictionSpellings(it) }
            } else PredictionSpellings()
            assets.openFd("keyboard/$filename").use { fd ->
                fd.createInputStream().use { stream ->
                    val mapped = stream.channel.map(java.nio.channels.FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength)
                    TypedLexicon(RupTable(mapped, alphabet), alphabet, predictions).also { lexicon ->
                        val prefix = filename.substringBefore('-')
                        assets.open("keyboard/$prefix-common-ids.bin").buffered().use { input ->
                            val index = java.io.DataInputStream(input)
                            require(index.readInt() == 0x43494431 && index.readInt() == lexicon.size)
                            val count = index.readInt()
                            require(count in 0..lexicon.size)
                            val ids = IntArray(count) { index.readInt().also { require(it in 0 until lexicon.size) } }
                            require(index.read() == -1)
                            lexicon.prepareAutomaticCorrections(ids)
                        }
                    }
                }
            }
        } catch (error: IOException) {
            Log.w("GovorunDictionary", "Completion data unavailable for $language", error)
            null
        } catch (error: IllegalArgumentException) {
            Log.w("GovorunDictionary", "Completion data invalid for $language", error)
            null
        }
        if (dictionary != null) dictionaries[language] = dictionary
        return dictionary
    }

    @Synchronized fun literalForms(assets: AssetManager): RussianLiteralForms? {
        if (!literalFormsLoaded) {
            val lexicon = get(assets) ?: return null
            russianLiteralForms = read(assets, "russian-literal-forms.bin") { RussianLiteralForms(it, lexicon) }
            literalFormsLoaded = true
        }
        return russianLiteralForms
    }

    @Synchronized fun hyphens(assets: AssetManager): RussianHyphens {
        russianHyphens?.let { return it }
        val frequencies = try {
            assets.open("keyboard/russian-hyphen-frequencies.tsv").bufferedReader().useLines { lines ->
                lines.mapNotNull { row ->
                    val separator = row.indexOf('\t')
                    if (separator <= 0) null else row.substring(separator + 1).toIntOrNull()
                        ?.takeIf { it > 0 }?.let { row.substring(0, separator) to it }
                }.toMap()
            }
        } catch (error: IOException) {
            Log.w("GovorunDictionary", "Russian hyphen frequencies unavailable", error)
            emptyMap()
        }
        return (get(assets)?.hyphens(frequencies) ?: RussianHyphens(null, corpusFrequencies = frequencies))
            .also { russianHyphens = it }
    }

    private fun <T> read(assets: AssetManager, name: String, decode: (ByteArray) -> T): T? = try {
        assets.open("keyboard/$name").use { decode(it.readBytes()) }
    } catch (error: IOException) {
        Log.w("GovorunDictionary", "Unavailable bundled asset $name", error)
        null
    } catch (error: IllegalArgumentException) {
        Log.w("GovorunDictionary", "Invalid bundled asset $name", error)
        null
    }

    @Synchronized fun context(assets: AssetManager): RussianWordContext? {
        if (!contextLoaded) {
            contextLoaded = true
            val lexicon = get(assets) ?: return null
            context = read(assets, "russian-suggestions.ruc") { RussianWordContext(it, lexicon) }
        }
        return context
    }

    @Synchronized fun conversation(assets: AssetManager): RussianWordContext? {
        if (!conversationLoaded) {
            conversationLoaded = true
            val lexicon = get(assets) ?: return null
            conversation = read(assets, "russian-conversation.ruc") { RussianWordContext(it, lexicon, collectIncoming = false) }
        }
        return conversation
    }

    @Synchronized fun cases(assets: AssetManager): RussianCaseCompletions? {
        if (!casesLoaded) {
            casesLoaded = true
            val lexicon = get(assets) ?: return null
            cases = read(assets, "russian-case-forms.bin") { RussianCaseCompletions(it, lexicon, context(assets)) }
        }
        return cases
    }

    @Synchronized fun dialogue(assets: AssetManager): RussianDialoguePredictions? {
        if (!dialogueLoaded) {
            dialogueLoaded = true
            val lexicon = get(assets) ?: return null
            dialogue = read(assets, "russian-dialogue-predictions.bin") { RussianDialoguePredictions(it, lexicon) }
        }
        return dialogue
    }
}
