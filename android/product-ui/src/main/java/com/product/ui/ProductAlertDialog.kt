package com.product.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/** Short messages and single-action confirmations use the settings palette and corners. */
@Composable
fun ProductAlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
    dismissButton: (@Composable () -> Unit)? = null,
) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = confirmButton,
        dismissButton = dismissButton,
        title = title,
        text = if (text == null) null else {
            { Box(Modifier.verticalScroll(rememberScrollState())) { text() } }
        },
        shape = RoundedCornerShape(ProductTokens.Settings.SheetRadius),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    )
}
