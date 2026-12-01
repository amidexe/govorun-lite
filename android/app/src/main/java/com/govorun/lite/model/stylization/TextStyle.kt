package com.govorun.lite.model.stylization

sealed interface StylizationRequestStyle {
    val apiId: String

    data object Proofread : StylizationRequestStyle {
        override val apiId = "proofread"
    }
}

enum class TextStyle(override val apiId: String) : StylizationRequestStyle {
    FORMAL("formal"), LIGHT("light"), CONCISE("concise"), CUSTOM("custom");

    companion object {
        fun fromApiId(value: String?): TextStyle = valueOf(com.govorun.lite.shared.SharedLocalModels.scalar("style", value).uppercase())
    }
}
