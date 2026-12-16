package com.infoagent.ui.design

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

/** Keep the last actually rendered drag position until the settle animator is seeded. */
internal class DragReleaseAnchor {
    private var lastDrawn = 0f
    private var holding by mutableStateOf(false)

    fun record(position: Float) {
        lastDrawn = position
        holding = true
    }

    fun position(animated: Float): Float = if (holding) lastDrawn else animated

    fun seeded() { holding = false }
}

@Composable
internal fun rememberDirectDragPosition(
    committed: Float,
    preview: Float?,
    animated: Boolean,
    settle: AnimationSpec<Float>,
): Float {
    val animation = remember { Animatable(committed) }
    val anchor = remember { DragReleaseAnchor() }
    if (animated && preview != null) SideEffect { anchor.record(preview) }
    // A different pixel under the finger does not cancel/restart a coroutine. Only release,
    // a committed-tab change, or reduced motion transitions the idle animation.
    LaunchedEffect(committed, preview != null, animated) {
        when {
            !animated -> {
                animation.snapTo(committed)
                anchor.seeded()
            }
            preview == null -> {
                animation.snapTo(anchor.position(animation.value))
                anchor.seeded()
                animation.animateTo(committed, settle)
            }
            else -> Unit
        }
    }
    if (!animated) return committed
    return preview ?: anchor.position(animation.value)
}
