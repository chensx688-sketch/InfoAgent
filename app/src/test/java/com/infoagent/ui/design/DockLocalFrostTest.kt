package com.infoagent.ui.design

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DockLocalFrostTest {
    @Test fun requestedStyleFallsBackWithoutChangingThePublicDefault() {
        assertEquals(DockFrostMode.Existing, resolveDockFrost(DockFrostMode.Existing, false, false, 36))
        assertEquals(DockFrostMode.Local, resolveDockFrost(DockFrostMode.Local, false, false, 36))
        assertEquals(DockFrostMode.Lightweight, resolveDockFrost(DockFrostMode.Local, true, false, 36))
        assertEquals(DockFrostMode.Lightweight, resolveDockFrost(DockFrostMode.Local, false, true, 36))
        assertEquals(DockFrostMode.Lightweight, resolveDockFrost(DockFrostMode.Local, false, false, 30))
        assertEquals(DockFrostMode.Lightweight, resolveDockFrost(DockFrostMode.Lightweight, false, false, 36))
    }

    @Test fun pressureCompressesAndTheSingleReleasePeakHasSmallAmplitude() {
        val normal = frostLensBounds(300f, 64f, 4f, 3, 1f, 0f, 0f)
        val pressed = frostLensBounds(300f, 64f, 4f, 3, 1f, 1f, 0f)
        val pulse = frostLensBounds(300f, 64f, 4f, 3, 1f, 0f, 1f)
        assertEquals(pulse, frostLensBounds(300f, 64f, 4f, 3, 1f, .65f, 1f))
        assertTrue(pressed.height < normal.height)
        assertTrue(pulse.height in (normal.height * 1.02f)..(normal.height * 1.05f))
        assertTrue(pulse.width in (normal.width * 1.02f)..(normal.width * 1.05f))
        assertEquals(normal.left + normal.width / 2f, pulse.left + pulse.width / 2f, 0.001f)
    }

    @Test fun releaseDeflectionPeaksOnlyOnceAndReturnsExactlyToRest() {
        val release = (0..FROST_RELEASE_MILLIS).map { frostReleaseDeflection(it.toFloat() / FROST_RELEASE_MILLIS) }
        assertEquals(0f, release.first(), .0001f)
        assertEquals(0f, release.last(), .0001f)
        assertEquals(42, release.indices.maxBy { release[it] })
        assertEquals(1f, release[42], .0001f)
        assertTrue(release.take(43).zipWithNext().all { (from, to) -> from < to })
        assertTrue(release.drop(42).zipWithNext().all { (from, to) -> from > to })
    }

    @Test fun movingLensIsClampedWithoutSpillingIntoThePageOnEitherRail() {
        for (width in listOf(1f, 57f, 280f, 440f)) {
            for (count in listOf(1, 2, 3)) {
                for (finger in listOf(-2f, 0f, 0.47f, 1.25f, 2f, 6f)) {
                    val b = frostLensBounds(width, 56f, 4f, count, finger, 1f, 1f)
                    assertTrue(b.width > 0 && b.height > 0)
                    assertTrue(b.left >= 0f && b.left + b.width <= width + .001f)
                    assertTrue(b.top >= 0f && b.top + b.height <= 56.001f)
                }
            }
        }
        val p = frostLensBounds(300f, 64f, 4f, 3, .5f, 0f, 0f)
        val q = frostLensBounds(300f, 64f, 4f, 3, 1.5f, 0f, 0f)
        assertEquals(292f / 3f, q.left - p.left, .001f)
    }
}
