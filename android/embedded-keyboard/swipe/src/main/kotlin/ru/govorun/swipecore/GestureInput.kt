// SPDX-License-Identifier: MIT
package ru.govorun.swipecore

/** Model input uses actual letter hitboxes, the last simultaneous event, and 60 Hz then 64 samples. */
class GestureInput private constructor(
    @JvmField val points: FloatArray,
    @JvmField val keys: FloatArray,
    @JvmField val mask: BooleanArray,
) {
    companion object {
        const val ALPHABET = "абвгдежзийклмнопрстуфхцчшщыьэюя"
        const val ENGLISH_ALPHABET = "abcdefghijklmnopqrstuvwxyz"

        // Synthetic geometry initializes native buffers without touching typed text or gesture history.
        internal fun warmup(letters: Int): GestureInput {
            val points = FloatArray(128)
            for (sample in 0 until 64) {
                points[sample] = 0.2f + 0.6f * sample / 63
                points[64 + sample] = 0.5f
            }
            val keys = FloatArray(128)
            for (key in 0 until letters) {
                keys[key * 2] = (key % 10 + 0.5f) / 10
                keys[key * 2 + 1] = (key / 10 + 0.5f) / 4
            }
            return GestureInput(points, keys, BooleanArray(64) { it < letters })
        }

        @JvmStatic
        fun prepare(x: DoubleArray, y: DoubleArray, time: DoubleArray, boxes: DoubleArray) =
            prepare(x, y, time, boxes, ALPHABET.length)

        @JvmStatic
        fun prepareEnglish(x: DoubleArray, y: DoubleArray, time: DoubleArray, boxes: DoubleArray) =
            prepare(x, y, time, boxes, ENGLISH_ALPHABET.length)

        private fun prepare(x: DoubleArray, y: DoubleArray, time: DoubleArray, boxes: DoubleArray, letters: Int): GestureInput {
            require(x.size >= 2 && x.size == y.size && x.size == time.size && boxes.size == letters * 4) {
                "Expected aligned points and letter bounds"
            }
            var left = Double.POSITIVE_INFINITY
            var top = Double.POSITIVE_INFINITY
            var right = Double.NEGATIVE_INFINITY
            var bottom = Double.NEGATIVE_INFINITY
            for (offset in boxes.indices step 4) {
                for (i in offset until offset + 4) require(boxes[i].isFinite()) { "Non-finite bounds" }
                require(boxes[offset] < boxes[offset + 2] && boxes[offset + 1] < boxes[offset + 3]) { "Empty letter bounds" }
                left = minOf(left, boxes[offset])
                top = minOf(top, boxes[offset + 1])
                right = maxOf(right, boxes[offset + 2])
                bottom = maxOf(bottom, boxes[offset + 3])
            }
            val width = right - left
            val height = bottom - top
            val keys = FloatArray(128)
            val mask = BooleanArray(64)
            for (k in 0 until letters) {
                val offset = 4 * k
                keys[2 * k] = (((boxes[offset] + boxes[offset + 2]) / 2 - left) / width).toFloat()
                keys[2 * k + 1] = (((boxes[offset + 1] + boxes[offset + 3]) / 2 - top) / height).toFloat()
                mask[k] = true
            }
            val times = DoubleArray(x.size)
            val xs = DoubleArray(x.size)
            val ys = DoubleArray(x.size)
            var count = 0
            for (i in x.indices) {
                require(x[i].isFinite() && y[i].isFinite() && time[i].isFinite() && (i == 0 || time[i] >= time[i - 1])) {
                    "Non-finite or unordered gesture"
                }
                if (i < x.lastIndex && time[i] == time[i + 1]) continue
                times[count] = time[i]
                xs[count] = (x[i] - left) / width
                ys[count] = (y[i] - top) / height
                count++
            }
            require(count >= 2) { "Gesture has no elapsed time" }
            val start = times[0]
            val duration = times[count - 1] - start
            require(duration > 0 && duration <= 30_000) { "Unsupported gesture duration" }
            for (i in 0 until count) times[i] -= start

            val samples = maxOf(2, Math.rint(duration / (1000.0 / 60.0)).toInt() + 1)
            val atX = DoubleArray(samples)
            val atY = DoubleArray(samples)
            var j = 0
            for (s in 0 until samples) {
                val t = duration * s / (samples - 1)
                while (j + 1 < count - 1 && times[j + 1] < t) j++
                val fraction = (t - times[j]) / (times[j + 1] - times[j])
                atX[s] = xs[j] + fraction * (xs[j + 1] - xs[j])
                atY[s] = ys[j] + fraction * (ys[j + 1] - ys[j])
            }
            val points = FloatArray(128)
            // Excursions outside the letter region carry trajectory information.
            for (s in 0 until 64) {
                val index = (samples - 1) * s / 63.0
                val a = minOf(index.toInt(), samples - 2)
                val fraction = index - a
                points[s] = (atX[a] + fraction * (atX[a + 1] - atX[a])).toFloat()
                points[64 + s] = (atY[a] + fraction * (atY[a + 1] - atY[a])).toFloat()
            }
            return GestureInput(points, keys, mask)
        }
    }
}
