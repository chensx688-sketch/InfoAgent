package com.infoagent.ui.design

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color

/** 列表和正文使用稳定的阅读底色。 */
@Composable
fun AppCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    containerColor: Color = Color.Transparent,
    shape: RoundedCornerShape = Radius.card,
    frosted: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val clickModifier = if (onClick != null) {
        Modifier
            .pressScale(interaction)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
    } else {
        Modifier
    }
    androidx.compose.material3.Surface(
        modifier = modifier.then(clickModifier),
        shape = shape,
        color = containerColor.takeIf { it != Color.Transparent }
            ?: androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = if (frosted) 0.96f else 1f),
        contentColor = androidx.compose.material3.MaterialTheme.colorScheme.onSurface,
    ) {
        Column(content = content)
    }
}
