// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard.suggestions

internal object ContextualPrefixNative {
    @JvmStatic external fun open(model: ByteArray, tokenizer: ByteArray, libraries: ByteArray,
        catalogue: ByteArray): Long
    @JvmStatic external fun openSwipe(model: ByteArray, tokenizer: ByteArray, libraries: ByteArray): Long
    @JvmStatic external fun openWordBoundary(model: ByteArray, libraries: ByteArray, catalogue: ByteArray,
        boundaries: ByteArray): Long
    @JvmStatic external fun suggest(handle: Long, history: ByteArray, prefix: ByteArray, placeCases: Int): Array<String>?
    @JvmStatic external fun suggestWithin(handle: Long, history: ByteArray, prefix: ByteArray,
        placeCases: Int, budgetMs: Long): Array<String>?
    @JvmStatic external fun suggestScored(handle: Long, history: ByteArray, prefix: ByteArray,
        placeCases: Int, probabilities: DoubleArray): Array<String>?
    @JvmStatic external fun swipeScores(handle: Long, history: ByteArray, words: ByteArray): DoubleArray?
    @JvmStatic external fun swipeStarts(handle: Long, history: ByteArray, words: ByteArray): DoubleArray?
    @JvmStatic external fun swipeMargin(handle: Long, history: ByteArray, first: ByteArray, second: ByteArray): Double
    @JvmStatic external fun warmHistory(handle: Long, history: ByteArray): Boolean
    @JvmStatic external fun close(handle: Long)
}
