package com.infoagent.ui.nav

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.invisibleToUser
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt

internal const val WORKSPACE = "workspace"
internal val workspaceRoutes = listOf("today", "messages", "agent")
internal fun workspaceTabIndex(route: String): Int? =
    workspaceRoutes.indexOf(route).takeIf { it >= 0 }

internal fun workspacePosition(raw: Float?, selected: Int, count: Int): Float {
    val last = (count - 1).coerceAtLeast(0).toFloat()
    return (raw?.takeIf { it.isFinite() } ?: selected.toFloat()).coerceIn(0f, last)
}

internal fun workspaceOffsetPx(index: Int, position: Float, viewport: Int): Int =
    ((index - position) * viewport.coerceAtLeast(0)).roundToInt()

/** Only the committed pane receives relayed taps/navigation while adjacent panes can be drawn. */
internal val LocalWorkspacePaneActive = compositionLocalOf { true }

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun WorkspaceDeck(
    selected: Int,
    preview: Float?,
    reduceMotion: Boolean,
    foreground: Boolean,
    modifier: Modifier = Modifier,
    pane: @Composable (index: Int) -> Unit,
) {
    val count = workspaceRoutes.size
    val previewPosition = preview?.takeUnless { reduceMotion }?.let { workspacePosition(it, selected, count) }
    val committed = workspacePosition(null, selected, count)
    val visual = remember { Animatable(committed) }
    LaunchedEffect(committed, previewPosition, reduceMotion, foreground) {
        when {
            reduceMotion || !foreground -> visual.snapTo(committed)
            previewPosition != null -> visual.snapTo(previewPosition)
            else -> visual.animateTo(committed, spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 535f))
        }
    }
    val position = if (!foreground || reduceMotion) committed else
        workspacePosition(previewPosition ?: visual.value, selected, count)
    BoxWithConstraints(modifier.fillMaxSize().clipToBounds()) {
        val viewport = constraints.maxWidth
        workspaceRoutes.forEachIndexed { index, route ->
            key(route) {
                val active = foreground && index == selected
                val inert = if (active) Modifier else Modifier
                    .clearAndSetSemantics { invisibleToUser() }
                    .pointerInput(route) {
                        awaitEachGesture {
                            do {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                event.changes.forEach { it.consume() }
                            } while (event.changes.any { it.pressed })
                        }
                    }
                Box(Modifier.fillMaxSize().absoluteOffset {
                    IntOffset(workspaceOffsetPx(index, position, viewport), 0)
                }.then(inert)) {
                    CompositionLocalProvider(LocalWorkspacePaneActive provides active) { pane(index) }
                }
            }
        }
    }
}
