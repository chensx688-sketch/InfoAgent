package com.infoagent.ui.design

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 玻璃面板：本项目唯一的「玻璃」实现。
 *
 * 组成只有四层，缺一层就会显得脏或者塑料：
 * 1. 半透明底（白 5%~9%，深色底上才有「透」的感觉）；
 * 2. 上亮下暗的 1dp 发丝描边（光从上方来）；
 * 3. 顶部 1px 内高光（对应 CSS 的 `inset 0 1px 0 rgba(255,255,255,.1)`）；
 * 4. 需要「浮起来」时才加投影——一屏里最多两个元素有投影，多了就变糊。
 */
@Composable
fun GlassSurface(
    modifier: Modifier = Modifier,
    shape: Shape = Radius.card,
    strong: Boolean = false,
    shadow: Dp = 0.dp,
    borderTopAlpha: Float = Glass.BORDER_TOP,
    /** 语义底色（错误条等）：传了就不走玻璃底色，只保留描边与内高光 */
    fillOverride: Color? = null,
    onClick: (() -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val fill = when {
        fillOverride != null -> androidx.compose.ui.graphics.SolidColor(fillOverride)
        !dark -> Brush.verticalGradient(
            listOf(Color.White.copy(alpha = 0.90f), Color.White.copy(alpha = 0.72f)),
        )
        strong -> Brush.verticalGradient(
            listOf(Color.White.copy(alpha = Glass.FILL_STRONG), Color.White.copy(alpha = Glass.FILL)),
        )
        else -> Brush.verticalGradient(
            listOf(Color.White.copy(alpha = Glass.FILL), Color.White.copy(alpha = Glass.FILL * 0.6f)),
        )
    }
    val borderBrush = Brush.verticalGradient(
        listOf(
            Color.White.copy(alpha = if (dark) borderTopAlpha else 0.9f),
            Color.White.copy(alpha = if (dark) Glass.BORDER_BOTTOM else 0.5f),
            Color.Black.copy(alpha = if (dark) 0f else 0.06f),
        ),
    )
    val interaction = remember { MutableInteractionSource() }
    var m = modifier
    if (shadow > 0.dp) {
        m = m.shadow(
            elevation = shadow,
            shape = shape,
            clip = false,
            ambientColor = Color.Black.copy(alpha = Glass.SHADOW_ALPHA),
            spotColor = Color.Black.copy(alpha = Glass.SHADOW_ALPHA),
        )
    }
    if (onClick != null) {
        m = m
            .pressScale(interaction)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
    }
    Box(
        modifier = m
            .clip(shape)
            .border(BorderStroke(1.dp, borderBrush), shape)
            .drawWithContent {
                drawContent()
                // 顶部 1px 内高光：玻璃「有厚度」的关键，,没有它就是一坨灰色方块
                drawRect(
                    brush = Brush.horizontalGradient(
                        listOf(
                            Color.White.copy(alpha = 0f),
                            Color.White.copy(alpha = if (dark) Glass.INNER_HIGHLIGHT else 0.7f),
                            Color.White.copy(alpha = 0f),
                        ),
                    ),
                    topLeft = Offset.Zero,
                    size = Size(size.width, 1f),
                )
            },
    ) {
        // 底色单独一层放在内容下面，内容不需要再管背景
        Box(Modifier.matchParentSize().background(fill))
        content()
    }
}


/** 玻璃胶囊：状态条、筛选项、二次操作按钮都用它，保证「同一层」的东西长一样 */
@Composable
fun GlassPill(
    modifier: Modifier = Modifier,
    strong: Boolean = false,
    onClick: (() -> Unit)? = null,
    shape: RoundedCornerShape = Radius.pill,
    content: @Composable BoxScope.() -> Unit,
) = GlassSurface(
    modifier = modifier,
    shape = shape,
    strong = strong,
    borderTopAlpha = Glass.BORDER_TOP,
    onClick = onClick,
    content = content,
)