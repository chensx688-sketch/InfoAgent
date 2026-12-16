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
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.ui.graphics.*
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.infoagent.ui.theme.PrimaryLight

/** The dark specimen: a translucent charcoal core, with milk glass only on an active control. */
internal object DarkControlMaterial {
    const val PrimaryFaceAlpha = 0.060f
    const val SelectedRadioFaceAlpha = 0.052f
    val SelectedFace = Color(0xFFF1EBE1)
    val SelectedInk = PrimaryLight
}

/** Neutral glass with a narrow bevel; content is always drawn last, never blurred. */
@Composable
internal fun Modifier.liquidFinish(
    source: MutableInteractionSource,
    tint: Color = Color.Transparent,
    shape: CornerBasedShape = Radius.pill,
    compactDepth: Boolean = false,
    restingGlass: Boolean = true,
): Modifier {
    var activePress by remember(source) { mutableStateOf<PressInteraction.Press?>(null) }
    var point by remember(source) { mutableStateOf(Offset.Unspecified) }
    LaunchedEffect(source) {
        source.interactions.collect { event ->
            when (event) {
                is PressInteraction.Press -> {
                    point = event.pressPosition
                    activePress = event
                }
                is PressInteraction.Release -> { activePress = activePress?.takeUnless { it == event.press } }
                is PressInteraction.Cancel -> { activePress = activePress?.takeUnless { it == event.press } }
                else -> Unit
            }
        }
    }
    val reduceMotion = rememberReduceMotion()
    val raw by animateFloatAsState(
        if (activePress != null) 1f else 0f,
        animationSpec = if (reduceMotion) snap() else Motion.press(),
        label = "glassButtonPressure",
    )
    val pressure = raw.coerceIn(0f, 1f)
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val rim = remember(dark, compactDepth) {
        if (dark) Brush.verticalGradient(
            0.00f to Color.White.copy(alpha = if (compactDepth) 0.29f else 0.47f),
            0.33f to Color.White.copy(alpha = 0.09f),
            0.70f to Color(0x105F5F5F),
            1.00f to Color(0x32FFFFFF),
        ) else Brush.linearGradient(
            0.00f to Color.White.copy(alpha = 0.96f),
            0.30f to Color.White.copy(alpha = 0.52f),
            0.70f to Color(0x2E2B241F),
            1.00f to Color.White.copy(alpha = 0.68f),
        )
    }
    val face = remember(dark, compactDepth) {
        if (dark) Brush.verticalGradient(
            0.00f to Color.White.copy(alpha = if (compactDepth) 0.085f else 0.13f),
            0.24f to Color.White.copy(alpha = 0.025f),
            0.58f to Color.Transparent,
            0.84f to Color.Black.copy(alpha = 0.07f),
            1.00f to Color(0x10FFFFFF),
        ) else Brush.verticalGradient(
            0.00f to Color.White.copy(alpha = 0.72f),
            0.22f to Color.White.copy(alpha = 0.26f),
            0.70f to Color(0x072B241F),
            1.00f to Color.White.copy(alpha = 0.22f),
        )
    }
    return graphicsLayer {
        if (!reduceMotion) {
            scaleX = 1f + (if (compactDepth) 0.009f else 0.023f) * pressure
            scaleY = 1f + (if (compactDepth) 0.015f else 0.039f) * pressure
        }
    }.clip(shape).background(tint)
        .then(if (restingGlass) Modifier.background(face).border(if (!dark) 0.72.dp else if (compactDepth) 0.7.dp else 0.85.dp, rim, shape) else Modifier)
        .drawWithContent {
            if (pressure > 0.015f && size.minDimension > 0f) {
                val at = if (point.isSpecified && point.x.isFinite() && point.y.isFinite()) {
                    Offset(point.x.coerceIn(0f, size.width), point.y.coerceIn(0f, size.height))
                } else center
                // Pick the near bevel, not the center of the label. The highlight is local
                // to that edge even if the button spans the width of a row.
                val edge = Offset(at.x, if (at.y <= center.y) 0f else size.height)
                val glint = Brush.radialGradient(
                    0f to Color.White.copy(alpha = (if (dark) 0.68f else 0.96f) * pressure),
                    0.50f to Color.White.copy(alpha = (if (dark) 0.25f else 0.52f) * pressure),
                    1f to Color.Transparent,
                    center = edge,
                    radius = size.height * (if (compactDepth) 0.92f else 1.38f),
                )
                drawOutline(
                    shape.createOutline(size, layoutDirection, this),
                    brush = glint,
                    style = androidx.compose.ui.graphics.drawscope.Stroke(2.1.dp.toPx()),
                )
                drawRect(
                    Brush.radialGradient(
                        colors = listOf(
                            Color.White.copy(alpha = (if (dark) 0.061f else 0.13f) * pressure),
                            Color.Transparent,
                        ),
                        center = edge,
                        radius = size.height * 0.92f,
                    ),
                )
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
    restingGlass: Boolean = true,
): Modifier {
    val source = remember { MutableInteractionSource() }
    return liquidFinish(source, tint, shape, compactDepth = true, restingGlass = restingGlass)
        .heightIn(min = 48.dp)
        .clickable(interactionSource = source, indication = null, role = Role.Button, onClick = onClick)
}
@Composable
private fun Control(onClick: () -> Unit, modifier: Modifier, enabled: Boolean, padding: PaddingValues,
    tint: Color, foreground: Color, selected: Boolean? = null, prominent: Boolean = false, content: @Composable RowScope.() -> Unit) {
    val source = remember { MutableInteractionSource() }
    val action = if (selected == null) Modifier.clickable(source, null, enabled, role = Role.Button, onClick = onClick)
        else Modifier.selectable(selected, source, null, enabled, Role.RadioButton, onClick)
    Row(modifier.minimumInteractiveComponentSize().padding(horizontal = 2.dp)
        .graphicsLayer { alpha = if (enabled) 1f else 0.45f }
        .liquidFinish(source, tint, compactDepth = !prominent).then(action).sizeIn(minWidth = 48.dp, minHeight = 48.dp).padding(padding),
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

internal fun glassActionTint(background: Color, primary: Color, onSurface: Color, selectedChip: Boolean): Color =
    if (background.luminance() < 0.5f) {
        if (selectedChip) DarkControlMaterial.SelectedFace else onSurface.copy(alpha = DarkControlMaterial.PrimaryFaceAlpha)
    } else primary.copy(alpha = if (selectedChip) 0.18f else 0.22f)

@Composable
fun LiquidButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    contentPadding: PaddingValues = PaddingValues(horizontal = 17.dp, vertical = 10.dp),
    content: @Composable RowScope.() -> Unit) =
    Control(onClick, modifier, enabled, contentPadding,
        glassActionTint(MaterialTheme.colorScheme.background, MaterialTheme.colorScheme.primary,
            MaterialTheme.colorScheme.onSurface, selectedChip = false),
        MaterialTheme.colorScheme.onSurface, prominent = true, content = content)

@Composable
fun LiquidOutlinedButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit) =
    LiquidTextButton(onClick, modifier, enabled, PaddingValues(horizontal = 14.dp, vertical = 10.dp), content)

@Composable
fun LiquidIconButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    content: @Composable () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Box(modifier.minimumInteractiveComponentSize().sizeIn(minWidth = 48.dp, minHeight = 48.dp)
        .graphicsLayer { alpha = if (enabled) 1f else 0.45f }
        .liquidFinish(source, compactDepth = true).clickable(source, null, enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center) { content() }
}

@Composable
fun LiquidFilterChip(selected: Boolean, onClick: () -> Unit, label: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val milkGlass = selected && colors.background.luminance() < 0.5f
    Control(onClick, Modifier, true, PaddingValues(horizontal = 12.dp, vertical = 5.dp),
        if (selected) glassActionTint(colors.background, colors.primary, colors.onSurface, selectedChip = true) else Color.Transparent,
        if (milkGlass) DarkControlMaterial.SelectedInk else if (selected) colors.primary else colors.onSurfaceVariant,
        selected) { label() }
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
        tint.copy(alpha = if (glow) 0.24f else 0.13f), MaterialTheme.colorScheme.onSurface, prominent = glow) { Text(text) }

@Composable
fun GlowActionPill(text: String, color: Color, modifier: Modifier = Modifier, onClick: () -> Unit) =
    TintedPill(text, modifier, color, true, onClick)
