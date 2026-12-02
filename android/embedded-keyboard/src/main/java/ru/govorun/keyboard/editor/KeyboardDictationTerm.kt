// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.editor

import ru.govorun.keyboard.DictationTermResult
import ru.govorun.keyboard.KeyboardService
import ru.govorun.keyboard.R
import ru.govorun.keyboard.ui.showNotice

/** The selection is a literal term. Rule syntax is only accepted by the dictionary editor. */
fun normalizeSelectedDictationTerm(value: String): String? {
    if (value.length > 1000 || value.any(Char::isISOControl)) return null
    val term = value.trim()
    return term.takeIf {
        !it.startsWith('#') && '=' !in it && ',' !in it &&
            it.codePointCount(0, it.length) <= 500 && it.codePoints().anyMatch(Character::isLetterOrDigit)
    }
}

internal fun KeyboardService.canAddSelectedDictationTerm() =
    canUseTextTools() && !surface.compact && editing.selection != null

internal fun KeyboardService.addSelectedDictationTerm() {
    if (!canAddSelectedDictationTerm()) return
    val editor = captureEditor() ?: return
    val selected = runCatching { editor.connection.getSelectedText(0)?.toString() }.getOrNull()
    if (selected == null) {
        header.showNotice(getString(R.string.keyboard_dictation_term_invalid))
        return
    }
    val term = normalizeSelectedDictationTerm(selected)
    if (term == null) {
        header.showNotice(getString(R.string.keyboard_dictation_term_invalid))
        return
    }
    val host = textEditHost
    learningWorker.execute {
        val result = host.addDictationTerm(term)
        main.post {
            if (!ownsEditor(editor) || privateMode) return@post
            val message = when (result) {
                DictationTermResult.ADDED -> R.string.keyboard_dictation_term_added
                DictationTermResult.ALREADY_PRESENT -> R.string.keyboard_dictation_term_exists
                DictationTermResult.INVALID -> R.string.keyboard_dictation_term_invalid
                DictationTermResult.FAILED -> R.string.keyboard_dictation_term_failed
            }
            header.showNotice(getString(message))
        }
    }
}
