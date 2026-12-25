// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.suggestions

import android.content.ContentResolver
import android.content.Context
import android.database.ContentObserver
import android.database.SQLException
import android.os.Handler
import android.provider.UserDictionary.Words
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import ru.govorun.keyboard.KeyboardService
import ru.govorun.keyboard.KeyboardTextContext
import ru.govorun.keyboard.KeyboardWorkers
import ru.govorun.keyboard.Appearance
import ru.govorun.keyboard.ui.KeyboardPreferences
import ru.govorun.swipecore.WordIndex

internal data class SystemDictionaryEntry(val word: String, val shortcut: String?, val locale: String?)

internal class SystemDictionaryWords(entries: List<SystemDictionaryEntry>) {
    private val byLanguage = listOf("ru", "en").associateWith { language ->
        Language(entries.filter { it.locale == null || it.locale.replace('_', '-').substringBefore('-') == language })
    }

    fun language(language: String) = byLanguage[language] ?: Language.EMPTY

    internal class Language(entries: List<SystemDictionaryEntry>) {
        private val words = entries.map { it.word }.distinctBy(::key)
        private val exactWords = words.mapTo(HashSet(), ::key)
        private val shortcuts = entries.filter { !it.shortcut.isNullOrEmpty() }.groupBy { key(it.shortcut.orEmpty()) }
        private val expansions = shortcuts.mapNotNull { (shortcut, matches) ->
            matches.map { it.word }.distinct().singleOrNull()?.let { shortcut to it }
        }.toMap()

        fun protects(word: String) = key(word).let { it in exactWords || it in shortcuts }

        fun contains(word: String) = key(word) in exactWords

        fun savedMatches(prefix: String): Sequence<String> =
            words.asSequence().filter { it.startsWith(prefix) }

        fun hasSwipeShortcut(word: String) = shortcutExpansion(word) != null

        fun swipeCandidates(alphabet: String, start: Set<Char>, end: Set<Char>,
            includeShortcuts: Boolean = false, permitted: (String) -> Boolean): List<String> {
            val candidates = if (includeShortcuts) expansions.keys.asSequence() + words.asSequence()
                else words.asSequence()
            return candidates.distinctBy(::key).filter { word ->
                val folded = WordIndex.fold(word)
                folded.length in 2..32 && folded.first() in start && folded.last() in end &&
                    folded.all { it in alphabet } && permitted(word)
            }.take(96).toList()
        }

        fun shortcutAtEnd(text: String): String? = text.takeLastWhile { !it.isWhitespace() }
            .takeIf { key(it) in shortcuts }

        fun shortcutExpansion(shortcut: String): String? = expansions[key(shortcut)]

        fun offers(prefix: String, word: String): Boolean = prefix.isNotEmpty() &&
            (shortcuts[key(prefix)].orEmpty().any { it.word == word } ||
                (prefix.length >= 2 && word in words && key(word).startsWith(key(prefix))))

        fun completions(prefix: String, limit: Int, includeShortcuts: Boolean = true, permitted: (String) -> Boolean): List<String> {
            if (prefix.isEmpty()) return emptyList()
            val search = key(prefix)
            val expansions = if (includeShortcuts) shortcuts[search].orEmpty().asSequence().map { it.word } else emptySequence()
            val matching = if (search.length >= 2) words.asSequence().filter {
                key(it).startsWith(search) && it != prefix
            } else emptySequence()
            return (expansions + matching).filter(permitted).distinctBy(::key).take(limit).toList()
        }

        companion object {
            val EMPTY = Language(emptyList())
            private fun key(value: String) = value.lowercase(Locale.ROOT)
        }
    }
}

/** Publishes a local snapshot without asking a content provider on the editor thread. */
internal class SystemUserDictionary(
    private val resolver: ContentResolver,
    private val main: Handler,
    private val changed: () -> Unit,
) : AutoCloseable {
    private val worker = KeyboardWorkers.single("KeyboardSystemDictionary")
    private val generation = AtomicLong()
    private var observing = false
    private var enabled = false
    private var closed = false
    private var entries = emptyList<SystemDictionaryEntry>()
    @Volatile private var words = SystemDictionaryWords(entries)
    private val observer = object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean) { if (enabled) refresh() }
    }

    fun language(language: String) = words.language(language)

    fun refresh() {
        if (closed) return
        enabled = true
        if (!observing) {
            observing = try {
                resolver.registerContentObserver(Words.CONTENT_URI, true, observer)
                true
            } catch (_: SecurityException) { false }
              catch (_: IllegalArgumentException) { false }
        }
        val request = generation.incrementAndGet()
        worker.execute {
            if (request != generation.get()) return@execute
            val updated = readSystemDictionary(resolver)
            val snapshot = SystemDictionaryWords(updated)
            main.post {
                if (request == generation.get() && updated != entries) {
                    entries = updated
                    words = snapshot
                    changed()
                }
            }
        }
    }

    fun disable() {
        enabled = false
        generation.incrementAndGet()
        if (observing) resolver.unregisterContentObserver(observer)
        observing = false
        if (entries.isEmpty()) return
        entries = emptyList()
        words = SystemDictionaryWords(entries)
        changed()
    }

    fun addWord(context: Context, word: String, locale: Locale, result: (Boolean) -> Unit) {
        if (closed || !enabled) {
            result(false)
            return
        }
        worker.execute {
            fun isPresent() = SystemDictionaryWords(readSystemDictionary(resolver)).language(locale.language).contains(word)
            val added = try {
                if (!isPresent()) Words.addWord(context, word, 250, null, locale)
                isPresent()
            } catch (_: SecurityException) { false }
              catch (_: IllegalArgumentException) { false }
              catch (_: SQLException) { false }
            main.post {
                if (!closed) {
                    if (enabled && added) refresh()
                    result(added)
                }
            }
        }
    }

    override fun close() {
        closed = true
        enabled = false
        generation.incrementAndGet()
        if (observing) resolver.unregisterContentObserver(observer)
        worker.shutdownNow()
    }
}

internal fun readSystemDictionary(resolver: ContentResolver): List<SystemDictionaryEntry> = try {
    resolver.query(Words.CONTENT_URI, arrayOf(Words.WORD, Words.SHORTCUT, Words.LOCALE), null, null,
        "${Words.FREQUENCY} DESC, ${Words._ID} ASC")?.use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                val word = cursor.getString(0)?.trim()?.takeIf { it.isNotEmpty() && it.none(Char::isISOControl) } ?: continue
                val shortcut = cursor.getString(1)?.trim()?.takeIf { it.isNotEmpty() && it.none(Char::isISOControl) }
                val locale = cursor.getString(2)?.trim()?.lowercase(Locale.ROOT)?.takeIf(String::isNotEmpty)
                add(SystemDictionaryEntry(word, shortcut, locale))
            }
        }
    }.orEmpty()
} catch (_: SecurityException) { emptyList() }
  catch (_: IllegalArgumentException) { emptyList() }
  catch (_: SQLException) { emptyList() }

internal fun KeyboardService.systemWords(language: String): SystemDictionaryWords.Language =
    if (canReadSystemDictionary()) systemDictionary.language(language) else SystemDictionaryWords.Language.EMPTY

internal fun KeyboardService.canReadSystemDictionary(): Boolean =
    KeyboardTextContext.allowsPersonalVocabulary(currentInputEditorInfo) &&
        KeyboardPreferences.systemUserDictionaryEnabled(Appearance.prefs(this))

internal fun KeyboardService.canUseSystemDictionary(): Boolean =
    !privateMode && KeyboardTextContext.allowsPersonalLearning(currentInputEditorInfo) &&
        KeyboardPreferences.systemUserDictionaryEnabled(Appearance.prefs(this))
