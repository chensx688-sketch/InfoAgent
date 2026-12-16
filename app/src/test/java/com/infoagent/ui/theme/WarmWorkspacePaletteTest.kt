package com.infoagent.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertTrue
import org.junit.Test

class WarmWorkspacePaletteTest {
    private fun contrast(a: Color, b: Color): Float {
        val x = a.luminance()
        val y = b.luminance()
        return (maxOf(x, y) + .05f) / (minOf(x, y) + .05f)
    }

    @Test fun warmAccentsAndQuietContainersAreNotBlueAndTextRemainsReadable() {
        val light = LightColors
        val dark = DarkColors
        for (color in listOf(light.background, WorkspaceTopLight, light.surfaceContainerHigh,
            light.primary, light.primaryContainer, light.inversePrimary, dark.primary, dark.primaryContainer,
            AiGradientStart, AiGradientEnd)) {
            assertTrue(color.red > color.blue)
        }
        assertTrue(contrast(light.primary, light.surfaceContainerHighest) >= 4.5f)
        assertTrue(contrast(light.onSurfaceVariant, light.surfaceContainerHighest) >= 4.5f)
        assertTrue(contrast(light.onPrimary, light.primary) >= 4.5f)
        assertTrue(contrast(dark.primary, dark.surfaceContainerHighest) >= 4.5f)
        assertTrue(contrast(dark.onPrimaryContainer, dark.primaryContainer) >= 4.5f)
        assertTrue(contrast(Color.White, AiGradientStart) >= 4.5f)
    }
}
