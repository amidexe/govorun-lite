// @generated from shared/core serde JSON Schema; do not edit.
package com.govorun.core.generated

data class BusinessCommandDeviceDay(
    val `birdDictations`: Long,
    val `date`: String,
    val `dictationImprovements`: Long,
    val `keyboardDictations`: Long,
    val `recognitionErrors`: Long,
    val `recognitionRtfBuckets`: List<Long>,
    val `recognitions`: Long,
    val `revision`: Long,
    val `speechSeconds`: Long,
    val `styleAttempts`: Long,
    val `styleFailures`: Long,
    val `styleSlow`: Long,
    val `textImprovements`: Long,
    val `words`: Long
)
