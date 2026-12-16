package com.infoagent.ui.design

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.*
import org.junit.Test

class DockDarkInkTest {
    private fun contrast(a: Color, b: Color): Float {
        val p = a.luminance() + 0.05f
        val q = b.luminance() + 0.05f
        return maxOf(p, q) / minOf(p, q)
    }

    @Test
    fun aFixedBackingOrFocusRingReturnsOnlyAfterPressureAndPositionHaveSettled() {
        assertTrue(dockLensAtRest(fingerDown = false, pressure = 0f, position = 1f, selected = 1))
        assertFalse(dockLensAtRest(fingerDown = true, pressure = 0f, position = 1f, selected = 1))
        assertFalse(dockLensAtRest(fingerDown = false, pressure = 0.3f, position = 1f, selected = 1))
        assertFalse(dockLensAtRest(fingerDown = false, pressure = 0f, position = 0.6f, selected = 1))
        assertTrue(dockLensAtRest(fingerDown = false, pressure = 0.01f, position = 0.998f, selected = 1))
    }

    @Test
    fun darkGlyphCoreRemainsReadableOverBrightRefractedInk() {
        val profile = DockDarkInk.stops()
        val core = profile[1].second
        for (ink in listOf(DockDarkInk.selected, DockDarkInk.resting)) {
            assertTrue("core must keep foreground legible over white", contrast(ink, core.compositeOver(Color.White)) >= 4.5f)
            assertTrue("core must stay near-black on dark existing rails", contrast(ink, core.compositeOver(Color(0xFF181716))) >= 10f)
        }
    }

    @Test
    fun backingFadesToZeroAndDoesNotSpanTheDockOrChangeItsPaint() {
        val stops = DockDarkInk.stops().toList()
        assertEquals(0f, stops.first().first)
        assertEquals(1f, stops.last().first)
        assertEquals(0f, stops.last().second.alpha)
        assertTrue(stops.zipWithNext().all { (a, b) -> a.first < b.first && a.second.alpha >= b.second.alpha })
        // A per-tab 56x46 footprint fits inside the navigation rail; unaffected gaps and rim
        // remain available for background text and the moving refraction.
        assertEquals(56f, DockDarkInk.radiusX.value * 2)
        assertTrue((DockDarkInk.radiusY.value + DockDarkInk.downwardBias.value) * 2 < 56f)
    }
}
