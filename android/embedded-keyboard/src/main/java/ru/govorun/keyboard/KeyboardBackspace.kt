// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard

import android.content.SharedPreferences
import android.graphics.RectF
import android.os.Handler
import android.text.InputType
import android.view.View
import android.view.ViewConfiguration
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.SurroundingText
import ru.govorun.input.EditorCommands
import ru.govorun.input.WordComposition
import ru.govorun.keyboard.editor.BackspaceCadence
import ru.govorun.keyboard.suggestions.TypedLexicon
import ru.govorun.keyboard.ui.KeyboardDeletePopup

internal const val DELETE_ACCELERATION = "keyboard_delete_acceleration"

internal fun SharedPreferences.backspaceAccelerationEnabled() = getBoolean(DELETE_ACCELERATION, false)

data class HeldDeleteAction(
    val perform: () -> Boolean,
    val clearAll: () -> Boolean,
    val byWord: Boolean = false,
    val previewClear: (Boolean) -> Boolean = { false },
    val commitClear: () -> Boolean = { false },
    val finish: () -> Unit = {},
)

internal class BackspaceRepeat(
    private val handler: Handler,
    private val begin: () -> HeldDeleteAction?,
    private val canClearAll: () -> Boolean = { true },
    private val onHeld: () -> Unit,
) : Runnable {
    private var step: HeldDeleteAction? = null
    private var popup: KeyboardDeletePopup? = null
    private var source: View? = null
    private val anchor = RectF()
    private var tick = 0
    val repeated get() = step != null && tick > 0 && !choosingClear
    private var choosingClear = false
    private var canResume = false
    private var resumed = false
    private val showAlternates = Runnable { showPopup() }

    private fun showPopup() {
        if (!canClearAll()) return
        val action = step ?: return
        val view = source ?: return
        if (popup == null) popup = KeyboardDeletePopup(view) {
            if (canClearAll()) action.commitClear()
        }.takeIf { it.show(anchor) }
    }

    fun start(view: View? = null, bounds: RectF? = null) {
        stop()
        val action = begin() ?: return
        step = action
        choosingClear = false
        if (view != null && bounds != null && canClearAll()) {
            source = view
            anchor.set(bounds)
            handler.postDelayed(showAlternates, com.product.ui.BirdPress.HOLD_DELAY_MS)
        }
        tick = 0
        handler.postDelayed(this, BackspaceCadence.START_DELAY)
    }

    override fun run() {
        val current = step ?: return
        onHeld()
        if (current.perform() && step === current) {
            tick = (tick + 1).coerceAtMost(1_000)
            handler.postDelayed(this, BackspaceCadence.interval(tick, current.byWord))
        }
        // A failed step ends repetition only. The finger still owns the popup
        // until UP/CANCEL and there can be text after the cursor.
    }

    fun move(x: Float, y: Float): Boolean {
        val view = source ?: return false
        if (!canClearAll()) {
            popup?.dismiss()
            return choosingClear
        }
        if (!choosingClear && y < anchor.top - ViewConfiguration.get(view.context).scaledTouchSlop) {
            showPopup()
            if (popup == null) return false
            choosingClear = true
            handler.removeCallbacks(this)
            onHeld()
        }
        if (choosingClear) {
            val target = popup ?: return true
            val wasOver = target.hovered
            target.move(x, y)
            if (wasOver != target.hovered) {
                canResume = step?.previewClear?.invoke(target.hovered) == true && !target.hovered
            }
            // Returning to the key cancels the selection. Only a continued hold
            // on Backspace itself should restart ordinary deletion.
            val backOnKey = canResume && anchor.contains(x, y)
            if (backOnKey != resumed) {
                resumed = backOnKey
                handler.removeCallbacks(this)
                if (resumed) handler.postDelayed(this, BackspaceCadence.interval(tick, step?.byWord == true))
            }
        }
        return choosingClear
    }

    fun finish(x: Float, y: Float): Boolean {
        val consumed = choosingClear
        try {
            if (consumed && canClearAll()) popup?.finish(x, y)
        } finally {
            stop()
        }
        return consumed
    }

    fun clearFromAccessibility(): Boolean {
        if (!canClearAll()) return false
        val action = begin() ?: return false
        return try { action.clearAll() } finally { action.finish() }
    }

    private fun closePopup() {
        handler.removeCallbacks(showAlternates)
        popup?.dismiss(); popup = null; source = null; choosingClear = false
        canResume = false
        resumed = false
    }

    fun stop() {
        handler.removeCallbacks(this)
        closePopup()
        val previous = step
        step = null
        previous?.finish?.invoke()
    }
}

internal class BackspaceEditing {
    private val composing = WordComposition()
    private val typed = StringBuilder()
    private val neighbors = ArrayList<Char?>()
    private val taps = ArrayList<List<TypedLexicon.TapOption>>()
    private var firstTapTime: Long? = null
    private var rapidPair = false
    private var rapidRun = false
    private var awaitingRetype = false
    private var beforeSpace: TypedEvidence? = null

    var lastLetterTap: Long? = null
        private set
    val typedLetterCount get() = if (awaitingRetype) 0 else typed.length
    val needsRapidConfirmation get() = composing.needsRapidConfirmation

    fun rapidPrefix(connection: InputConnection, tap: Long?): String? {
        val previous = lastLetterTap ?: composing.spaceTapTime(connection) ?: return null
        if (tap == null || tap - previous !in 0L..ViewConfiguration.getTapTimeout().toLong()) return null
        return composing.rapidPrefix(connection)
    }

    fun settleRapidPrefix(connection: InputConnection, snapshot: SurroundingText?) =
        composing.settleRapidPrefix(connection, snapshot)

    fun typedBeforeSpace(connection: InputConnection, snapshot: SurroundingText): TypedEvidence? {
        val end = snapshot.selectionEnd
        if (end != snapshot.selectionStart || end != snapshot.text.length || typed.length !in 1..32 ||
            snapshot.offset + end != composing.ownedCaret(connection) || !composing.ownsIsolatedPrefix(connection, typed) ||
            !snapshot.text.endsWith(typed)) return null
        return typedEvidence(connection)
    }

    fun rememberCommittedSpace(connection: InputConnection, before: SurroundingText?, tapTime: Long?, prefix: TypedEvidence?) {
        composing.rememberCommittedSpace(connection, before, tapTime)
        beforeSpace = prefix?.takeIf { composing.spaceTapTime(connection) != null }
    }

    fun adjacentLetterPrefix(connection: InputConnection): String? =
        typed.takeIf { !awaitingRetype && it.length in 1..32 && lastLetterTap != null &&
            composing.ownsIsolatedPrefix(connection, it) }?.toString()

    fun typedBoundaryPrefix(connection: InputConnection): String? =
        typed.takeIf { it.length in 2..32 && lastLetterTap != null && composing.ownsWord(connection) }?.toString()

    fun justTypedLetter(connection: InputConnection, downTime: Long): Boolean =
        composing.ownsWord(connection) && lastLetterTap?.let { downTime - it in 0L until 500L } == true

    fun confirmedFreshPrefix(connection: InputConnection) = composing.confirmedFreshPrefix(connection)

    fun resumeAfterRestart(connection: InputConnection) = composing.resumeAfterRestart(connection, typed)

    fun ownsWord(connection: InputConnection) = composing.ownsWord(connection)
    fun offerWord(connection: InputConnection, word: String, snapshot: SurroundingText) =
        composing.offerWord(connection, word, snapshot)

    fun offeredSnapshot(connection: InputConnection, word: String, end: Int) =
        composing.offeredSnapshot(connection, word, end)

    fun ownedCaret(connection: InputConnection) = composing.ownedCaret(connection)

    data class TypedEvidence(
        val word: String,
        val neighbors: List<Char?>,
        val history: List<String>,
        val taps: List<List<TypedLexicon.TapOption>>,
        val rapidPair: Boolean = false,
        val adjacentWord: Boolean = false,
        val rapidRun: Boolean = false,
        val retypedSuffix: Boolean = false,
        val afterComma: Boolean = false,
    )

    fun typedEvidence(connection: InputConnection): TypedEvidence? {
        if (awaitingRetype || typed.isEmpty()) return null
        val history = composing.correctionHistory(connection, typed) ?: return null
        return correctionEvidence(typed.toString(), history)
    }

    fun tapEvidence(connection: InputConnection, word: String): List<List<TypedLexicon.TapOption>> =
        if (!awaitingRetype && ownsWord(connection) && word.contentEquals(typed)) taps.toList() else emptyList()

    fun type(connection: InputConnection, text: String, enabled: Boolean, neighbor: Char? = null,
        options: List<TypedLexicon.TapOption> = emptyList(), tapTime: Long? = null, inBatch: Boolean = false,
        beforeEdit: SurroundingText? = null, rapid: Boolean = false, spaceBefore: Boolean = false): Boolean {
        beforeSpace = null
        val appended = if (rapid && enabled && inBatch && beforeEdit == null && !spaceBefore)
            composing.appendRapidLetterInBatch(connection, text) else null
        val accepted = appended ?: if (inBatch) composing.typeInBatch(connection, text, enabled, beforeEdit, spaceBefore) else composing.type(connection, text, enabled)
        if (beforeEdit != null && beforeEdit.selectionStart != beforeEdit.selectionEnd) clearTapEvidence()
        if (accepted && enabled && text.singleOrNull()?.isLetter() == true && typed.length < 64) {
            awaitingRetype = false
            // Require consecutive real key-down intervals within this word. An edit or pause ends the run.
            rapidRun = if (typed.isEmpty()) tapTime != null else rapidRun &&
                lastLetterTap?.let { tapTime != null && tapTime - it in 1L..160L } == true
            lastLetterTap = tapTime
            if (typed.isEmpty()) firstTapTime = tapTime
            if (typed.length == 1) rapidPair = firstTapTime?.let { tapTime != null && tapTime - it in 0L..160L } == true
            typed.append(text)
            neighbors.add(neighbor)
            taps.add(options)
        } else clearTapEvidence()
        return accepted
    }

    fun correct(connection: InputConnection, delimiter: String, lengths: IntRange,
        beforeEdit: SurroundingText? = null, rangeAllowed: (CharSequence, Int, Int) -> Boolean = { _, _, _ -> true }, replacement: (TypedEvidence) -> String?) =
        composing.correct(connection, delimiter, lengths, beforeEdit, rangeAllowed) { word, history ->
            // WordComposition has verified a fresh, owned token against the live field.
            // A deletion on its own does not assert that the remaining spelling is unintended.
            val input = correctionEvidence(word, history)
            if (delimiter == " " && input.taps.isEmpty() && lastLetterTap != null &&
                typed.isNotEmpty() && typed.length < word.length && word.endsWith(typed)) {
                replacement(input.copy(retypedSuffix = true))
            } else replacement(input)
        }.also { clearTapEvidence() }

    private fun correctionEvidence(word: String, history: ru.govorun.input.WordComposition.WordHistory): TypedEvidence {
        if (awaitingRetype || !word.contentEquals(typed)) return TypedEvidence(word, emptyList(), history.words, emptyList(), adjacentWord = history.adjacent)
        return TypedEvidence(word, neighbors.toList(), history.words, taps.toList(), typed.length == 2 && rapidPair, history.adjacent,
            typed.length >= 3 && rapidRun, afterComma = history.afterComma)
    }

    fun discardLearningPrefix(word: String) {
        if (typed.isNotEmpty() && word.startsWith(typed, ignoreCase = true)) clearTapEvidence()
    }

    private fun clearTapEvidence() {
        typed.setLength(0)
        neighbors.clear()
        taps.clear()
        awaitingRetype = false
        endTapRun()
    }

    private fun endTapRun() {
        firstTapTime = null
        lastLetterTap = null
        rapidPair = false
        rapidRun = false
    }

    fun supportsWords(info: EditorInfo?, privateMode: Boolean): Boolean {
        val type = info?.inputType ?: return false
        if (privateMode || type and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT) return false
        return !KeyboardTextContext.isAddressField(type) || KeyboardTextContext.isAddressSearch(info) ||
            KeyboardTextContext.allowsTypedCorrection(type)
    }

    private fun markWord(connection: InputConnection) {
        clearTapEvidence()
        composing.reopen(connection, afterBackspace = true)
    }

    fun deleteCharacter(connection: InputConnection, markWord: Boolean, editorInfo: EditorInfo?): Boolean {
        val prefix = beforeSpace
        beforeSpace = null
        if (markWord && prefix != null) {
            val history = WordComposition.WordHistory(prefix.history, prefix.adjacentWord, prefix.afterComma)
            composing.deleteCommittedSpace(connection, prefix.word, history)?.let { accepted ->
                clearTapEvidence()
                if (accepted) {
                    typed.append(prefix.word)
                    neighbors.addAll(prefix.neighbors)
                    taps.addAll(prefix.taps)
                    awaitingRetype = true
                }
                return accepted
            }
        }
        if (markWord) composing.deleteLast(connection, EditorOps::previousGrapheme)?.let { accepted ->
            // Preserve only taps that still match the whole IME-owned prefix. The editor
            // has confirmed its caret and text in deleteLast. Never carry the fast run over.
            if (accepted && typed.length > 1) {
                val last = typed.lastIndex
                typed.setLength(last)
                if (composing.correctionHistory(connection, typed) != null) {
                    neighbors.removeAt(last)
                    taps.removeAt(last)
                    endTapRun()
                    awaitingRetype = true
                    return true
                }
            }
            clearTapEvidence()
            return accepted
        }
        if (!release(connection)) return false
        return EditorOps.delete(connection, editorInfo = editorInfo).also { if (it && markWord) markWord(connection) }
    }

    /** Drop the tracked word and tap history before an unrelated edit. */
    fun release(connection: InputConnection?): Boolean {
        beforeSpace = null
        clearTapEvidence()
        return composing.finish(connection)
    }

    fun onSelectionChanged(connection: InputConnection?, oldStart: Int, oldEnd: Int,
        start: Int, end: Int, composingStart: Int = -1, composingEnd: Int = -1): Boolean =
        composing.onSelectionChanged(connection, oldStart, oldEnd, start, end, composingStart, composingEnd)
            .also {
                if (!composing.ownsWord) clearTapEvidence()
                if (connection == null || composing.spaceTapTime(connection) == null) beforeSpace = null
            }

    fun clearAll(connection: InputConnection): Boolean {
        val previous = EditorOps.position(connection) ?: return false
        if (!release(connection)) return false
        return EditorCommands.clearAll(connection, previous.first, previous.second)
    }

    fun deleteRepeatStep(connection: InputConnection, byWord: Boolean, editorInfo: EditorInfo?): Boolean {
        if (!release(connection)) return false
        return EditorOps.delete(connection, byWord, editorInfo, repeating = true)
    }
}
