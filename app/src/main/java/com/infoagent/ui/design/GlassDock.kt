package com.infoagent.ui.design

import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.snap
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.draw.shadow
import kotlin.math.abs
import kotlin.math.roundToInt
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
import androidx.compose.ui.platform.testTag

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
    if (items.isEmpty()) return
    val colors = MaterialTheme.colorScheme
    val dark = colors.background.luminance() < 0.5f
    val selected = items.indexOfFirst { currentRoute.substringBefore('?') == it.route }.coerceAtLeast(0)
    var touch by remember { mutableStateOf<Float?>(null) }
    val choose by rememberUpdatedState(onSelect)
    val reduceMotion = rememberReduceMotion()
    val index = touch?.roundToInt() ?: selected
    val settledPosition by animateFloatAsState(
        targetValue = touch ?: selected.toFloat(),
        animationSpec = if (touch != null || reduceMotion) snap() else spring(dampingRatio = 0.64f, stiffness = 460f),
        label = "lensPosition",
    )
    // Read the finger's actual position while dragging; a spring here lags behind fast gestures.
    // The spring only returns the released lens to its tab.
    val position = touch ?: settledPosition
    val pressure by animateFloatAsState(
        targetValue = if (touch == null || reduceMotion) 0f else 1f,
        animationSpec = if (reduceMotion) snap() else spring(dampingRatio = 0.72f, stiffness = 700f),
        label = "lensPressure",
    )
    val edge = Brush.linearGradient(listOf(Color.White.copy(alpha = if (dark) 0.46f else 0.95f),
        Color.White.copy(alpha = 0.09f), colors.onSurface.copy(alpha = 0.12f), Color.White.copy(alpha = 0.44f)))
    Box(modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center) {
        BoxWithConstraints(Modifier.widthIn(max = 440.dp).fillMaxWidth().height(64.dp)
            .testTag("liquid-dock")
            .pointerInput(items) {
                val count = items.size
                val sideInset = 4.dp.toPx()
                val cancelMargin = 8.dp.toPx()
                fun at(x: Float): Float {
                    val innerWidth = (size.width - 2 * sideInset).coerceAtLeast(1f)
                    return ((x - sideInset) / innerWidth * count - 0.5f).coerceIn(0f, (count - 1).toFloat())
                }
                try {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        touch = at(down.position.x)
                        var dragged = false
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val point = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (event.changes.size > 1 || point.isConsumed) break
                            val dx = abs(point.position.x - down.position.x)
                            val dy = abs(point.position.y - down.position.y)
                            if (!dragged && dy > viewConfiguration.touchSlop && dy > dx) break
                            if (dx > viewConfiguration.touchSlop) dragged = true
                            touch = at(point.position.x)
                            if (dragged) point.consume()
                            if (!point.pressed) {
                                if (dragged && point.position.y in -cancelMargin..(size.height + cancelMargin)) {
                                    choose(items[at(point.position.x).roundToInt()])
                                }
                                break
                            }
                        }
                        touch = null
                    }
                } finally {
                    touch = null
                }
            }) {
            val segment = (maxWidth - 8.dp) / items.size
            Box(Modifier.matchParentSize().graphicsLayer {
                scaleX = 1f + 0.04f * pressure
                scaleY = 1f + 0.08f * pressure
                translationX = (position - items.lastIndex * 0.5f) * 4.dp.toPx() * pressure
            }.shadow(10.dp, Radius.pill).clip(Radius.pill)) {
                Sample(Modifier.matchParentSize(), backdrop, lens = false)
                Box(Modifier.matchParentSize().background(
                    (if (dark) Color(0xFF1B1B1F) else Color.White).copy(alpha = if (backdrop == null) 0.94f else if (dark) 0.24f else 0.33f))
                    .border(0.8.dp, edge, Radius.pill))
            }
            Box(Modifier.align(Alignment.CenterStart).offset(x = 4.dp + segment * position.coerceIn(0f, items.lastIndex.toFloat()))
                .width(segment).height(56.dp)
                .graphicsLayer { scaleX = 1f + 0.36f * pressure; scaleY = 1f + 0.34f * pressure }
                .clip(Radius.pill)) {
                if (pressure > 0.01f) Sample(Modifier.matchParentSize().graphicsLayer { alpha = pressure.coerceIn(0f, 1f) * 0.94f },
                    backdrop, lens = true)
                val tint = if (dark) Color.White else Color.Black
                Box(Modifier.matchParentSize().background(Brush.verticalGradient(listOf(
                    tint.copy(alpha = if (dark) 0.14f else 0.08f), tint.copy(alpha = if (dark) 0.05f else 0.035f)))))
                Box(Modifier.matchParentSize().graphicsLayer { alpha = pressure.coerceIn(0f, 1f) }
                    .border(1.5.dp, edge, Radius.pill))
            }
            Row(Modifier.fillMaxSize().padding(4.dp).selectableGroup()) {
                items.forEachIndexed { i, item ->
                    val active = index == i
                    val tint by animateColorAsState(if (active) colors.primary else colors.onSurfaceVariant,
                        animationSpec = Motion.color, label = "tabColor")
                    val icon = if (!active) item.icon else when (item.route) {
                        "today" -> Icons.Filled.Home
                        "messages" -> Icons.Filled.ChatBubble
                        "agent" -> Icons.Filled.AutoAwesome
                        else -> item.icon
                    }
                    Column(Modifier.weight(1f).fillMaxHeight().clip(Radius.pill)
                        .selectable(i == selected, role = Role.Tab, onClick = { choose(item) }),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center) {
                        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(24.dp))
                        Text(item.label, color = tint, style = MaterialTheme.typography.labelSmall,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@Composable
private fun Sample(modifier: Modifier, backdrop: DockBackdrop?, lens: Boolean) {
    if (backdrop == null) return
    var origin by remember { mutableStateOf(Offset.Zero) }
    val effect = if (lens && Build.VERSION.SDK_INT >= 33) refraction() else Modifier
    Box(modifier.onGloballyPositioned { origin = it.positionInRoot() }
        .then(effect).blur(if (lens) 0.35.dp else 3.dp)
        .background(MaterialTheme.colorScheme.background).drawBehind {
            val delta = backdrop.origin - origin
            translate(delta.x, delta.y) { drawLayer(backdrop.layer) }
        })
}

// 仅对按住的区域采样。图标和文字在上层绘制，不参与折射。
@RequiresApi(33)
@Composable
private fun refraction(): Modifier {
    val shader = remember { runCatching { android.graphics.RuntimeShader(LENS) }.getOrNull() } ?: return Modifier
    return Modifier.graphicsLayer {
        if (size.width > 0 && size.height > 0) {
            shader.setFloatUniform("bounds", size.width, size.height)
            renderEffect = android.graphics.RenderEffect.createRuntimeShaderEffect(shader, "scene").asComposeRenderEffect()
        }
    }
}

private const val LENS = """
uniform shader scene;
uniform float2 bounds;
half4 main(float2 p) {
    float2 c = bounds * 0.5;
    float2 q = p - c;
    float r = min(c.x,c.y);
    float2 v = q - clamp(q, r - c, c - r);
    float d = length(v) / r;
    float rim = smoothstep(0.58, 1.0, d);
    float2 uv = c + q * 0.91 - v * rim * 0.36;
    float2 shift = v * rim * 0.058;
    half3 col = half3(scene.eval(uv+shift).r, scene.eval(uv).g, scene.eval(uv-shift).b);
    float sheen = smoothstep(0.9, 1.0, d) * (0.12 + 0.18 * abs((v.x - v.y) / r));
    return half4(mix(col, half3(1.0), half(sheen)), 1.0);
}
"""

@Composable
fun StatusDot(color: Color, size: androidx.compose.ui.unit.Dp = 6.dp, modifier: Modifier = Modifier) {
    Box(modifier.size(size).background(color, Radius.pill))
}
