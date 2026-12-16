package com.infoagent.ui.design

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Test

class LightGlassPaletteTest {
    @Test fun lightTeaTintAndDarkIvoryStayInTheirOwnRoles() {
        val light = Color(0xFFF8F5EF)
        val dark = Color(0xFF060606)
        val tea = Color(0xFF754629)
        val lightInk = Color(0xFF26221E)
        val darkInk = Color(0xFFF3F3F3)
        assertEquals(tea.copy(alpha = 0.22f), glassActionTint(light, tea, lightInk, selectedChip = false))
        assertEquals(tea.copy(alpha = 0.18f), glassActionTint(light, tea, lightInk, selectedChip = true))
        assertEquals(darkInk.copy(alpha = DarkControlMaterial.PrimaryFaceAlpha), glassActionTint(dark, tea, darkInk, selectedChip = false))
        assertEquals(DarkControlMaterial.SelectedFace, glassActionTint(dark, tea, darkInk, selectedChip = true))
    }
}
