package com.infoagent.ui.design

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp

/** 底部坞的一项：图标 + 文字，选中态走「玻璃内发光」而不是实心块 */
data class DockItem(
    val route: String,
    val label: String,
    val icon: ImageVector,
)

/** 坞的固定高度（含外边距），内容区留白按它算，最后一条消息不会被玻璃挡住 */
val DockHeight = 40.dp + 8.dp * 2 + 6.dp + 10.dp

/**
 * 悬浮玻璃坞（Floating Glass Dock）。
 *
 * 与 Material 默认 `NavigationBar` 的区别，也是它能"高级"起来的全部原因：
 * 1. **不贴边**：左右 16dp、离底 10dp——它是一块独立漂浮的玻璃板，不是屏幕的一条边；
 * 2. **选中态是内发光**：淡强调色底 + 顶部内高光 + 强调色图标文字，不用实心色块（实心会让坞变重）；
 * 3. **层级**：整块坞带 28dp 大阴影，是页面里最高的那一层；
 * 4. 高度恒定：选中项不改变尺寸，切 Tab 时坞不会跳一下。
 */
@Composable
fun FloatingGlassDock(
    items: List<DockItem>,
    currentRoute: String,
    onSelect: (DockItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 10.dp),
    ) {
        GlassSurface(
            modifier = Modifier.fillMaxWidth(),
            shape = Radius.dock,
            strong = true,
            shadow = 28.dp,
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                items.forEach { item ->
                    DockTab(
                        item = item,
                        selected = currentRoute.startsWith(item.route),
                        onClick = { onSelect(item) },
                    )
                }
            }
        }
    }
}

@Composable
private fun DockTab(item: DockItem, selected: Boolean, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val accent = MaterialTheme.colorScheme.primary
    // 未选中必须是 slate-400 级(#9CA9BD)：再暗就"看不清"，等于告诉用户这个 Tab 不可用
    val idle = MaterialTheme.colorScheme.onSurfaceVariant
    val active = MaterialTheme.colorScheme.onSurface
    val tint by animateColorAsState(
        targetValue = if (selected) active else idle,
        animationSpec = Motion.color,
        label = "dockTint",
    )
    val iconScale by animateFloatAsState(
        targetValue = if (selected) 1f else 0.94f,
        animationSpec = Motion.press(),
        label = "dockScale",
    )
    val pillFill: Modifier = if (selected) {
        Modifier.background(
            Brush.verticalGradient(
                listOf(accent.copy(alpha = 0.15f), accent.copy(alpha = 0.05f)),
            ),
            Radius.pill,
        )
    } else {
        Modifier
    }
    Column(
        modifier = Modifier
            .clip(Radius.pill)
            .pressScale(interaction)
            .then(pillFill)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .height(40.dp)
            .padding(horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            item.icon,
            contentDescription = item.label,
            tint = tint,
            modifier = Modifier.size(20.dp).scale(iconScale),
        )
        Spacer(Modifier.height(2.dp))
        Text(
            item.label,
            color = tint,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = if (selected) androidx.compose.ui.text.font.FontWeight.Medium else androidx.compose.ui.text.font.FontWeight.Normal,
        )
    }
}

/** 状态色小圆点：采集状态、连接状态都用它，比图标轻 */
@Composable
fun StatusDot(color: Color, size: androidx.compose.ui.unit.Dp = 6.dp, modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(size)
            .background(color, Radius.pill),
    )
}
