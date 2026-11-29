package com.infoagent.ui.design

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp

/**
 * 统一卡片：surfaceContainer 层级 + 1dp 顶部渐变描边（不用 elevation，深色更稳）。
 * 需要点击时传 [onClick]，自动带按压缩放。
 */
@Composable
fun AppCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    containerColor: Color = Color.Transparent,
    shape: RoundedCornerShape = Radius.sheet,
    frosted: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val color = when {
        containerColor != Color.Transparent -> containerColor
        !frosted -> MaterialTheme.colorScheme.surfaceContainerLow
        dark -> Color.White.copy(alpha = 0.06f)
        else -> Color.White.copy(alpha = 0.72f)
    }
    val border = if (frosted) {
        BorderStroke(
            1.dp,
            if (dark) {
                Brush.verticalGradient(
                    listOf(Color.White.copy(alpha = 0.14f), Color.White.copy(alpha = 0.03f)),
                )
            } else {
                androidx.compose.ui.graphics.SolidColor(Color.Black.copy(alpha = 0.08f))
            },
        )
    } else {
        BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    }
    val clickModifier = if (onClick != null) {
        Modifier
            .pressScale(interaction)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
    } else {
        Modifier
    }
    Surface(
        modifier = modifier.then(clickModifier),
        color = containerColor,
        shape = shape,
        border = border,
    ) {
        Column(content = content)
    }
}
