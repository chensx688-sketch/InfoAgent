package com.infoagent.ui.design

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * 主操作：高对比度的实心药丸。
 *
 * 深色底上「最高对比」不是蓝色，是近白色底 + 近黑色字——它一眼就是主操作，
 * 又不会把界面染成一片 AI 蓝。
 */
@Composable
fun PrimaryPill(
    text: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val bg = if (dark) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface
    val fg = if (dark) MaterialTheme.colorScheme.background else MaterialTheme.colorScheme.surface
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .pressScale(interaction)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .background(bg, Radius.pill)
            .padding(horizontal = 20.dp, vertical = 11.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            color = fg,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Medium,
        )
    }
}

/**
 * 次操作 / 幽灵按钮：玻璃描边、无填充。
 *
 * 之前这里是一个巨大的亮蓝实心按钮——把「粘贴导入」这种低频操作做得比正文还抢眼，
 * 就是视觉层级颠倒的典型。幽灵按钮的视觉权重刚好低于主操作一级。
 */
@Composable
fun GhostPill(
    text: String,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(horizontal = 16.dp, vertical = 9.dp),
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    GlassPill(
        modifier = modifier
            .pressScale(interaction)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(contentPadding),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelLarge,
            )
        }
    }
}

/** 极小的行内文字按钮（警告条右侧那种），不占背景、不抢视线 */
@Composable
fun InlineAction(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .pressScale(interaction)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        Text(text, color = color, style = MaterialTheme.typography.labelMedium)
    }
}

/** 1dp 分隔线：深色界面里靠它分块，比投影便宜也干净 */
@Composable
fun HairlineDivider(modifier: Modifier = Modifier, shape: RoundedCornerShape = Radius.pill) {
    Box(
        modifier = modifier
            .background(MaterialTheme.colorScheme.outlineVariant, shape),
    )
}

