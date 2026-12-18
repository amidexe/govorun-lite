// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.swipecore

import java.nio.ByteBuffer

/** Validate mapped tables in bulk before serving the first gesture. */
internal object SwipeIndexValidation {
    init { System.loadLibrary("govorunbeam") }

    @JvmStatic external fun wordOffsets(offsets: ByteBuffer, bytes: Int): Boolean
    @JvmStatic external fun spellings(entries: ByteBuffer, wordCount: Int, bytes: Int): Boolean
    @JvmStatic external fun contextRows(entries: ByteBuffer, rows: Int, keyBytes: Int, wordCount: Int): Boolean
}
