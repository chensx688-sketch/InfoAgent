package com.infoagent.ui.design

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Screen hierarchy without a fixed height; titles and labels wrap with system text scaling. */
@Composable
fun WorkspaceHeader(
    title: String,
    modifier: Modifier = Modifier,
    eyebrow: String? = null,
    subtitle: String? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val stacked = maxWidth < 320.dp || LocalDensity.current.fontScale >= 1.3f
        if (stacked) {
            Column {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically, content = actions)
                WorkspaceTitle(title, eyebrow, subtitle)
            }
        } else {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                Column(Modifier.weight(1f)) { WorkspaceTitle(title, eyebrow, subtitle) }
                Row(verticalAlignment = Alignment.CenterVertically, content = actions)
            }
        }
    }
}

@Composable
private fun WorkspaceTitle(title: String, eyebrow: String?, subtitle: String?) {
    val colors = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        eyebrow?.let { Text(it, color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelMedium) }
        Text(
            title, Modifier.semantics { heading() },
            color = colors.onSurface,
            style = MaterialTheme.typography.headlineLarge.copy(
                fontSize = 34.sp, lineHeight = 40.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.6).sp,
            ),
        )
        subtitle?.let { Text(it, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium) }
    }
}

@Composable
fun WorkspaceToolbarAction(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    if (colors.background.luminance() >= 0.5f) {
        val interaction = remember { MutableInteractionSource() }
        IconButton(onClick = onClick, enabled = enabled, interactionSource = interaction,
            modifier = modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).semantics { contentDescription = label }) {
            Box(Modifier.size(38.dp)
                .liquidFinish(interaction, shape = RoundedCornerShape(14.dp), compactDepth = true)
                .clearAndSetSemantics {},
                contentAlignment = Alignment.Center) {
                CompositionLocalProvider(LocalContentColor provides colors.onSurface.copy(alpha = if (enabled) 1f else 0.45f)) {
                    icon()
                }
            }
        }
        return
    }
    LiquidIconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.semantics { contentDescription = label },
    ) {
        Box(Modifier.clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
            CompositionLocalProvider(LocalContentColor provides colors.onSurface) { icon() }
        }
    }
}

/** A single higher-emphasis surface, with no blur or elevation tint. */
@Composable
fun WorkspaceLeadCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = colors.surfaceContainerLow, contentColor = colors.onSurface,
        border = BorderStroke(1.dp, colors.outlineVariant),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}

@Composable
fun WorkspaceSectionHeading(
    title: String,
    modifier: Modifier = Modifier,
    detail: String? = null,
    action: @Composable () -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
            detail?.let { Text(it, color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelMedium) }
        }
        action()
    }
}

/** Use trailing for status/value content. Keep independent click targets in a separate row. */
@Composable
fun WorkspaceRow(
    title: String,
    modifier: Modifier = Modifier,
    supportingText: String? = null,
    onClick: (() -> Unit)? = null,
    trailing: @Composable () -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth()
                .then(if (onClick != null) Modifier.liquidAction(onClick = onClick, restingGlass = false) else Modifier)
                .heightIn(min = 48.dp).padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, color = colors.onSurface, style = MaterialTheme.typography.bodyLarge)
                supportingText?.let { Text(it, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium) }
            }
            CompositionLocalProvider(LocalContentColor provides colors.onSurfaceVariant) { trailing() }
        }
        HorizontalDivider(color = colors.outlineVariant)
    }
}

/** Caller supplies state wording and real retry/action; nothing is clickable by default. */
@Composable
fun WorkspaceMessage(
    title: String,
    body: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth().padding(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = colors.onSurface)
        Text(body, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        if (actionLabel != null && onAction != null) {
            LiquidTextButton(onClick = onAction) { Text(actionLabel) }
        }
    }
}
