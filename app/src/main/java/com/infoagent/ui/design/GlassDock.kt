package com.infoagent.ui.design

import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ChatBubble
import androidx.compose.material.icons.filled.Home
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.roundToInt

data class DockItem(val route: String, val label: String, val icon: ImageVector)

val LocalDockInset = compositionLocalOf { 0.dp }

/** Record the live scrolling page only, not the dock, to avoid feedback. */
class DockBackdrop(val layer: GraphicsLayer) {
    internal var coordinates by mutableStateOf<LayoutCoordinates?>(null)
}

fun Modifier.recordBackdrop(backdrop: DockBackdrop?): Modifier {
    if (backdrop == null) return this
    return onGloballyPositioned { backdrop.coordinates = it }.drawWithContent {
        val layer = backdrop.layer
        if (!canUseDockLayer(size.width, size.height, layer.isReleased)) {
            drawContent()
            return@drawWithContent
        }
        layer.record { this@drawWithContent.drawContent() }
        drawLayer(layer)
    }
}

internal enum class DockOptics { Translucent, Registered, Refracted }

internal fun dockOptics(sdk: Int, hasBackdrop: Boolean): DockOptics = when {
    !hasBackdrop || sdk < 31 -> DockOptics.Translucent
    sdk < 33 -> DockOptics.Registered
    else -> DockOptics.Refracted
}

internal fun dockLensPosition(x: Float, width: Float, horizontalInset: Float, itemCount: Int): Float =
    (((x - horizontalInset) / (width - 2 * horizontalInset).coerceAtLeast(1f)) * itemCount - 0.5f)
        .coerceIn(0f, (itemCount - 1).coerceAtLeast(0).toFloat())

/** Fixed under the foreground mark, not under the moving refractive viewport. */
internal object DockDarkInk {
    val selected = Color(0xFFDDC8B7)
    val resting = Color(0xFFDDD9D5)
    val backing = Color(0xFF080807)
    val radiusX = 28.dp
    val radiusY = 23.dp
    val downwardBias = 3.dp
    const val core = 0.48f
    const val coreAlpha = 0.72f

    fun stops() = arrayOf(
        0f to backing.copy(alpha = coreAlpha),
        core to backing.copy(alpha = coreAlpha),
        0.75f to backing.copy(alpha = 0.36f),
        1f to backing.copy(alpha = 0f),
    )
}

// A fixed tab backing during a gesture reads as a second, stationary lens. Keep
// the rail's existing contrast and use ink contrast at the glyph while moving.
private const val REST_PRESSURE = 0.025f

internal fun dockLensAtRest(fingerDown: Boolean, pressure: Float, position: Float, selected: Int): Boolean =
    !fingerDown && pressure <= REST_PRESSURE && abs(position - selected) <= 0.01f

private fun Modifier.darkDockInkBacking() = drawWithCache {
    val radiusX = DockDarkInk.radiusX.toPx().coerceAtMost(size.width / 2)
    val radiusY = DockDarkInk.radiusY.toPx().coerceAtMost(size.height / 2)
    if (radiusX <= 0f || radiusY <= 0f) {
        onDrawBehind {}
    } else {
        val mark = Offset(size.width * 0.5f, size.height * 0.5f + DockDarkInk.downwardBias.toPx())
        val brush = Brush.radialGradient(*DockDarkInk.stops(), center = mark, radius = radiusX)
        onDrawBehind {
            scale(scaleX = 1f, scaleY = radiusY / radiusX, pivot = mark) {
                drawCircle(brush, radius = radiusX, center = mark)
            }
        }
    }
}

@Composable
fun FloatingGlassDock(
    items: List<DockItem>,
    currentRoute: String,
    onSelect: (DockItem) -> Unit,
    modifier: Modifier = Modifier,
    backdrop: DockBackdrop? = null,
    onTabPreview: (DockTabPreview?) -> Unit = {},
    compactSegment: Boolean = false,
) {
    if (items.isEmpty()) return
    val colors = MaterialTheme.colorScheme
    val dark = colors.background.luminance() < 0.5f
    val selected = items.indexOfFirst { currentRoute.substringBefore('?') == it.route }.coerceAtLeast(0)
    var touch by remember { mutableStateOf<Float?>(null) }
    val choose by rememberUpdatedState(onSelect)
    val previewCallback by rememberUpdatedState(onTabPreview)
    val currentSelection by rememberUpdatedState(selected)
    val reduceMotion = rememberReduceMotion()
    val frost = resolvedDockFrost(reduceMotion)
    val usesLocalRail = frost != DockFrostMode.Existing
    val followsFinger = !reduceMotion || usesLocalRail
    val allowsBounce = frost == DockFrostMode.Local
    var acceptedRelease by remember { mutableIntStateOf(0) }
    val pulse = rememberFrostPulse(allowsBounce, acceptedRelease, touch != null)
    val bounceAllowed by rememberUpdatedState(allowsBounce)
    fun select(item: DockItem) {
        if (bounceAllowed) acceptedRelease++
        choose(item)
    }
    val index = touch?.roundToInt() ?: selected
    val settledPosition = rememberDirectDragPosition(
        committed = selected.toFloat(),
        preview = touch,
        animated = !reduceMotion,
        settle = if (usesLocalRail) spring(dampingRatio = 1f, stiffness = 900f)
            else spring(dampingRatio = 0.78f, stiffness = 500f),
    )
    val position = (if (followsFinger) touch ?: settledPosition else settledPosition)
        .coerceIn(0f, items.lastIndex.toFloat())
    val renderPositionState = rememberUpdatedState(position)
    val renderedPosition by renderPositionState
    val pressureState = animateFloatAsState(
        targetValue = if (touch == null || reduceMotion) 0f else 1f,
        animationSpec = when {
            reduceMotion || frost == DockFrostMode.Lightweight -> snap()
            usesLocalRail -> spring(dampingRatio = 1f, stiffness = 1100f)
            else -> spring(dampingRatio = 0.74f, stiffness = 765f)
        },
        label = "glassLensPressure",
    )
    // The local rail already reads press/release in its draw phase. Do not read
    // the per-frame press value here and recompose the entire hit/label row.
    // The registered legacy viewport still needs its value for layout.
    val pressure = if (usesLocalRail) 0f else pressureState.value.coerceIn(0f, 1f)
    val lensAtRest = dockLensAtRest(touch != null, pressure, position, selected)
    val localPressureAtRest by remember(pressureState) {
        derivedStateOf { pressureState.value <= REST_PRESSURE }
    }
    val showRestingInk = !usesLocalRail && dark && !compactSegment && lensAtRest
    val captionInk = if (!usesLocalRail && dark && !compactSegment && !showRestingInk) {
        MaterialTheme.typography.labelSmall.copy(shadow = Shadow(
            color = DockDarkInk.backing, offset = Offset.Zero,
            blurRadius = with(LocalDensity.current) { 1.5.dp.toPx() },
        ))
    } else MaterialTheme.typography.labelSmall
    val themeBase = colors.background
    val railHeight = if (compactSegment) 56.dp else 64.dp
    val railTag = if (compactSegment) "brief-memory-switch" else "liquid-dock"
    val optics = dockOptics(Build.VERSION.SDK_INT, backdrop != null)
    val shellRim = remember(dark) {
        Brush.linearGradient(listOf(
            if (dark) Color(0x42FFFFFF) else Color.White.copy(alpha = 0.82f),
            if (dark) Color(0x20FFFFFF) else Color(0x19171717),
            if (dark) Color(0x15FFFFFF) else Color(0x20171717),
            if (dark) Color(0x31FFFFFF) else Color.White.copy(alpha = 0.70f),
        ))
    }
    val clearShell = remember(dark) { Brush.verticalGradient(
        0f to Color.White.copy(alpha = if (dark) 0.045f else 0.17f),
        0.26f to Color.Transparent,
        0.76f to Color.Transparent,
        1f to Color.Black.copy(alpha = if (dark) 0.10f else 0.025f),
    ) }
    Box(
        modifier.fillMaxWidth().then(if (compactSegment) Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
            else Modifier.navigationBarsPadding().padding(horizontal = 20.dp, vertical = 12.dp)),
        contentAlignment = Alignment.Center,
    ) {
        BoxWithConstraints(
            Modifier.widthIn(max = 440.dp).fillMaxWidth().height(railHeight)
                .testTag(railTag)
                .pointerInput(items, reduceMotion, frost) {
                    val inset = 4.dp.toPx()
                    val cancelMargin = 8.dp.toPx()
                    var lastPreview: DockTabPreview? = null
                    fun publish(value: DockTabPreview?) {
                        if (value != lastPreview) {
                            lastPreview = value
                            previewCallback(value)
                        }
                    }
                    try {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                            val pressedFrom = renderedPosition
                            if (followsFinger) touch = pressedFrom
                            val drag = DockDragSession(
                                size.width.toFloat(), size.height.toFloat(), inset, items.size, currentSelection,
                                down.position.x, down.position.y, viewConfiguration.touchSlop, cancelMargin, reduceMotion,
                            )
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                val point = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (event.changes.size > 1 || point.isConsumed) break
                                val frame = drag.update(point.position.x, point.position.y, point.pressed)
                                if (frame.consume) point.consume()
                                touch = if (!followsFinger || frame.ended) null else
                                    frame.lens ?: pressedFrom
                                publish(frame.preview)
                                frame.commit?.let { select(items[it]) }
                                if (frame.ended) break
                            }
                            touch = null
                            publish(null)
                        }
                    } finally {
                        touch = null
                        publish(null)
                    }
                },
        ) {
            if (usesLocalRail) {
                LocalFrostRail(
                    dark = dark, compact = compactSegment, mode = frost, count = items.size,
                    position = renderPositionState, press = pressureState, release = pulse,
                    modifier = Modifier.matchParentSize().testTag("$railTag-frost-rail"),
                )
            } else {
                val railWidth = maxWidth
                val segment = ((railWidth - 8.dp) / items.size).coerceAtLeast(1.dp)
                // Grow the pixel viewport rather than scaling an already sampled bitmap.
                // This keeps each underlying pixel registered throughout touch, expansion and release.
                val shellWidth = railWidth * (1f + 0.04f * pressure)
                val shellHeight = railHeight * (1f + 0.08f * pressure)
                val lensWidth = segment * (1f + 0.36f * pressure)
                val lensHeight = (railHeight - 8.dp) * (1f + 0.34f * pressure)
                val shellPull = 4.dp * (position - items.lastIndex * 0.5f) * pressure
                val lensLeft = 4.dp + segment * position - (lensWidth - segment) * 0.5f
                Box(
                    Modifier.align(Alignment.Center)
                        .offset { IntOffset(shellPull.roundToPx(), 0) }
                        .requiredSize(shellWidth, shellHeight)
                        .shadow(if (dark) 3.dp else 6.dp, Radius.pill, ambientColor = Color.Black.copy(alpha = 0.09f),
                            spotColor = Color.Black.copy(alpha = 0.13f))
                        .clip(Radius.pill)
                        .background(themeBase.copy(alpha = if (optics == DockOptics.Translucent) (if (compactSegment) 0.38f else 0.84f) else if (dark) 0.10f else 0.12f))
                        .background(clearShell)
                        .border(0.65.dp, shellRim, Radius.pill)
                        .testTag("$railTag-rail"),
                )
                Box(
                    Modifier.align(Alignment.CenterStart)
                        .offset { IntOffset(lensLeft.roundToPx(), 0) }
                        .requiredSize(lensWidth, lensHeight)
                        .clip(Radius.pill)
                        .testTag("$railTag-lens"),
                ) {
                    // At rest there is no sampled overlay: the original background stays visibly sharp.
                    // Only this moving viewport is refracted; the rail and labels are separate.
                    if (pressure > 0.025f && backdrop != null && optics != DockOptics.Translucent) {
                        RegisteredLens(Modifier.matchParentSize(), backdrop, pressure, dark, optics)
                    }
                    val fill = if (dark) Color.White.copy(alpha = 0.065f - 0.050f * pressure)
                    else Color(0xFF171717).copy(alpha = 0.047f - 0.035f * pressure)
                    // Separate the near-transparent face from a tight top glint and lower rim.
                    // In dark mode the shoulder is neutral; increasing pressure must not wash it white.
                    val glint = Brush.verticalGradient(
                        0f to Color.White.copy(alpha = if (dark) 0.06f + 0.035f * pressure else 0.11f + 0.07f * pressure),
                        0.085f to Color.Transparent,
                        1f to Color.Transparent,
                    )
                    val rim = Brush.verticalGradient(
                        0f to Color.White.copy(alpha = if (dark) 0.31f + 0.23f * pressure else 0.82f + 0.06f * pressure),
                        0.38f to if (dark) Color.White.copy(alpha = 0.13f + 0.06f * pressure) else Color.Black.copy(alpha = 0.11f + 0.09f * pressure),
                        0.78f to if (dark) Color.White.copy(alpha = 0.16f + 0.06f * pressure) else Color.Black.copy(alpha = 0.14f + 0.12f * pressure),
                        1f to if (dark) Color.White.copy(alpha = 0.23f + 0.08f * pressure) else Color.Black.copy(alpha = 0.18f + 0.17f * pressure),
                    )
                    Box(Modifier.matchParentSize().background(fill).background(glint)
                        .border(0.7.dp + 0.21.dp * pressure, rim, Radius.pill))
                }
            }
            Row(Modifier.fillMaxSize().padding(4.dp).selectableGroup()) {
                items.forEachIndexed { i, item ->
                    val active = index == i
                    val tint by animateColorAsState(
                        when {
                            usesLocalRail -> if (dark) {
                                if (active) Color(0xFFF4E3D3) else Color(0xFFE5DED7)
                            } else {
                                if (active) Color(0xFF64412B) else Color(0xFF51483F)
                            }
                            dark && !compactSegment -> if (active) DockDarkInk.selected else DockDarkInk.resting
                            active -> colors.primary
                            else -> colors.onSurface.copy(alpha = if (dark) 0.73f else 0.65f)
                        },
                        animationSpec = if (reduceMotion) snap() else Motion.color,
                        label = "dockTabColor",
                    )
                    val icon = if (!active) item.icon else when (item.route) {
                        "today" -> Icons.Filled.Home
                        "messages" -> Icons.Filled.ChatBubble
                        "agent" -> Icons.Filled.AutoAwesome
                        else -> item.icon
                    }
                    val tabInteraction = remember(item.route) { MutableInteractionSource() }
                    val keyboardFocus by tabInteraction.collectIsFocusedAsState()
                    val tab = Modifier.weight(1f).fillMaxHeight().clip(Radius.pill)
                        // The lens is the press indication. A second Material ripple lingers
                        // at the down location while the lens follows the pointer.
                        .selectable(i == selected, interactionSource = tabInteraction, indication = null,
                            role = Role.Tab, onClick = { select(item) })
                        .then(if (keyboardFocus && lensAtRest && (!usesLocalRail || localPressureAtRest)) {
                            Modifier.border(1.dp, colors.primary, Radius.pill)
                        } else Modifier)
                    if (compactSegment) {
                        Row(tab, horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                            verticalAlignment = Alignment.CenterVertically) {
                            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(17.dp))
                            Text(item.label, color = tint, style = MaterialTheme.typography.labelLarge,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    } else Column(
                        tab.then(if (showRestingInk) Modifier.darkDockInkBacking() else Modifier),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center) {
                        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(24.dp))
                        Text(item.label, color = tint, style = captionInk,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@Composable
private fun RegisteredLens(
    modifier: Modifier,
    backdrop: DockBackdrop,
    pressure: Float,
    dark: Boolean,
    optics: DockOptics,
) {
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val samplingMatrix = remember { Matrix() }
    val effect = if (optics == DockOptics.Refracted && Build.VERSION.SDK_INT >= 33) Modifier.dockRefraction(pressure, dark)
    else Modifier
    Box(
        modifier.onGloballyPositioned { coordinates = it }
            .then(effect)
            // A missing sample is clear, never a flat opaque theme-color patch.
            .drawBehind {
                val dest = coordinates
                val source = backdrop.coordinates
                val layer = backdrop.layer
                if (dest != null && source != null && dest.isAttached && source.isAttached &&
                    canUseDockLayer(layer.size.width.toFloat(), layer.size.height.toFloat(), layer.isReleased)
                ) {
                    // A transition may invalidate layout coordinates before the draw. A missing
                    // registration is clear glass, not a reason to fail the application frame.
                    samplingMatrix.reset()
                    val registered = try {
                        dest.transformFrom(source, samplingMatrix)
                        true
                    } catch (_: IllegalStateException) {
                        false
                    }
                    if (registered) withTransform({ transform(samplingMatrix) }) { drawLayer(layer) }
                }
            },
    )
}

/** API 33+ real Android AGSL. A driver failure keeps the registered clear viewport and logs once. */
@RequiresApi(33)
@Composable
private fun Modifier.dockRefraction(pressure: Float, dark: Boolean): Modifier {
    val shader = remember {
        try {
            android.graphics.RuntimeShader(DOCK_REFRACTION_SHADER)
        } catch (error: RuntimeException) {
            Log.w("InfoAgentGlass", "AGSL unavailable; keeping the clear dock fallback", error)
            null
        }
    } ?: return this
    val effects = remember(shader) {
        DockEffectGate(
            create = { frame ->
                shader.setFloatUniform("bounds", frame.width, frame.height)
                shader.setFloatUniform("strength", frame.pressure)
                shader.setFloatUniform("darkMode", if (frame.dark) 1f else 0f)
                android.graphics.RenderEffect.createRuntimeShaderEffect(shader, "scene").asComposeRenderEffect()
            },
            onNativeFailure = {
                Log.w("InfoAgentGlass", "Runtime effect rejected; using registered clear dock (${it.javaClass.simpleName})")
            },
        )
    }
    return graphicsLayer {
        renderEffect = effects.resolve(DockEffectRequest(size.width, size.height, pressure, dark))
    }
}

/** Sample geometry once; text edges bend without introducing color. The narrow rim is neutral. */
internal const val DOCK_REFRACTION_SHADER = """
uniform shader scene;
uniform float2 bounds;
uniform float strength;
uniform float darkMode;
half4 main(float2 p) {
    float2 center = bounds * 0.5;
    float radius = max(1.0, min(center.x, center.y) - 0.5);
    float2 q = p - center;
    float core = max(0.0, center.x - radius);
    float2 v = q - float2(clamp(q.x, -core, core), 0.0);
    float dist = length(v);
    float2 n = v / max(0.5, dist);
    float ratio = dist / radius;
    float rim = smoothstep(0.40, 0.98, ratio);
    float bend = radius * (0.15 * rim + 0.23 * rim * rim) * strength;
    float2 uv = center + q * (1.0 - 0.045 * strength) - n * bend;
    float2 lo = float2(0.5);
    float2 hi = max(lo, bounds - lo);
    half4 original = scene.eval(clamp(uv, lo, hi));
    float edge = smoothstep(0.945, 0.997, ratio) * strength;
    float topFacing = max(0.0, dot(n, float2(-0.42, -0.91)));
    half topLight = half(edge * (0.10 + 0.07 * darkMode) * topFacing);
    half lowerShade = half(edge * (1.0 - darkMode) * max(0.0, n.y) * 0.15);
    half3 pixel = mix(original.rgb, half3(original.a), topLight) * (1.0 - lowerShade);
    return half4(pixel, original.a);
}
"""

@Composable
fun StatusDot(color: Color, size: androidx.compose.ui.unit.Dp = 6.dp, modifier: Modifier = Modifier) {
    Box(modifier.size(size).background(color, Radius.pill))
}
