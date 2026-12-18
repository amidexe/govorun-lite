// SPDX-License-Identifier: MIT
package ru.govorun.keyboard.suggestions

import android.content.res.AssetManager
import android.util.Log
import java.io.IOException

/** Shared immutable binary buffers per IME process; loaded only by background dictionary work. */
internal object TypingCompletionData {
    private val dictionaries = HashMap<String, TypedLexicon?>()
    private val hyphenLock = Any()
    private var russianHyphens: RussianHyphens? = null
    private var prepositionsLoaded = false
    private var russianPrepositions: RussianPrepositionBoundaries? = null
    private val yoLock = Any()
    private var yoLoaded = false
    private var russianYo: RussianYoSpellings? = null
    private var russianLiteralForms: RussianLiteralForms? = null
    private var literalFormsLoaded = false
    private var contextLoaded = false
    private var context: RussianWordContext? = null
    private var conversationLoaded = false
    private var conversation: RussianWordContext? = null
    private var casesLoaded = false
    @Volatile private var cases: RussianCaseCompletions? = null
    private var boundaryGrammarLoaded = false
    private var boundaryGrammar: RussianBoundaryGrammar? = null
    private val dialogueLock = Any()
    private var dialogueLoaded = false
    private var dialogue: RussianDialoguePredictions? = null
    @Volatile private var contextRanker: RussianContextRanker? = null
    private var contextRankerLoaded = false
    private val salutations = setOf("привет", "здравствуй", "здравствуйте", "приветствую",
        "добрый день", "добрый вечер", "доброе утро")
    private data class SalutationName(val word: String, val count: Int)
    private var salutationNameList: List<SalutationName>? = null

    fun isSalutation(text: String): Boolean =
        TypedLexicon.key(text.trimEnd().trimEnd(',').trimEnd()) in salutations

    private fun commonGivenNames(assets: AssetManager): List<SalutationName> =
        salutationNameList ?: read(assets, "russian-salutation-names.tsv") {
            it.decodeToString().lineSequence().filter(String::isNotEmpty).map { row ->
                val (word, count) = row.split('\t', limit = 2)
                SalutationName(word, count.toInt())
            }.take(100).toList()
        }.orEmpty().also { salutationNameList = it }

    @Synchronized fun salutationNames(assets: AssetManager, history: String, prefix: String,
        allowed: (String) -> Boolean): List<String> {
        if (!isSalutation(history)) return emptyList()
        val names = commonGivenNames(assets)
        val folded = TypedLexicon.key(prefix)
        val matching = names.asSequence()
            .filter { it.word.length > prefix.length && TypedLexicon.key(it.word).startsWith(folded) && allowed(it.word) }
            .distinctBy { TypedLexicon.key(it.word) }.take(2).toList()
        val leader = matching.firstOrNull() ?: return emptyList()
        // A much rarer name should not occupy a second slot merely because it shares a prefix.
        return matching.filter { 8 * it.count >= leader.count }.map { it.word }
    }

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

    // A cold swipe can be loading hyphens while typing waits for the spelling index.
    fun yoSpellings(assets: AssetManager): RussianYoSpellings? = synchronized(yoLock) {
        if (!yoLoaded) {
            val lexicon = get(assets) ?: return null
            russianYo = read(assets, "russian-yo-spellings.bin") { RussianYoSpellings(lexicon, it) }
            yoLoaded = true
        }
        russianYo
    }

    @Synchronized fun literalForms(assets: AssetManager): RussianLiteralForms? {
        if (!literalFormsLoaded) {
            val lexicon = get(assets) ?: return null
            russianLiteralForms = read(assets, "russian-literal-forms.bin") { RussianLiteralForms(it, lexicon) }
            literalFormsLoaded = true
        }
        return russianLiteralForms
    }

    fun hyphens(assets: AssetManager): RussianHyphens = synchronized(hyphenLock) {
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
        val aospCompletions = read(assets, "russian-aosp-compounds.tsv", RussianHyphens::readAospCompletions).orEmpty()
        (get(assets)?.hyphens(frequencies, aospCompletions)
            ?: RussianHyphens(null, corpusFrequencies = frequencies, aospCompletions = aospCompletions))
            .also { russianHyphens = it }
    }

    @Synchronized fun prepositions(assets: AssetManager): RussianPrepositionBoundaries? {
        if (!prepositionsLoaded) {
            val lexicon = get(assets) ?: return null
            russianPrepositions = try {
                assets.open("keyboard/russian-preposition-pairs.tsv").use { RussianPrepositionBoundaries(it, lexicon) }
            } catch (error: IOException) {
                Log.w("GovorunDictionary", "Russian preposition pairs unavailable", error)
                null
            } catch (error: IllegalArgumentException) {
                Log.w("GovorunDictionary", "Invalid Russian preposition pairs", error)
                null
            }
            prepositionsLoaded = true
        }
        return russianPrepositions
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
            cases = read(assets, "russian-case-forms.bin") {
                val commonNames = commonGivenNames(assets).associate { name -> TypedLexicon.key(name.word) to name.count }
                val patronymics = read(assets, "russian-popular-patronymics.tsv", ::RussianNameForms)
                val patronymicSpellings = read(assets, "russian-patronymics.tsv") { bytes ->
                    RussianNameForms(bytes).patronymicSpellingKeys()
                } ?: patronymics?.patronymicSpellingKeys().orEmpty()
                RussianCaseCompletions(it, lexicon, context(assets), boundaryGrammar(assets), commonNames, patronymics,
                    patronymicSpellings) {
                    read(assets, "russian-popular-surnames.tsv", ::RussianNameForms)
                }
            }
        }
        return cases
    }

    @Synchronized fun boundaryGrammar(assets: AssetManager): RussianBoundaryGrammar? {
        if (!boundaryGrammarLoaded) {
            val lexicon = get(assets) ?: return null
            boundaryGrammar = read(assets, "russian-boundary-grammar.bin") { RussianBoundaryGrammar(it, lexicon) }
            boundaryGrammarLoaded = true
        }
        return boundaryGrammar
    }

    fun dialogue(assets: AssetManager): RussianDialoguePredictions? = synchronized(dialogueLock) {
        if (!dialogueLoaded) {
            dialogueLoaded = true
            val lexicon = get(assets) ?: return null
            dialogue = read(assets, "russian-dialogue-predictions.bin") { RussianDialoguePredictions(it, lexicon) }
        }
        dialogue
    }

    fun readyContextRanker() = contextRanker

    fun readyCases() = cases

    @Synchronized fun prepareContextRanker(assets: AssetManager, lexicon: TypedLexicon) {
        if (contextRankerLoaded) return
        contextRankerLoaded = true
        contextRanker = RussianContextRanker.load(assets, lexicon)
    }
}
