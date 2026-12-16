package com.infoagent.ui.design

import org.junit.Assert.*
import org.junit.Test

class DockDragMotionTest {
    private fun session(index: Int = 1, reduce: Boolean = false) =
        DockDragSession(300f, 64f, 0f, 3, index, index * 100f + 50f, 32f, 8f, 8f, reduce)

    @Test fun fingerTracksEitherNeighborBeforeExactlyOneSelectionOnRelease() {
        val drag = session()
        val right = requireNotNull(drag.update(175f, 32f, true).preview)
        assertEquals(1, right.committedIndex)
        assertEquals(2, right.neighborIndex)
        assertEquals(0.25f, right.fraction, 0.001f)
        val left = drag.update(100f, 32f, true)
        assertNull(left.commit)
        assertEquals(0, left.preview?.neighborIndex)
        assertEquals(0.5f, requireNotNull(left.preview).fraction, 0.001f)
        assertEquals(0, drag.update(70f, 32f, false).commit)
        assertNull(drag.update(70f, 32f, false).commit)
    }

    @Test fun returningToOriginalTabWhileHeldDoesNotClearThePreview() {
        val drag = session()
        assertEquals(1.6f, requireNotNull(drag.update(210f, 32f, true).preview).lensPosition, 0.001f)
        val held = requireNotNull(drag.update(150f, 32f, true).preview)
        assertEquals(1f, held.lensPosition, 0f)
        assertEquals(1, held.neighborIndex)
        assertEquals(0f, held.fraction, 0f)
        assertNull(drag.update(150f, 32f, false).commit)
    }

    @Test fun releaseUsesLastDrawnPositionBeforeTheAnimatorTakesOwnership() {
        val bridge = DragReleaseAnchor()
        assertEquals(0.0f, bridge.position(0f), 0f)
        bridge.record(0.84f)
        bridge.record(0.93f)
        // A newly committed target must never pop ahead/behind the last presented finger frame.
        assertEquals(0.93f, bridge.position(1f), 0f)
        assertEquals(0.93f, bridge.position(0f), 0f)
        bridge.seeded()
        assertEquals(0.97f, bridge.position(0.97f), 0f)
        bridge.record(0.86f)
        assertEquals(0.86f, bridge.position(0.97f), 0f)
    }

    @Test fun tapsAndVerticalScrollDoNotConsumeOrCommit() {
        val tap = session().update(153f, 31f, false)
        assertFalse(tap.consume)
        assertNull(tap.preview)
        assertNull(tap.commit)
        val vertical = session().update(153f, 48f, true)
        assertTrue(vertical.ended)
        assertFalse(vertical.consume)
    }

    @Test fun cancelOrLeavingRailCannotCommitEvenIfFingerReturns() {
        val horizontal = session()
        assertTrue(horizontal.update(309f, 32f, true).ended)
        assertNull(horizontal.update(250f, 32f, false).commit)
        val vertical = session()
        assertNotNull(vertical.update(219f, 32f, true).preview)
        assertTrue(vertical.update(219f, -9f, true).ended)
        assertNull(vertical.update(219f, 32f, false).commit)
        val canceled = session()
        canceled.update(219f, 32f, true)
        assertTrue(canceled.cancel().ended)
        assertNull(canceled.update(219f, 32f, false).commit)
    }

    @Test fun edgesClampAndReduceMotionDoesNotEmitPagePreview() {
        val edge = session(0)
        val frame = edge.update(-5f, 32f, true)
        assertEquals(0f, requireNotNull(frame.lens), 0f)
        assertEquals(0f, requireNotNull(frame.preview).lensPosition, 0f)
        assertEquals(0f, frame.preview.fraction, 0f)
        assertNull(edge.update(-5f, 32f, false).commit)
        val reduce = session(reduce = true)
        assertNull(reduce.update(220f, 32f, true).preview)
        assertEquals(2, reduce.update(220f, 32f, false).commit)
        assertEquals(2, session().update(220f, 32f, false).commit)
    }
}
