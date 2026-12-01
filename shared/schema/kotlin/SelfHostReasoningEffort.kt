// @generated from shared/core serde JSON Schema; do not edit.
package com.govorun.core.generated

enum class SelfHostReasoningEffort(val wireValue: String) {
    DEFAULT("default"),
    NONE("none"),
    LOW("low"),
    HIGH("high");
    companion object {
        fun fromWire(value: String): SelfHostReasoningEffort? =
            entries.firstOrNull { it.wireValue == value }
    }
}
