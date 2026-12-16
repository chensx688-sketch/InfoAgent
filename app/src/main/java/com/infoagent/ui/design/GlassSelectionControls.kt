package com.infoagent.ui.design

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

@Composable
internal fun LiquidSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    label: String,
    enabled: Boolean = true,
) {
    val source = remember { MutableInteractionSource() }
    val colors = MaterialTheme.colorScheme
    val dark = colors.background.luminance() < 0.5f
    val tint = if (checked) {
        if (dark) colors.onSurface.copy(alpha = .085f) else colors.primary.copy(alpha = .32f)
    } else Color.Transparent
    Box(
        Modifier.minimumInteractiveComponentSize().size(46.dp, 26.dp)
            .graphicsLayer { alpha = if (enabled) 1f else .45f }
            .liquidFinish(source, tint = tint, compactDepth = true)
            .toggleable(value = checked, interactionSource = source, indication = null, enabled = enabled,
                role = Role.Switch, onValueChange = onCheckedChange)
            .semantics { contentDescription = label }
            .padding(horizontal = 4.dp),
        contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Box(
            Modifier.size(18.dp).background(
                if (checked) {
                    if (dark) DarkControlMaterial.SelectedFace else colors.primary
                } else colors.onSurfaceVariant,
                CircleShape,
            ),
        )
    }
}

@Composable
internal fun LiquidCheckbox(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val source = remember { MutableInteractionSource() }
    val tint = if (checked) MaterialTheme.colorScheme.primary.copy(alpha = .24f) else Color.Transparent
    Box(
        modifier.minimumInteractiveComponentSize().size(40.dp)
            .graphicsLayer { alpha = if (enabled) 1f else .45f }
            .liquidFinish(source, tint = tint, compactDepth = true)
            .toggleable(value = checked, interactionSource = source, indication = null, enabled = enabled,
                role = Role.Checkbox, onValueChange = onCheckedChange)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        // The platform indicator only draws here; the glass parent owns the sole click/semantics.
        androidx.compose.material3.Checkbox(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
internal fun LiquidRadioRow(
    selected: Boolean,
    onClick: () -> Unit,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val colors = MaterialTheme.colorScheme
    val dark = colors.background.luminance() < 0.5f
    val tint = if (selected) {
        if (dark) colors.onSurface.copy(alpha = DarkControlMaterial.SelectedRadioFaceAlpha)
        else colors.primary.copy(alpha = .17f)
    } else Color.Transparent
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .graphicsLayer { alpha = if (enabled) 1f else .45f }
            .liquidFinish(source, tint = tint, shape = RoundedCornerShape(12.dp), compactDepth = true)
            .selectable(selected = selected, interactionSource = source, indication = null, enabled = enabled,
                role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val rim = if (selected) {
            if (dark) DarkControlMaterial.SelectedFace else colors.primary
        } else colors.onSurfaceVariant
        Box(Modifier.padding(end = 10.dp).size(19.dp).border(1.5.dp, rim, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) Box(Modifier.size(8.dp).background(rim, CircleShape))
        }
        content()
    }
}

/** Keep the native Popup menu item's focus and keyboard behaviour; share its press source. */
@Composable
internal fun LiquidMenuItem(
    text: @Composable () -> Unit,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    val source = remember { MutableInteractionSource() }
    DropdownMenuItem(
        text = text,
        onClick = onClick,
        enabled = enabled,
        interactionSource = source,
        modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
            .liquidFinish(source, shape = RoundedCornerShape(10.dp), compactDepth = true),
    )
}
