// SPDX-License-Identifier: MIT
package ru.govorun.swipecore

import java.io.File
import org.pytorch.executorch.EValue
import org.pytorch.executorch.Module
import org.pytorch.executorch.Tensor
import ru.govorun.swipe.runtime.KeyMaskTensor

/** Owned by one decoder worker. Language dictionaries borrow the same loaded model. */
class SwipeEncoder : AutoCloseable {
    private var module: Module? = null
    private var modelFile: File? = null
    private var closed = false

    internal fun open(directory: File) {
        check(!closed) { "Swipe encoder closed" }
        val file = File(directory, "model_fp32.pte").absoluteFile
        if (module != null) {
            require(file == modelFile) { "Different swipe model in the same session" }
            return
        }
        val loaded = Module.load(file.path)
        try {
            loaded.loadMethod("forward")
        } catch (error: Throwable) {
            loaded.close()
            throw error
        }
        module = loaded
        modelFile = file
    }

    internal fun emissions(gesture: GestureInput, letters: Int): FloatArray =
        checkNotNull(module) { "Swipe encoder is not open" }.swipeEmissions(gesture, letters)

    /** A partial trace is not a finished word. Leave word ranking to the final pass. */
    fun partialSpelling(gesture: GestureInput, alphabet: String, accepts: (String) -> Boolean): String? =
        PartialSpelling.read(emissions(gesture, alphabet.length), alphabet, accepts)

    override fun close() {
        closed = true
        val loaded = module
        module = null
        loaded?.close()
    }
}

/** Keep the active letter columns and the final CTC blank from the layout-independent encoder. */
internal fun Module.swipeEmissions(gesture: GestureInput, letters: Int): FloatArray {
    val raw = forward(
        EValue.from(Tensor.fromBlob(gesture.points, longArrayOf(1, 2, 64))),
        EValue.from(Tensor.fromBlob(gesture.keys, longArrayOf(1, 64, 2))),
        EValue.from(KeyMaskTensor(gesture.mask)),
    )[0].toTensor().dataAsFloatArray
    check(raw.size == 32 * 65) { "Unexpected model output" }
    val stride = letters + 1
    val emissions = FloatArray(32 * stride)
    for (step in 0 until 32) {
        System.arraycopy(raw, step * 65, emissions, step * stride, letters)
        emissions[step * stride + letters] = raw[step * 65 + 64]
    }
    return emissions
}
