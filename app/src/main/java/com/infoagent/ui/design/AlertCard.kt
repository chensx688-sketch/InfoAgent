package com.infoagent.ui.design

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * 告警玻璃卡：**左侧一条发光的竖条 + 高对比文字**。
 *
 * 上一版的错误是「用暗红底表示重要」——深色底上的暗红只比背景亮几级，
 * 人眼读出来是"装饰"而不是"要处理"。正确的做法是：
 * 1. 底板仍是深玻璃（中性深色），保证高级感；
 * 2. 重要度交给**一条 3dp 的高饱和竖条 + 它的外发光**，这一个元素就能把视线钉住；
 * 3. 标题纯白 SemiBold，副标题 深浅主题正文色——先让字读得清，再谈质感。
 */
@Composable
fun AlertGlassCard(
    title: String,
    subtitle: String?,
    tone: Color,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    GlassSurface(
        modifier = modifier.fillMaxWidth(),
        shape = Radius.card,
        strong = true,
        fillOverride = if (dark) MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.62f) else null,
        shadow = 18.dp,
    ) {
        Row(Modifier.height(IntrinsicSize.Min)) {
            // 发光竖条：3dp 实体 + 左右两侧的柔和光晕（用渐变模拟 blur）
            Box(
                Modifier
                    .width(3.dp)
                    .fillMaxHeight()
                    .padding(vertical = 12.dp)
                    .shadow(
                        elevation = 16.dp,
                        shape = Radius.pill,
                        clip = false,
                        ambientColor = tone.copy(alpha = 0.85f),
                        spotColor = tone.copy(alpha = 0.85f),
                    )
                    .clip(Radius.pill)
                    .background(
                        Brush.verticalGradient(
                            listOf(tone.copy(alpha = 0.55f), tone, tone.copy(alpha = 0.55f)),
                        ),
                    ),
            )
            Column(
                Modifier
                    .weight(1f)
                    .padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 12.dp),
            ) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                subtitle?.let {
                    Spacer(Modifier.height(3.dp))
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(10.dp))
                content()
            }
        }
    }
}

