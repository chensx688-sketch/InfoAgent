package com.infoagent.ui.design

import org.junit.Assert.*
import org.junit.Test

class DockRenderSafetyTest {
    private val full = DockEffectRequest(160f, 72f, .7f, false)

    @Test fun rejectsDetachedOrEmptyGraphicsWithoutCallingPlatform() {
        assertFalse(canUseDockLayer(1440f, 3200f, released = true))
        assertFalse(canUseDockLayer(0f, 72f, released = false))
        assertFalse(canUseDockLayer(Float.NaN, 72f, released = false))
        assertTrue(canUseDockLayer(1440f, 3200f, released = false))
        var calls = 0
        val gate = DockEffectGate(create = { ++calls }, onNativeFailure = { error("not a native failure") })
        assertNull(gate.resolve(full.copy(width = 0f)))
        assertNull(gate.resolve(full.copy(pressure = Float.NaN)))
        assertEquals(0, calls)
        assertEquals(1, gate.resolve(full))
    }

    @Test fun reusesIdenticalNativeEffectAndRefreshesOnlyChangedFrames() {
        var calls = 0
        val gate = DockEffectGate(create = { Any().also { ++calls } }, onNativeFailure = { throw it })
        val first = gate.resolve(full)
        assertSame(first, gate.resolve(full))
        assertEquals(1, calls)
        val moved = gate.resolve(full.copy(pressure = .8f))
        assertNotSame(first, moved)
        assertSame(moved, gate.resolve(full.copy(pressure = .8f)))
        assertEquals(2, calls)
    }

    @Test fun nativeEffectRejectingAnAnimatedFrameFallsBackOnce() {
        var attempts = 0
        val reported = mutableListOf<RuntimeException>()
        val rejection = IllegalArgumentException("synthetic native effect rejection")
        val gate = DockEffectGate(create = {
            if (++attempts > 1) throw rejection
            Any()
        }, onNativeFailure = { reported += it })
        assertNotNull(gate.resolve(full))
        assertNull(gate.resolve(full.copy(pressure = .9f)))
        assertNull(gate.resolve(full.copy(dark = true)))
        assertNull(gate.resolve(full))
        assertEquals(listOf(rejection), reported)
        assertEquals(2, attempts)
    }
}
