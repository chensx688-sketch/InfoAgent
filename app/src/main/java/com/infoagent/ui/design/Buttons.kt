package com.infoagent.ui.design

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.ui.graphics.*
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

/** Neutral glass with a narrow bevel; content is always drawn last, never blurred. */
@Composable
internal fun Modifier.liquidFinish(
    source: MutableInteractionSource,
    tint: Color = Color.Transparent,
    shape: CornerBasedShape = Radius.pill,
    compactDepth: Boolean = false,
): Modifier {
    var point by remember { mutableStateOf(Offset.Unspecified) }
    var pressed by remember { mutableStateOf(false) }
    LaunchedEffect(source) {
        source.interactions.collect { event ->
            when (event) {
                is PressInteraction.Press -> {
                    point = event.pressPosition
                    pressed = true
                }
                is PressInteraction.Release, is PressInteraction.Cancel -> pressed = false
                else -> Unit
            }
        }
    }
    val reduceMotion = rememberReduceMotion()
    val raw by animateFloatAsState(
        if (pressed) 1f else 0f,
        animationSpec = if (reduceMotion) snap() else Motion.press(),
        label = "glassButtonPressure",
    )
    val pressure = raw.coerceIn(0f, 1f)
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val rim = remember(dark) { Brush.linearGradient(
        0.00f to Color.White.copy(alpha = if (dark) 0.54f else 0.96f),
        0.30f to Color.White.copy(alpha = if (dark) 0.14f else 0.52f),
        0.70f to if (dark) Color(0x145D6A72) else Color(0x2E1E272D),
        1.00f to Color.White.copy(alpha = if (dark) 0.27f else 0.68f),
    ) }
    val face = remember(dark) { Brush.verticalGradient(
        0.00f to Color.White.copy(alpha = if (dark) 0.14f else 0.72f),
        0.22f to Color.White.copy(alpha = if (dark) 0.045f else 0.26f),
        0.70f to if (dark) Color(0x0AFFFFFF) else Color(0x070F181E),
        1.00f to Color.White.copy(alpha = if (dark) 0.09f else 0.22f),
    ) }
    return graphicsLayer {
        if (!reduceMotion) {
            scaleX = 1f + (if (compactDepth) 0.010f else 0.035f) * pressure
            scaleY = 1f + (if (compactDepth) 0.018f else 0.063f) * pressure
        }
    }.clip(shape).background(tint).background(face).border(0.72.dp, rim, shape)
        .drawWithContent {
            if (pressure > 0.015f && size.minDimension > 0f) {
                val at = if (point.isSpecified && point.x.isFinite() && point.y.isFinite()) point else center
                val softness = size.height * (if (compactDepth) 0.61f else 0.78f)
                val wash = Brush.radialGradient(
                    listOf(Color.White.copy(alpha = 0.17f * pressure), Color.Transparent),
                    at,
                    radius = softness,
                )
                drawRect(wash)
                val bevel = 1.6.dp.toPx()
                if (size.width > 2 * bevel && size.height > 2 * bevel) {
                    val glint = Brush.linearGradient(
                        listOf(Color.White.copy(alpha = (if (dark) 0.40f else 0.63f) * pressure),
                            Color.Transparent, Color.White.copy(alpha = 0.24f * pressure)),
                        start = Offset(bevel, bevel), end = Offset(size.width - bevel, size.height - bevel),
                    )
                    val corner = minOf((size.height - 2 * bevel) * 0.5f, if (compactDepth) 17.dp.toPx() else size.height)
                    drawRoundRect(
                        glint, topLeft = Offset(bevel, bevel),
                        size = Size(size.width - 2 * bevel, size.height - 2 * bevel),
                        cornerRadius = CornerRadius(corner), style = androidx.compose.ui.graphics.drawscope.Stroke(0.66.dp.toPx()),
                    )
                }
            }
            drawContent()
        }
}

/** Applies the same glass press treatment to custom action rows without changing their layout. */
@Composable
internal fun Modifier.liquidAction(
    onClick: () -> Unit,
    shape: CornerBasedShape = RoundedCornerShape(18.dp),
    tint: Color = Color.Transparent,
): Modifier {
    val source = remember { MutableInteractionSource() }
    return liquidFinish(source, tint, shape, compactDepth = true)
        .clickable(interactionSource = source, indication = null, role = Role.Button, onClick = onClick)
}
@Composable
private fun Control(onClick: () -> Unit, modifier: Modifier, enabled: Boolean, padding: PaddingValues,
    tint: Color, foreground: Color, selected: Boolean? = null, content: @Composable RowScope.() -> Unit) {
    val source = remember { MutableInteractionSource() }
    val action = if (selected == null) Modifier.clickable(source, null, enabled, role = Role.Button, onClick = onClick)
        else Modifier.selectable(selected, source, null, enabled, Role.RadioButton, onClick)
    Row(modifier.minimumInteractiveComponentSize().padding(horizontal = 2.dp)
        .graphicsLayer { alpha = if (enabled) 1f else 0.45f }
        .liquidFinish(source, tint).then(action).heightIn(min = 36.dp).padding(padding),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        CompositionLocalProvider(LocalContentColor provides foreground) {
            ProvideTextStyle(MaterialTheme.typography.labelLarge) { content() }
        }
    }
}

@Composable
fun LiquidTextButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    contentPadding: PaddingValues = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
    content: @Composable RowScope.() -> Unit) =
    Control(onClick, modifier, enabled, contentPadding, Color.Transparent, MaterialTheme.colorScheme.primary, content = content)

@Composable
fun LiquidButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    contentPadding: PaddingValues = PaddingValues(horizontal = 17.dp, vertical = 10.dp),
    content: @Composable RowScope.() -> Unit) =
    Control(onClick, modifier, enabled, contentPadding, MaterialTheme.colorScheme.primary.copy(alpha = 0.22f),
        MaterialTheme.colorScheme.onSurface, content = content)

@Composable
fun LiquidOutlinedButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit) =
    LiquidTextButton(onClick, modifier, enabled, PaddingValues(horizontal = 14.dp, vertical = 10.dp), content)

@Composable
fun LiquidIconButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    content: @Composable () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Box(modifier.minimumInteractiveComponentSize().size(40.dp)
        .graphicsLayer { alpha = if (enabled) 1f else 0.45f }
        .liquidFinish(source).clickable(source, null, enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center) { content() }
}

@Composable
fun LiquidFilterChip(selected: Boolean, onClick: () -> Unit, label: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Control(onClick, Modifier, true, PaddingValues(horizontal = 12.dp, vertical = 5.dp),
        colors.primary.copy(alpha = if (selected) 0.18f else 0f),
        if (selected) colors.primary else colors.onSurfaceVariant, selected) { label() }
}

@Composable
fun PrimaryPill(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) =
    LiquidButton(onClick, modifier) { Text(text) }

@Composable
fun GhostPill(text: String, modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(horizontal = 16.dp, vertical = 9.dp), onClick: () -> Unit) =
    LiquidTextButton(onClick, modifier, contentPadding = contentPadding) { Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant) }

@Composable
fun InlineAction(text: String, modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.onSurfaceVariant, onClick: () -> Unit) =
    LiquidTextButton(onClick, modifier) { Text(text, color = color) }

@Composable
fun HairlineDivider(modifier: Modifier = Modifier, shape: RoundedCornerShape = Radius.pill) {
    Box(modifier.background(MaterialTheme.colorScheme.outlineVariant, shape))
}

@Composable
fun TintedPill(text: String, modifier: Modifier = Modifier, tint: Color = MaterialTheme.colorScheme.primary,
    glow: Boolean = false, onClick: () -> Unit) =
    Control(onClick, modifier, true, PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        tint.copy(alpha = if (glow) 0.30f else 0.16f), MaterialTheme.colorScheme.onSurface) { Text(text) }

@Composable
fun GlowActionPill(text: String, color: Color, modifier: Modifier = Modifier, onClick: () -> Unit) =
    TintedPill(text, modifier, color, true, onClick)
