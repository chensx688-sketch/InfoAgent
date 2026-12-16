package com.infoagent.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DarkWorkspacePaletteTest {
    private fun contrast(a: Color, b: Color): Float {
        val high = maxOf(a.luminance(), b.luminance())
        val low = minOf(a.luminance(), b.luminance())
        return (high + 0.05f) / (low + 0.05f)
    }

    private fun neutral(c: Color) {
        assertEquals(c.red, c.green, 0f)
        assertEquals(c.green, c.blue, 0f)
        assertEquals(1f, c.alpha, 0f)
    }

    @Test fun workspaceAndMaterialFallbackSurfacesAreNeutralWithOrderedDepth() {
        val c = DarkColors
        val depth = listOf(c.background, WorkspaceTopDark, c.surfaceContainerLow,
            c.surfaceContainer, c.surfaceContainerHigh, c.surfaceContainerHighest)
        (depth + listOf(c.surfaceVariant, c.surfaceBright, c.surfaceDim, c.secondaryContainer,
            c.tertiaryContainer, c.inverseSurface, c.onSurface, c.onSurfaceVariant)).forEach(::neutral)
        for ((lower, higher) in depth.zipWithNext()) assertTrue(lower.luminance() < higher.luminance())
        assertTrue(c.background.luminance() < 0.003f)
        assertEquals(Color.Transparent, c.surfaceTint)
    }

    @Test fun typicalTextAndControlBordersStayReadableOnHighestNeutralLayer() {
        val c = DarkColors
        assertTrue(contrast(c.onSurface, c.surfaceContainerHighest) >= 7f)
        assertTrue(contrast(c.onSurfaceVariant, c.surfaceContainerHighest) >= 4.5f)
        assertTrue(contrast(c.primary, c.surfaceContainerHighest) >= 4.5f)
        assertTrue(contrast(c.outline, c.surfaceContainerHighest) >= 3f)
        assertTrue(contrast(c.onPrimaryContainer, c.primaryContainer) >= 4.5f)
        assertTrue(contrast(c.inverseOnSurface, c.inverseSurface) >= 7f)
    }
}
