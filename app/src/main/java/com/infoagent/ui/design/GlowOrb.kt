package com.infoagent.ui.design

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 悬浮玻璃球：空状态的主视觉。
 *
 * 为什么不用图标：一个扁平剪贴板图标是最典型的「程序员工地」——
 * 而这个应用的核心是「把散落的消息收拢」，一颗安静发光的球体比图标更贴近这个意思，
 * 又不会像插画那样喧宾夺主。
 *
 * 明暗关系（这是它看起来像 3D 的全部原因）：
 * - 外层辉光：强调色 18% → 透明，半径 1.9 倍；
 * - 球体：高光偏左上（光从哪里来）+ 底部反光（环境光）双径向渐变；
 * - 镜面高光：左上一小块白色椭圆，Alpha 随呼吸轻微变化；
 * - 底部接触阴影：一条压扁的黑色椭圆，把它"放"在平面上。
 */
@Composable
fun GlowOrb(
    modifier: Modifier = Modifier,
    size: Dp = 96.dp,
    accent: Color = MaterialTheme.colorScheme.primary,
    breathe: Boolean = true,
) {
    // breathe=false 时连无限动画都不创建：空状态一进去就静止，也省掉一个每帧重构
    val intensity = if (breathe) {
        val transition = rememberInfiniteTransition(label = "orb")
        val pulse by transition.animateFloat(
            initialValue = 0.86f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(3200, easing = androidx.compose.animation.core.FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "orbPulse",
        )
        pulse
    } else {
        1f
    }

    Canvas(modifier.size(size)) {
        val s = this.size.minDimension
        val center = Offset(this.size.width / 2f, this.size.height / 2f)
        drawOrb(
            center = center,
            diameter = s * 0.62f,
            accent = accent,
            glowAlpha = 0.16f * intensity,
            specularAlpha = 0.55f * intensity,
        )
    }
}

private fun DrawScope.drawOrb(
    center: Offset,
    diameter: Float,
    accent: Color,
    glowAlpha: Float,
    specularAlpha: Float,
) {
    val radius = diameter / 2f

    // 1) 外层辉光
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(accent.copy(alpha = glowAlpha), Color.Transparent),
            center = center,
            radius = radius * 1.9f,
        ),
        radius = radius * 1.9f,
        center = center,
    )

    // 2) 球体：左上高光 + 右下环境反光
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(
                Color.White.copy(alpha = 0.85f),
                accent.copy(alpha = 0.75f),
                accent.copy(alpha = 0.35f),
                Color(0xFF0A0E16),
            ),
            center = Offset(center.x - radius * 0.38f, center.y - radius * 0.42f),
            radius = radius * 2.05f,
        ),
        radius = radius,
        center = center,
    )

    // 3) 底部反光（玻璃球"通透"的那一层）
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(accent.copy(alpha = 0.45f), Color.Transparent),
            center = Offset(center.x + radius * 0.25f, center.y + radius * 0.72f),
            radius = radius * 0.95f,
        ),
        radius = radius * 0.95f,
        center = Offset(center.x + radius * 0.25f, center.y + radius * 0.72f),
    )

    // 4) 镜面高光
    rotate(degrees = -24f, pivot = center) {
        drawOval(
            brush = Brush.radialGradient(
                colors = listOf(Color.White.copy(alpha = specularAlpha), Color.Transparent),
                center = Offset(center.x - radius * 0.30f, center.y - radius * 0.46f),
                radius = radius * 0.55f,
            ),
            topLeft = Offset(center.x - radius * 0.52f, center.y - radius * 0.58f),
            size = Size(radius * 0.62f, radius * 0.34f),
        )
    }

    // 4.5) 底部同色倒影（约 30px 高、大范围散开）：球是"浮"在空间里的，
    // 没有这层它就是贴在屏幕上的贴纸；有它才有"下方还有空间"的纵深
    drawOval(
        brush = Brush.radialGradient(
            colors = listOf(accent.copy(alpha = 0.38f), accent.copy(alpha = 0.12f), Color.Transparent),
            center = Offset(center.x, center.y + radius * 0.92f),
            radius = radius * 0.95f,
        ),
        topLeft = Offset(center.x - radius * 1.05f, center.y + radius * 0.72f),
        size = Size(radius * 2.10f, radius * 0.62f),
    )

    // 5) 接触阴影：压扁的黑椭圆，让球有落点而不是飘着
    drawOval(
        brush = Brush.radialGradient(
            colors = listOf(Color.Black.copy(alpha = 0.42f), Color.Transparent),
            center = Offset(center.x, center.y + radius * 1.12f),
            radius = radius * 0.9f,
        ),
        topLeft = Offset(center.x - radius * 0.72f, center.y + radius * 0.98f),
        size = Size(radius * 1.44f, radius * 0.30f),
    )
}