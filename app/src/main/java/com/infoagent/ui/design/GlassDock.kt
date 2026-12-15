package com.infoagent.ui.design

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

data class DockItem(val route: String, val label: String, val icon: ImageVector)

val LocalDockInset = compositionLocalOf { 0.dp }

/** 只记录内容，不把浮层自身画进取样图层。 */
class DockBackdrop(val layer: GraphicsLayer) {
    var origin by mutableStateOf(Offset.Zero)
}

fun Modifier.recordBackdrop(backdrop: DockBackdrop?): Modifier {
    if (backdrop == null) return this
    return onGloballyPositioned { backdrop.origin = it.positionInRoot() }.drawWithContent {
        backdrop.layer.record { this@drawWithContent.drawContent() }
        drawLayer(backdrop.layer)
    }
}

@Composable
fun FloatingGlassDock(
    items: List<DockItem>,
    currentRoute: String,
    onSelect: (DockItem) -> Unit,
    modifier: Modifier = Modifier,
    backdrop: DockBackdrop? = null,
) {
    val colors = MaterialTheme.colorScheme
    var origin by remember { mutableStateOf(Offset.Zero) }
    Box(modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 24.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center) {
        Box(Modifier.widthIn(max = 440.dp).fillMaxWidth().onGloballyPositioned { origin = it.positionInRoot() }) {
            // 取样层含透明区域，先铺底再模糊，避免背后的字从缝隙中直接透出。
            Box(Modifier.matchParentSize().clip(Radius.dock)
                .background(colors.background.copy(alpha = if (backdrop == null) 0.85f else 1f)))
            if (backdrop != null) {
                // 模糊只作用于导航条背后的一小块。图标和文字单独绘制，始终清晰。
                Box(Modifier.matchParentSize().clip(Radius.dock).blur(13.dp).drawBehind {
                    val delta = backdrop.origin - origin
                    translate(delta.x, delta.y) { drawLayer(backdrop.layer) }
                })
            }
            GlassSurface(
                modifier = Modifier.fillMaxWidth(),
                shape = Radius.dock, strong = true, shadow = 10.dp, borderTopAlpha = 0.32f,
            ) {
                Row(Modifier.fillMaxWidth().padding(5.dp).selectableGroup()) {
                    items.forEach { item ->
                        val selected = currentRoute.substringBefore('?') == item.route
                        val tint by animateColorAsState(
                            if (selected) colors.primary else colors.onSurfaceVariant,
                            animationSpec = Motion.color, label = "tabColor",
                        )
                        val fill by animateColorAsState(
                            if (selected) colors.primary.copy(alpha = 0.13f) else Color.Transparent,
                            animationSpec = Motion.color, label = "tabSelection",
                        )
                        Column(
                            Modifier.weight(1f).clip(Radius.pill).background(fill)
                                .selectable(selected, role = Role.Tab, onClick = { onSelect(item) })
                                .heightIn(min = 54.dp).padding(vertical = 4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Icon(item.icon, contentDescription = null, tint = tint, modifier = Modifier.size(23.dp))
                            Text(item.label, color = tint, style = MaterialTheme.typography.labelSmall,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun StatusDot(color: Color, size: androidx.compose.ui.unit.Dp = 6.dp, modifier: Modifier = Modifier) {
    Box(modifier.size(size).background(color, Radius.pill))
}
