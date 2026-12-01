// SPDX-License-Identifier: MIT
package ru.govorun.swipecore

/** Bounded native full-alignment likelihoods for base and personal candidates. */
object ExactCtc {
    init {
        System.loadLibrary("govorunbeam")
    }

    @JvmStatic private external fun score(emissions: FloatArray, labels: IntArray, offsets: IntArray): DoubleArray

    @JvmStatic
    fun scores(emissions: FloatArray?, labels: IntArray?, offsets: IntArray?): DoubleArray {
        require(emissions != null && labels != null && offsets != null) { "Null CTC input" }
        return score(emissions, labels, offsets)
    }
}
