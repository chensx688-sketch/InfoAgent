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

/**
 * 统一卡片 = 一块低强度玻璃。
 *
 * 与 [GlassSurface] 的分工：卡片**不投影**——一屏里十几个卡片都带阴影会糊成一片，
 * 靠 5% 白底 + 发丝描边 + 顶部内高光分层就够；只有真正悬浮的东西（底部坞、
 * 弹层、顶部警告胶囊）才加阴影。
 */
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
    GlassSurface(
        modifier = modifier.then(clickModifier),
        shape = shape,
        strong = frosted,
        fillOverride = containerColor.takeIf { it != Color.Transparent },
    ) {
        Column(content = content)
    }
}