// @generated from shared/core serde JSON Schema; do not edit.
package com.govorun.core.generated

enum class BusinessCommandDictationSurface(val wireValue: String) {
    KEYBOARD("keyboard"),
    BIRD("bird");
    companion object {
        fun fromWire(value: String): BusinessCommandDictationSurface? =
            entries.firstOrNull { it.wireValue == value }
    }
}
