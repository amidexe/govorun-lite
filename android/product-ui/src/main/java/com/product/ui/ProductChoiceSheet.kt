package com.product.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetState
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.adamglin.PhosphorIcons
import com.adamglin.phosphoricons.Regular
import com.adamglin.phosphoricons.regular.Check

@ExperimentalMaterial3Api
@Composable
fun ProductModalSheet(
    onDismissRequest: () -> Unit,
    sheetState: SheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    content: @Composable ColumnScope.() -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = ProductTokens.Settings.SheetRadius, topEnd = ProductTokens.Settings.SheetRadius),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        content = content,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun <T> ProductChoiceSheet(
    title: String,
    selected: T?,
    options: List<T>,
    optionLabel: (T) -> String,
    onSelected: (T) -> Unit,
    onDismissRequest: () -> Unit,
    optionDescription: (T) -> String? = { null },
    optionIcon: (T) -> ImageVector? = { null },
) {
    ProductModalSheet(onDismissRequest = onDismissRequest) {
        Column(
            modifier = Modifier.fillMaxWidth().heightIn(max = 640.dp).testTag("product-choice-sheet")
                .verticalScroll(rememberScrollState())
                .padding(
                    start = ProductTokens.Spacing.Section,
                    end = ProductTokens.Spacing.Section,
                    bottom = ProductTokens.Spacing.Screen,
                ),
            verticalArrangement = Arrangement.spacedBy(ProductTokens.Spacing.Xl),
        ) {
            Text(
                title,
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(start = 8.dp, end = 8.dp, bottom = 4.dp),
            )
            Column(Modifier.selectableGroup()) {
                SettingsCells(options.size) { index ->
                    val option = options[index]
                    ProductChoiceRow(optionLabel(option), optionDescription(option), optionIcon(option),
                        selected = option == selected) {
                        onSelected(option)
                        onDismissRequest()
                    }
                }
            }
        }
    }
}

@Composable
private fun ProductChoiceRow(
    title: String, description: String?, icon: ImageVector?, selected: Boolean, onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = ProductTokens.Settings.Action)
            .background(if (selected) colors.secondaryContainer else Color.Transparent)
            .selectable(selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = ProductTokens.Settings.RowInset, vertical = ProductTokens.Spacing.Lg),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ProductTokens.Spacing.Xl),
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(ProductTokens.Size.ActiveIcon),
                tint = if (selected) colors.onSecondaryContainer else colors.onSurfaceVariant)
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge,
                color = if (selected) colors.onSecondaryContainer else colors.onSurface)
            if (!description.isNullOrBlank()) {
                Text(description, style = MaterialTheme.typography.bodySmall,
                    color = if (selected) colors.onSecondaryContainer else colors.onSurfaceVariant)
            }
        }
        if (selected) {
            Icon(PhosphorIcons.Regular.Check, null, Modifier.size(ProductTokens.Size.ActiveIcon), tint = colors.onSecondaryContainer)
        } else {
            Spacer(Modifier.size(ProductTokens.Size.ActiveIcon))
        }
    }
}
