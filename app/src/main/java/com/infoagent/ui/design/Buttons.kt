package com.infoagent.ui.design

import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.ui.graphics.*
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

/** 光斑随落指点移动，文字保持独立绘制。 */
@Composable
internal fun Modifier.liquidFinish(source: MutableInteractionSource, tint: Color = Color.Transparent): Modifier {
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
    val pressure by animateFloatAsState(if (pressed) 1f else 0f, Motion.press(), label = "glassPress")
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val edge = remember(dark) { Brush.linearGradient(listOf(
        Color.White.copy(alpha = if (dark) 0.46f else 1f),
        Color.White.copy(alpha = 0.08f), Color.Black.copy(alpha = if (dark) 0.18f else 0.12f),
        Color.White.copy(alpha = 0.42f),
    )) }
    val wash = remember(dark) { Brush.verticalGradient(listOf(
        Color.White.copy(alpha = if (dark) 0.16f else 0.82f),
        Color.White.copy(alpha = if (dark) 0.045f else 0.24f),
        if (dark) Color(0x18FFFFFF) else Color(0x0D34435D),
    )) }
    return graphicsLayer {
        scaleX = 1f + 0.045f * pressure
        scaleY = 1f + 0.10f * pressure
    }.clip(Radius.pill).border(0.85.dp, edge, Radius.pill)
        .background(tint).background(wash).drawWithContent {
            if (pressure > 0.01f && size.minDimension > 0f) {
                val center = if (point != Offset.Unspecified && point.x.isFinite() && point.y.isFinite()) point else this.center
                drawRect(Brush.radialGradient(listOf(Color.White.copy(alpha = 0.24f * pressure),
                    Color.Transparent), center, size.height * 1.45f))
            }
            drawContent()
        }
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
