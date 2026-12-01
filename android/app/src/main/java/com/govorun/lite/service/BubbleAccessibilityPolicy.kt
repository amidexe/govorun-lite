package com.govorun.lite.service

import androidx.annotation.IdRes
import androidx.annotation.StringRes
import com.govorun.lite.R
import com.govorun.lite.overlay.BubbleView

internal enum class BubbleAccessibilityNode(val virtualId: Int) {
    PRIMARY(1),
    CANCEL(2),
    STATUS(3),
}

internal enum class BubbleAccessibilityCommand {
    TAP,
    START_HOLD,
    STOP_HOLD,
    CONFIRM,
    CANCEL,
}

internal data class BubbleAccessibilityAction(
    @param:IdRes val id: Int,
    @param:StringRes val label: Int,
    val command: BubbleAccessibilityCommand,
)

internal data class BubbleAccessibilitySpec(
    val node: BubbleAccessibilityNode,
    @param:StringRes val label: Int,
    val click: BubbleAccessibilityCommand? = null,
    val actions: List<BubbleAccessibilityAction> = emptyList(),
)

internal data class BubbleInputState(
    val presentation: BubbleView.Presentation,
    val anchoredLeft: Boolean,
    val width: Int,
    val height: Int,
)

internal data class BubbleNodeBounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    fun contains(x: Float, y: Float): Boolean =
        x >= left && x < right && y >= top && y < bottom
}

internal fun bubbleAccessibilitySpecs(
    presentation: BubbleView.Presentation,
): List<BubbleAccessibilitySpec> = when (presentation) {
    BubbleView.Presentation.IDLE -> listOf(
        BubbleAccessibilitySpec(
            node = BubbleAccessibilityNode.PRIMARY,
            label = R.string.bubble_a11y_action_start_recording,
            click = BubbleAccessibilityCommand.TAP,
            actions = listOf(
                BubbleAccessibilityAction(
                    id = R.id.bubble_a11y_action_quick_input,
                    label = R.string.bubble_a11y_action_quick_input,
                    command = BubbleAccessibilityCommand.START_HOLD,
                ),
            ),
        ),
    )
    BubbleView.Presentation.LEGACY_RECORDING -> listOf(
        BubbleAccessibilitySpec(
            node = BubbleAccessibilityNode.PRIMARY,
            label = R.string.bubble_a11y_action_stop_recording,
            click = BubbleAccessibilityCommand.TAP,
        ),
    )
    BubbleView.Presentation.HOLD_RECORDING,
    BubbleView.Presentation.CONFIRM_RECORDING,
    -> listOf(
        BubbleAccessibilitySpec(
            node = BubbleAccessibilityNode.PRIMARY,
            label = R.string.bubble_a11y_action_finish_and_insert,
            click = if (presentation == BubbleView.Presentation.HOLD_RECORDING)
                BubbleAccessibilityCommand.STOP_HOLD else BubbleAccessibilityCommand.CONFIRM,
        ),
        BubbleAccessibilitySpec(
            node = BubbleAccessibilityNode.CANCEL,
            label = R.string.bubble_a11y_action_cancel_recording,
            click = BubbleAccessibilityCommand.CANCEL,
        ),
    )
    BubbleView.Presentation.PROCESSING -> listOf(
        BubbleAccessibilitySpec(
            node = BubbleAccessibilityNode.STATUS,
            label = R.string.bubble_a11y_processing,
        ),
    )
    BubbleView.Presentation.FALLBACK -> listOf(
        BubbleAccessibilitySpec(
            node = BubbleAccessibilityNode.STATUS,
            label = R.string.bubble_a11y_fallback,
        ),
    )
}

internal fun bubbleAccessibilityBounds(
    state: BubbleInputState,
    node: BubbleAccessibilityNode,
): BubbleNodeBounds {
    val width = state.width.coerceAtLeast(1)
    val height = state.height.coerceAtLeast(1)
    if (node == BubbleAccessibilityNode.STATUS) {
        return BubbleNodeBounds(0, 0, width, height)
    }

    if (state.presentation != BubbleView.Presentation.HOLD_RECORDING &&
        state.presentation != BubbleView.Presentation.CONFIRM_RECORDING) {
        return BubbleNodeBounds(0, 0, width, height)
    }
    val leftHalf = (node == BubbleAccessibilityNode.PRIMARY) == state.anchoredLeft
    val split = width / 2
    return if (leftHalf) BubbleNodeBounds(0, 0, split, height)
    else BubbleNodeBounds(split, 0, width, height)
}
