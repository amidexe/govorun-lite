/*
 * Copyright (C) 2013 The Android Open Source Project
 * Modified by HeliBoard contributors; adapted for Govorun, 2026.
 * SPDX-License-Identifier: Apache-2.0 AND GPL-3.0-only
 * From HeliBoard DictionaryFacilitatorImpl, 2d9869b2bf466874492f529d40630e135f4f14af.
 * Changes: scheduler port instead of coroutines; cancel replaced jobs; guard queued writes.
 */
package ru.govorun.keyboard.suggestions

/** Delayed user history, with the same 25-second correction window as HeliBoard. */
internal class PendingHistory(
    private val post: (Runnable, Long) -> Unit,
    private val remove: (Runnable) -> Unit,
    private val execute: (() -> Unit) -> Unit,
) {
    private class Addition(val write: () -> Unit) { lateinit var timer: Runnable }
    private data class TypedOccurrence(val editor: Any, val end: Int, val word: String)
    private val waiting = LinkedHashMap<Any, Addition>()

    fun add(key: String, delay: Long = DELAY_MS, write: () -> Unit) = enqueue(key, delay, write)

    fun addTyped(editor: Any, end: Int, word: String, write: () -> Unit) =
        enqueue(TypedOccurrence(editor, end, word), TYPED_DELAY_MS, write)

    @Synchronized private fun enqueue(key: Any, delay: Long, write: () -> Unit) {
        removePending(key)
        val addition = Addition(write)
        addition.timer = Runnable {
            execute {
                synchronized(this) {
                    if (waiting[key] !== addition) return@execute
                    waiting.remove(key)
                }
                addition.write()
            }
        }
        waiting[key] = addition
        post(addition.timer, delay)
    }

    private fun removePending(key: Any) { waiting.remove(key)?.let { remove(it.timer) } }

    @Synchronized fun cancel(key: String) { removePending(key) }

    @Synchronized fun cancelTypedEdits(editor: Any, start: Int) {
        waiting.keys.filterIsInstance<TypedOccurrence>()
            .filter { it.editor === editor && it.end >= start }.forEach(::removePending)
    }

    fun finishTyped(editor: Any) {
        val completed = synchronized(this) {
            waiting.keys.filterIsInstance<TypedOccurrence>().filter { it.editor === editor }.mapNotNull {
                waiting.remove(it)?.also { addition -> remove(addition.timer) }?.write
            }
        }
        completed.forEach(execute)
    }

    @Synchronized fun cancelTypedWord(word: String) {
        waiting.keys.filterIsInstance<TypedOccurrence>().filter { it.word == word }.forEach(::removePending)
    }

    @Synchronized fun hasWordStartingWith(prefix: String): Boolean =
        waiting.keys.any { key -> key is String && key.regionMatches(key.indexOf(':') + 1, prefix, 0, prefix.length, ignoreCase = true) }

    @Synchronized fun isEmpty() = waiting.isEmpty()
    @Synchronized fun clear() { waiting.values.forEach { remove(it.timer) }; waiting.clear() }

    companion object {
        const val DELAY_MS = 25_000L
        const val TYPED_DELAY_MS = 1_500L
    }
}
