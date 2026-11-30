package com.infoagent.ui.design

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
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
/**
 * 带色彩倾向的玻璃胶囊（`bg-blue-500/15` 那种）。
 *
 * 为什么不是灰按钮：深灰底上的灰按钮看起来就是「禁用」——它和背景只差 4 级亮度，
 * 人眼会判定为不可点。给它 15% 的色相温度 + 白色内高光 + 白 12% 描边，
 * 立刻从"死"变成"实体按键"，而且文字用亮色保证可读。
 */
@Composable
fun TintedPill(
    text: String,
    modifier: Modifier = Modifier,
    tint: Color = MaterialTheme.colorScheme.primary,
    glow: Boolean = false,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    var m = modifier.pressScale(interaction)
    if (glow) {
        // 彩色外发光：让按钮"微微发亮"，这是"想点"的关键
        m = m.shadow(
            elevation = 14.dp,
            shape = Radius.pill,
            clip = false,
            ambientColor = tint.copy(alpha = 0.55f),
            spotColor = tint.copy(alpha = 0.55f),
        )
    }
    Box(
        modifier = m
            .clip(Radius.pill)
            .background(
                Brush.verticalGradient(
                    listOf(tint.copy(alpha = 0.30f), tint.copy(alpha = 0.14f)),
                ),
            )
            .border(
                BorderStroke(1.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.22f), Color.White.copy(alpha = 0.08f)))),
                Radius.pill,
            )
            .drawWithContent {
                drawContent()
                // 顶部 1px 内高光：和玻璃面板同一套语言
                drawRect(
                    brush = Brush.horizontalGradient(
                        listOf(Color.Transparent, Color.White.copy(alpha = 0.22f), Color.Transparent),
                    ),
                    size = Size(size.width, 1f),
                )
            }
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text,
                // 文字必须是亮的：彩色玻璃底下用灰字等于自废可读性
                color = MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}
/**
 * 实心高亮主操作（告警卡里的「去开启」）。
 *
 * 与 [PrimaryPill] 的区别：它带颜色和光晕，因为它出现在"必须立刻处理"的场景里；
 * [PrimaryPill] 用近白是为了不跟内容抢戏。两者不混用。
 */
@Composable
fun GlowActionPill(
    text: String,
    color: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .pressScale(interaction)
            .shadow(
                elevation = 16.dp,
                shape = Radius.pill,
                clip = false,
                ambientColor = color.copy(alpha = 0.60f),
                spotColor = color.copy(alpha = 0.60f),
            )
            .clip(Radius.pill)
            .background(
                Brush.verticalGradient(
                    listOf(color.copy(alpha = 0.96f), color.copy(alpha = 0.82f)),
                ),
            )
            .border(1.dp, Color.White.copy(alpha = 0.28f), Radius.pill)
            .drawWithContent {
                drawContent()
                drawRect(
                    brush = Brush.horizontalGradient(
                        listOf(Color.Transparent, Color.White.copy(alpha = 0.30f), Color.Transparent),
                    ),
                    size = Size(size.width, 1f),
                )
            }
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            color = Color.White,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
        )
    }
}