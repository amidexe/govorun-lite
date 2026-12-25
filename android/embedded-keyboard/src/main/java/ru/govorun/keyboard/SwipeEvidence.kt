// SPDX-License-Identifier: GPL-3.0-only
package ru.govorun.keyboard

import android.content.res.AssetManager
import java.io.DataInputStream
import java.io.InputStream

/** A weak corpus signal permits review, never deletion. Indexed by words.dat ID. */
internal class SwipeEvidence private constructor(private val sparse: ByteArray, private val size: Int) {
    fun sparse(id: Int) = id in 0 until size && sparse[id ushr 3].toInt() and (1 shl (id and 7)) != 0

    companion object {
        const val ASSET = "keyboard/russian-swipe-evidence.bin"

        fun read(input: InputStream, expectedDigest: ByteArray, count: Int): SwipeEvidence {
            val data = DataInputStream(input)
            val digest = ByteArray(32).also { data.readFully(it) }
            require(digest.contentEquals(expectedDigest)) { "Wrong swipe dictionary" }
            require(count in 1..5_000_000 && data.readInt() == count) { "Invalid swipe evidence count" }
            val bits = ByteArray((count + 7) ushr 3).also { data.readFully(it) }
            require(data.read() == -1) { "Invalid swipe evidence size" }
            return SwipeEvidence(bits, count)
        }
    }
}

internal class RussianSwipeVocabulary(private val assets: AssetManager) {
    private val digest = assets.open("swipe-ru/context.dat").use { raw ->
        DataInputStream(raw).run {
            readFully(ByteArray(20))
            ByteArray(32).also { readFully(it) }
        }
    }
    val exclusions = assets.open(SwipeExclusions.ASSET).buffered().use { SwipeExclusions.read(it, digest) }

    fun evidence(count: Int) = assets.open(SwipeEvidence.ASSET).buffered().use {
        SwipeEvidence.read(it, digest, count)
    }
}
