package com.infoagent.ui.nav

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.key
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.invisibleToUser
import androidx.compose.ui.unit.IntOffset
import com.infoagent.ui.design.rememberDirectDragPosition
import kotlin.math.roundToInt

internal const val WORKSPACE = "workspace"
internal val workspaceRoutes = listOf("today", "messages", "agent")
internal fun workspaceTabIndex(route: String): Int? =
    workspaceRoutes.indexOf(route).takeIf { it >= 0 }

internal fun workspacePosition(raw: Float?, selected: Int, count: Int): Float {
    val last = (count - 1).coerceAtLeast(0).toFloat()
    return (raw?.takeIf { it.isFinite() } ?: selected.toFloat()).coerceIn(0f, last)
}

internal fun workspaceOffsetPx(index: Int, position: Float, viewport: Int): Int {
    // One rounded translation for all panes avoids a one-pixel gap at fractional swipe positions.
    val width = viewport.coerceAtLeast(0)
    return index * width - (position * width).roundToInt()
}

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
    routes: List<String> = workspaceRoutes,
    pane: @Composable (index: Int) -> Unit,
) {
    val count = routes.size
    val previewPosition = preview?.takeUnless { reduceMotion }?.let { workspacePosition(it, selected, count) }
    val committed = workspacePosition(null, selected, count)
    val position = workspacePosition(
        rememberDirectDragPosition(
            committed = committed,
            preview = previewPosition,
            animated = foreground && !reduceMotion,
            settle = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 535f),
        ),
        selected, count,
    )
    BoxWithConstraints(modifier.fillMaxSize().clipToBounds()) {
        val viewport = constraints.maxWidth
        routes.forEachIndexed { index, route ->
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
