package com.infoagent.ui.design

import kotlin.math.abs
import kotlin.math.roundToInt

/** The rendered rail can move without changing selected semantics or navigating. */
data class DockTabPreview(
    val committedIndex: Int,
    val neighborIndex: Int,
    val fraction: Float,
    val lensPosition: Float,
)

internal class DockDragSession(
    private val width: Float, private val height: Float, private val inset: Float,
    private val count: Int, private val committed: Int, private val startX: Float, private val startY: Float,
    private val slop: Float, private val cancelMargin: Float, private val reduceMotion: Boolean,
) {
    data class Frame(
        val lens: Float? = null,
        val preview: DockTabPreview? = null,
        val consume: Boolean = false,
        val commit: Int? = null,
        val ended: Boolean = false,
    )

    private var dragging = false
    private var ended = false

    fun update(x: Float, y: Float, pressed: Boolean): Frame {
        if (ended) return Frame(ended = true)
        if (!x.isFinite() || !y.isFinite()) return cancel()
        val dx = abs(x - startX)
        val dy = abs(y - startY)
        if (!dragging) {
            if (dy > slop && dy > dx) return cancel()
            dragging = dx > slop
        }
        val inBounds = x in -cancelMargin..(width + cancelMargin) &&
            y in -cancelMargin..(height + cancelMargin)
        val lens = dockLensPosition(x, width, inset, count)
        if (!pressed) {
            ended = true
            return Frame(consume = dragging, commit = lens.roundToInt()
                .takeIf { dragging && inBounds && it != committed }, ended = true)
        }
        if (!dragging) return Frame()
        if (!inBounds) {
            ended = true
            return Frame(consume = true, ended = true)
        }
        val displacement = lens - committed
        val neighbor = (committed + if (displacement < 0f) -1 else 1).coerceIn(0, (count - 1).coerceAtLeast(0))
        // Returning to the starting tab is still a live preview until the finger releases.
        // Clearing it mid-gesture would start an unrelated settle before the next MOVE.
        val preview = if (!reduceMotion) {
            DockTabPreview(committed, if (displacement == 0f) committed else neighbor,
                abs(displacement).coerceAtMost(1f), lens)
        } else null
        return Frame(lens, preview, consume = true)
    }

    fun cancel(): Frame {
        ended = true
        return Frame(ended = true)
    }
}
