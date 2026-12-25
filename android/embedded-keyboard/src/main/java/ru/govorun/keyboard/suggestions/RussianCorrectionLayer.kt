package ru.govorun.keyboard.suggestions

import kotlin.math.tanh

internal class RussianCorrectionLayer(private val weights: FloatArray, private val bias: FloatArray) {
    fun apply(input: FloatArray, output: FloatArray, activate: Boolean) {
        for (j in output.indices) {
            var sum = 0f
            for (i in input.indices) sum += input[i] * weights[i * output.size + j]
            val value = sum + bias[j]
            output[j] = if (activate) tanh(value) else value
        }
    }
}
