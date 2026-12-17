package com.infoagent.ui.design

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlin.math.min

/** Only the bottom workspace dock opts in. Compact controls retain the existing material. */
internal enum class DockFrostMode { Existing, Local, Lightweight }

internal val LocalDockFrostMode = compositionLocalOf { DockFrostMode.Existing }

internal fun resolveDockFrost(
    requested: DockFrostMode, reduced: Boolean, lowRam: Boolean, sdk: Int,
): DockFrostMode = when {
    requested == DockFrostMode.Existing -> DockFrostMode.Existing
    reduced || lowRam || sdk < 31 -> DockFrostMode.Lightweight
    else -> requested
}

@Composable
internal fun resolvedDockFrost(reduced: Boolean): DockFrostMode {
    val requested = LocalDockFrostMode.current
    if (requested == DockFrostMode.Existing) return requested
    val context = LocalContext.current
    val lowRam = remember(context) {
        (context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.isLowRamDevice ?: true
    }
    return resolveDockFrost(requested, reduced, lowRam, Build.VERSION.SDK_INT)
}

internal const val FROST_RELEASE_MILLIS = 132

/** A single small deflection over a monotonic animator, with no idle bounce. */
internal fun frostReleaseDeflection(progress: Float): Float {
    val t = progress.coerceIn(0f, 1f)
    val peak = 42f / FROST_RELEASE_MILLIS
    val slope = if (t <= peak) t / peak else (1f - t) / (1f - peak)
    return slope * slope * (3f - 2f * slope)
}

@Composable
internal fun rememberFrostPulse(enabled: Boolean, acceptedRelease: Int, held: Boolean): State<Float> {
    if (!enabled) return remember { mutableStateOf(0f) }
    var playedRelease by remember { mutableIntStateOf(acceptedRelease) }
    val progress = remember { Animatable(1f) }
    LaunchedEffect(acceptedRelease, held) {
        // A new touch interrupts the earlier bounce and consumes it, so a subsequent
        // cancel cannot replay an old release event.
        if (held || acceptedRelease == playedRelease) {
            playedRelease = acceptedRelease
            progress.snapTo(1f)
        } else {
            playedRelease = acceptedRelease
            progress.snapTo(0f)
            progress.animateTo(1f, tween(FROST_RELEASE_MILLIS, easing = LinearEasing))
        }
    }
    return remember(progress) { derivedStateOf { frostReleaseDeflection(progress.value) } }
}

internal data class FrostLensBounds(val left: Float, val top: Float, val width: Float, val height: Float)

/** Keep the rail/hitboxes fixed. At the edges the small rebound stays inside the rail. */
internal fun frostLensBounds(
    railWidth: Float,
    railHeight: Float,
    desiredInset: Float,
    tabCount: Int,
    position: Float,
    press: Float,
    pop: Float,
): FrostLensBounds {
    if (railWidth <= 0f || railHeight <= 0f || tabCount <= 0) return FrostLensBounds(0f, 0f, 0f, 0f)
    val inset = desiredInset.coerceIn(0f, min(railWidth, railHeight) * .23f)
    val innerWidth = railWidth - 2 * inset
    val innerHeight = railHeight - 2 * inset
    val tabWidth = innerWidth / tabCount
    val rebound = pop.coerceIn(0f, 1f)
    val push = press.coerceIn(0f, 1f) * (1f - rebound)
    val width = min(innerWidth, tabWidth * (1f + .034f * push + .038f * rebound))
    val height = min(innerHeight + inset, innerHeight * (1f - .065f * push + .044f * rebound))
    val center = inset + tabWidth * (position.coerceIn(0f, (tabCount - 1).toFloat()) + .5f)
    val left = (center - width * .5f).coerceIn(inset * .45f, railWidth - inset * .45f - width)
    return FrostLensBounds(left, (railHeight - height) * .5f, width, height)
}

/**
 * Two bounded frosts based on stable pigment, not on the scrolling page. The controlled
 * diffusion has no message-text input and never records a page display list. The text
 * sits in a separate fixed Row. Pointer and release phase are read in draw, not layout.
 */
@Composable
internal fun LocalFrostRail(
    dark: Boolean,
    compact: Boolean,
    mode: DockFrostMode,
    count: Int,
    position: State<Float>,
    press: State<Float>,
    release: State<Float>,
    modifier: Modifier = Modifier,
) {
    Box(modifier.drawWithCache {
        val paint = dockFrostDrawing(size, 4.dp.toPx(), .68.dp.toPx(), dark, compact, mode, count)
        onDrawBehind { paint(position.value, press.value, release.value) }
    })
}

/** The same paint is used on the rail and for deterministic native Skia raster checks. */
internal fun dockFrostDrawing(
    size: Size,
    inset: Float,
    rim: Float,
    dark: Boolean,
    compact: Boolean,
    mode: DockFrostMode,
    count: Int,
): DrawScope.(position: Float, press: Float, release: Float) -> Unit {
    val railRadius = CornerRadius(size.height * .5f)
    val high = mode == DockFrostMode.Local
    val darkBase = Color(0xFF21201E)
    val lightBase = Color(0xFFF0EBE2)
    val backplate = if (dark) darkBase else lightBase
    val selectedPigment = if (dark) Color(0xFF36332F) else Color(0xFFE7DED1)
    val railSurface = Brush.verticalGradient(
        0f to if (dark) Color(0xFF2C2A27) else Color(0xFFF9F6F0),
        .58f to backplate,
        1f to if (dark) Color(0xFF1A1918) else Color(0xFFE8E0D4),
        endY = size.height.coerceAtLeast(1f),
    )
    // One soft local reflection near the rim, not a glaze above each caption.
    val reflectedLight = Brush.radialGradient(
        0f to (if (dark) Color(0x29D5BAA1) else Color(0xA5FFFDFC)),
        .44f to (if (dark) Color(0x13C2B2A2) else Color(0x37FFFFFF)),
        1f to Color.Transparent,
        center = Offset(size.width * .24f, size.height * -.18f),
        radius = (size.width * .64f).coerceAtLeast(1f),
    )
    val railRim = Brush.verticalGradient(
        0f to if (dark) Color(0x49FFFFFF) else Color(0xEBFFFFFF),
        .42f to if (dark) Color(0x20FFFFFF) else Color(0x277B6856),
        1f to if (dark) Color(0x35FFFFFF) else Color(0x3B856B54),
        endY = size.height.coerceAtLeast(1f),
    )
    val lensRim = Brush.verticalGradient(
        0f to if (dark) Color(0x63FFFFFF) else Color.White,
        .4f to if (dark) Color(0x30FFFFFF) else Color(0x3B856B54),
        1f to if (dark) Color(0x50FFFFFF) else Color(0x688B715B),
        endY = (size.height - 2 * inset).coerceAtLeast(1f),
    )
    val lensSurface = Brush.verticalGradient(
        0f to if (dark) Color(0xFF433E38) else Color(0xFFF5EDE1),
        .48f to selectedPigment,
        1f to if (dark) Color(0xFF2E2B28) else Color(0xFFDBCEBD),
        endY = (size.height - 2 * inset).coerceAtLeast(1f),
    )
    return paint@{ position, press, release ->
        if (size.width <= 0f || size.height <= 0f) return@paint
        if (high) drawRoundRect(railSurface, cornerRadius = railRadius)
        else drawRoundRect(backplate, cornerRadius = railRadius)
        if (high && !compact) drawRoundRect(reflectedLight, cornerRadius = railRadius)
        if (size.width > rim && size.height > rim) {
            drawRoundRect(railRim, Offset(rim / 2, rim / 2), Size(size.width - rim, size.height - rim),
                railRadius, style = Stroke(rim))
        }
        val lens = frostLensBounds(size.width, size.height, inset, count, position, press,
            if (high) release else 0f)
        translate(lens.left, lens.top) {
            val lensSize = Size(lens.width, lens.height)
            val radius = CornerRadius(lens.height * .5f)
            if (high) drawRoundRect(lensSurface, size = lensSize, cornerRadius = radius)
            else drawRoundRect(selectedPigment, size = lensSize, cornerRadius = radius)
            if (lens.width > rim && lens.height > rim) {
                drawRoundRect(lensRim, Offset(rim / 2, rim / 2), Size(lens.width - rim, lens.height - rim),
                    radius, style = Stroke(rim))
            }
        }
    }
}
