package com.infoagent.ui.design

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** 骨架屏：几条灰条 + 呼吸，用于“生成中”，避免生成卡与按钮语义重复 */
@Composable
fun AppSkeleton(
    modifier: Modifier = Modifier,
    lines: Int = 3,
    label: String? = null,
) {
    val transition = rememberInfiniteTransition(label = "skeleton")
    val alpha by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 0.7f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
        label = "skeletonAlpha",
    )
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = Radius.card,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(Space.md)) {
            if (label != null) {
                Text(
                    label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(Space.sm))
            }
            repeat(lines) { index ->
                Box(
                    Modifier
                        .fillMaxWidth(if (index == lines - 1) 0.6f else 1f)
                        .height(10.dp)
                        .alpha(alpha)
                        .background(
                            color = Color.White.copy(alpha = 0.10f),
                            shape = RoundedCornerShape(6),
                        ),
                )
                if (index != lines - 1) Spacer(Modifier.height(Space.sm))
            }
        }
    }
}