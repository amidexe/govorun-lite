// SPDX-License-Identifier: MIT
package ru.govorun.swipe.runtime

import java.nio.ByteBuffer
import org.pytorch.executorch.DType
import org.pytorch.executorch.Tensor

/** The swipe encoder expects one boolean per layout slot. JNI reads this direct buffer. */
class KeyMaskTensor(activeKeys: BooleanArray) : Tensor(longArrayOf(1, activeKeys.size.toLong())) {
    private val data = allocateByteBuffer(activeKeys.size).apply {
        for (active in activeKeys) put(if (active) 1.toByte() else 0.toByte())
        rewind()
    }

    override fun dtype(): DType = DType.BOOL
    override fun getRawDataBuffer(): ByteBuffer = data
}
