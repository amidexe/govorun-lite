package com.product.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.ui.res.painterResource
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.adamglin.PhosphorIcons
import com.adamglin.phosphoricons.Regular
import com.adamglin.phosphoricons.regular.CaretRight

internal val LocalSettingsGroupGapColor = compositionLocalOf<Color?> { null }

data class ProductSectionItem<T>(
    val key: T,
    val title: String,
    val icon: ImageVector,
)

@Composable
fun ProductSettingsScaffold(
    title: String,
    onBack: () -> Unit,
    actions: List<ProductTopAction> = emptyList(),
    content: @Composable (PaddingValues) -> Unit,
) {
    ProductScaffold(title = title, onBack = onBack, actions = actions, content = content)
}

@Composable
fun <T> ProductSettingsShell(
    title: String,
    items: List<ProductSectionItem<T>>,
    selected: T,
    onSelected: (T) -> Unit,
    onBack: () -> Unit,
    content: LazyListScope.() -> Unit,
) {
    ProductSettingsScaffold(title = title, onBack = onBack) { innerPadding ->
        Column(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
            ProductSectionPicker(items, selected, onSelected)
            key(selected) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = productSettingsPadding(),
                    verticalArrangement = Arrangement.spacedBy(ProductTokens.Settings.GroupGap),
                    content = content,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun <T> ProductSectionPicker(
    items: List<ProductSectionItem<T>>,
    selected: T,
    onSelected: (T) -> Unit,
) {
    if (items.isEmpty()) return
    val colors = MaterialTheme.colorScheme
    val selectedIndex = items.indexOfFirst { it.key == selected }.coerceAtLeast(0)
    val backdrop = colors.pageBackdrop
    val tabs: @Composable () -> Unit = {
        items.forEachIndexed { index, item ->
            Tab(
                selected = index == selectedIndex,
                onClick = { onSelected(item.key) },
                selectedContentColor = colors.primary,
                unselectedContentColor = colors.onSurfaceVariant,
            ) {
                Column(
                    Modifier.heightIn(min = ProductTokens.Settings.Row).padding(horizontal = 4.dp, vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterVertically),
                ) {
                    Icon(item.icon, contentDescription = null, modifier = Modifier.size(20.dp))
                    Text(
                        item.title,
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth < (87.5f * items.size * LocalDensity.current.fontScale).dp) {
            PrimaryScrollableTabRow(
                selectedTabIndex = selectedIndex,
                edgePadding = 8.dp,
                containerColor = backdrop,
                tabs = tabs,
            )
        } else {
            PrimaryTabRow(selectedTabIndex = selectedIndex, containerColor = backdrop, tabs = tabs)
        }
    }
}

fun productSettingsPadding(): PaddingValues = PaddingValues(
    horizontal = ProductTokens.Spacing.Section,
    vertical = ProductTokens.Spacing.Lg + ProductTokens.Spacing.Lg,
)

@Composable
fun SettingsSection(
    title: String? = null,
    content: @Composable () -> Unit,
) {
    SettingsGroupColumn(title) {
        Surface(color = MaterialTheme.colorScheme.pageCard, contentColor = MaterialTheme.colorScheme.onSurface,
            shape = RoundedCornerShape(ProductTokens.Settings.GroupRadius)) {
            Column(Modifier.fillMaxWidth()) { content() }
        }
    }
}

/** A contextual message on the same grid as the settings rows. Its actions stay with the message. */
@Composable
fun SettingsMessageCard(
    icon: ImageVector,
    title: String,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    SettingsSection {
        Column(Modifier.fillMaxWidth().padding(horizontal = ProductTokens.Settings.RowInset,
            vertical = ProductTokens.Spacing.Section)) {
            Row(verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ProductTokens.Settings.IconGap)) {
                Icon(icon, null, Modifier.size(ProductTokens.Settings.LeadingIcon), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.bodyLarge)
                trailing?.invoke()
            }
            Column(Modifier.fillMaxWidth().padding(start = ProductTokens.Settings.LeadingIcon + ProductTokens.Settings.IconGap,
                top = ProductTokens.Spacing.Sm), verticalArrangement = Arrangement.spacedBy(ProductTokens.Spacing.Md), content = content)
        }
    }
}

@Composable
fun SettingsCells(
    count: Int,
    title: String? = null,
    content: @Composable (Int) -> Unit,
) {
    if (count == 0) return
    SettingsGroupColumn(title) {
        Column(verticalArrangement = Arrangement.spacedBy(ProductTokens.Settings.CellGap)) {
            repeat(count) { index ->
                val top = if (index == 0) ProductTokens.Settings.GroupRadius else ProductTokens.Settings.CellRadius
                val bottom = if (index == count - 1) ProductTokens.Settings.GroupRadius else ProductTokens.Settings.CellRadius
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.pageCard,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    shape = RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom),
                ) {
                    content(index)
                }
            }
        }
    }
}

data class SettingsDestination(
    val title: String,
    val icon: ImageVector,
    val summary: String? = null,
    val onClick: () -> Unit,
)

@Composable
fun SettingsDestinationList(destinations: List<SettingsDestination>) {
    val colors = MaterialTheme.colorScheme
    val itemColors = ListItemDefaults.segmentedColors(
        containerColor = colors.pageCard,
        contentColor = colors.onSurface,
        leadingContentColor = colors.onSurfaceVariant,
        supportingContentColor = colors.onSurfaceVariant,
    )
    val shapes = ListItemDefaults.shapes(shape = RoundedCornerShape(ProductTokens.Settings.CellRadius))
    val padding = PaddingValues(horizontal = ProductTokens.Settings.RowInset, vertical = ProductTokens.Spacing.Xl)
    Column(verticalArrangement = Arrangement.spacedBy(ProductTokens.Settings.CellGap)) {
        destinations.forEachIndexed { index, destination ->
            SegmentedListItem(
                onClick = destination.onClick,
                shapes = ListItemDefaults.segmentedShapes(index, destinations.size, shapes),
                modifier = Modifier.fillMaxWidth().heightIn(min = ProductTokens.Settings.Row)
                    .semantics { role = Role.Button },
                colors = itemColors,
                contentPadding = padding,
                leadingContent = { Icon(destination.icon, contentDescription = null, Modifier.size(ProductTokens.Settings.LeadingIcon)) },
                supportingContent = destination.summary?.let { summary ->
                    { Text(summary, style = MaterialTheme.typography.bodySmall) }
                },
            ) {
                Text(destination.title, style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

@Composable
private fun SettingsGroupColumn(title: String?, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        title?.let {
            Text(
                it,
                Modifier.padding(start = 8.dp, end = 8.dp, bottom = 8.dp).semantics { heading() },
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        val backdrop = MaterialTheme.colorScheme.pageBackdrop
        CompositionLocalProvider(LocalSettingsGroupGapColor provides backdrop, content = content)
    }
}

@Composable
fun SettingsLinkRow(
    icon: ImageVector? = null,
    title: String,
    summary: String? = null,
    value: String? = null,
    enabled: Boolean = true,
    indicatorColor: Color? = null,
    onClick: () -> Unit,
) {
    SettingsRow(
        Modifier.alpha(if (enabled) 1f else 0.38f)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        icon, indicatorColor,
    ) {
        SettingLabels(title, summary, value, Modifier.weight(1f))
        if (LocalSettingsGroupGapColor.current == null) {
            Icon(PhosphorIcons.Regular.CaretRight, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** The whole card opens one destination, including the visible tonal action. */
@Composable
fun SettingsActionCard(heading: String, icon: ImageVector, title: String, summary: String?, actionLabel: String, onClick: () -> Unit) {
    SettingsSection(heading) {
        Column(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = actionLabel, onClick = onClick)) {
            SettingsInfoRow(icon, title, summary)
            Surface(
                modifier = Modifier.padding(
                    start = ProductTokens.Settings.RowInset + ProductTokens.Settings.LeadingIcon + ProductTokens.Settings.IconGap,
                    end = ProductTokens.Settings.RowInset, bottom = ProductTokens.Spacing.Section,
                ),
                shape = ButtonDefaults.filledTonalShape,
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            ) {
                Box(Modifier.heightIn(min = ButtonDefaults.MinHeight).padding(ButtonDefaults.ContentPadding), contentAlignment = Alignment.Center) {
                    Text(actionLabel, style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

@Composable
fun SettingsInfoRow(
    icon: ImageVector? = null,
    title: String,
    summary: String? = null,
    trailing: @Composable (() -> Unit)? = null,
) {
    SettingsRow(icon = icon) {
        SettingLabels(title, summary, modifier = Modifier.weight(1f))
        trailing?.invoke()
    }
}

@Composable
fun SettingsSummaryRow(title: String, value: String, modifier: Modifier = Modifier, summary: String? = null) {
    Column(
        modifier.fillMaxWidth().heightIn(min = ProductTokens.Settings.Row)
            .padding(horizontal = ProductTokens.Settings.RowInset, vertical = ProductTokens.Spacing.Xl),
        verticalArrangement = Arrangement.Center,
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(ProductTokens.Spacing.Lg)) {
            Text(title, Modifier.weight(1f).alignByBaseline(), style = MaterialTheme.typography.bodyLarge)
            Text(value, Modifier.widthIn(max = 144.dp).alignByBaseline(), style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface, textAlign = TextAlign.End)
        }
        if (summary != null) SettingSupportingText(summary)
    }
}

@Composable
fun SettingsRadioRow(
    icon: ImageVector? = null,
    title: String,
    summary: String? = null,
    selected: Boolean,
    onClick: () -> Unit,
    supportingLabel: String? = null,
    supportingColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    action: (@Composable () -> Unit)? = null,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            SettingsRow(Modifier.selectable(selected, role = Role.RadioButton, onClick = onClick), icon) {
                if (icon == null) RadioButton(selected = selected, onClick = null)
                SettingLabels(title, summary, value = supportingLabel, modifier = Modifier.weight(1f), supportingColor = supportingColor)
                if (icon != null) RadioButton(selected = selected, onClick = null)
            }
        }
        action?.invoke()
    }
}

@Composable
fun SettingsSwitchRow(
    title: String,
    summary: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
    icon: ImageVector? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    SettingsRow(
        Modifier.alpha(if (enabled) 1f else 0.55f)
            .toggleable(checked, interactionSource = interaction, indication = null,
                enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange),
        icon,
    ) {
        SettingLabels(title, summary, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = null, enabled = enabled, interactionSource = interaction)
    }
}

@Composable
fun SettingsLinkSwitchRow(
    title: String,
    summary: String?,
    checked: Boolean,
    switchLabel: String,
    onOpen: () -> Unit,
    onCheckedChange: (Boolean) -> Unit,
    icon: ImageVector? = null,
    inlineStatus: Boolean = false,
) {
    Row(
        Modifier.fillMaxWidth().padding(end = ProductTokens.Settings.RowInset),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.weight(1f).heightIn(min = ProductTokens.Settings.Row)
                .clickable(role = Role.Button, onClick = onOpen)
                .padding(start = ProductTokens.Settings.RowInset, end = ProductTokens.Spacing.Xl,
                    top = ProductTokens.Spacing.Xl, bottom = ProductTokens.Spacing.Xl),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ProductTokens.Settings.IconGap),
        ) {
            icon?.let { Icon(it, null, Modifier.size(ProductTokens.Settings.LeadingIcon), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
            if (inlineStatus && !summary.isNullOrBlank()) {
                FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(title, Modifier.alignByBaseline().padding(end = ProductTokens.Spacing.Md), style = MaterialTheme.typography.bodyLarge)
                    Text(summary, Modifier.alignByBaseline(), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else SettingLabels(title, summary, modifier = Modifier.weight(1f), arrangement = Arrangement.Center)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.semantics { contentDescription = switchLabel },
        )
    }
}

@Composable
private fun SettingsRow(
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    indicatorColor: Color? = null,
    content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = ProductTokens.Settings.Row).then(modifier)
            .padding(horizontal = ProductTokens.Settings.RowInset, vertical = ProductTokens.Spacing.Xl),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ProductTokens.Settings.IconGap),
    ) {
        icon?.let {
            Box(Modifier.size(ProductTokens.Settings.LeadingIcon)) {
                Icon(it, null, Modifier.matchParentSize(), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                if (indicatorColor != null) Icon(painterResource(R.drawable.ic_dictation_indicator), null,
                    Modifier.matchParentSize(), tint = indicatorColor)
            }
        }
        content()
    }
}

@Composable
private fun SettingLabels(
    title: String,
    summary: String?,
    value: String? = null,
    modifier: Modifier = Modifier,
    arrangement: Arrangement.Vertical = Arrangement.spacedBy(2.dp),
    supportingColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    Column(modifier, verticalArrangement = arrangement) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        if (!value.isNullOrBlank()) SettingSupportingText(value, supportingColor)
        if (!summary.isNullOrBlank() && summary != value) SettingSupportingText(summary, supportingColor)
    }
}

@Composable
private fun SettingSupportingText(text: String, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = color)
}
