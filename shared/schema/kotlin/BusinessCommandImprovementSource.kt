// @generated from shared/core serde JSON Schema; do not edit.
package com.govorun.core.generated

enum class BusinessCommandImprovementSource(val wireValue: String) {
    DICTATION("dictation"),
    TEXT("text");
    companion object {
        fun fromWire(value: String): BusinessCommandImprovementSource? =
            entries.firstOrNull { it.wireValue == value }
    }
}
