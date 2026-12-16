package com.infoagent.ui.design

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Test

class LightGlassPaletteTest {
    @Test fun lightBlueAndDarkMilkGlassStayInTheirOwnRoles() {
        val light = Color(0xFFF5F5F7)
        val dark = Color(0xFF060606)
        val blue = Color(0xFF005BBF)
        val lightInk = Color(0xFF101010)
        val darkInk = Color(0xFFF3F3F3)
        assertEquals(blue.copy(alpha = 0.22f), glassActionTint(light, blue, lightInk, selectedChip = false))
        assertEquals(blue.copy(alpha = 0.18f), glassActionTint(light, blue, lightInk, selectedChip = true))
        assertEquals(darkInk.copy(alpha = DarkControlMaterial.PrimaryFaceAlpha), glassActionTint(dark, blue, darkInk, selectedChip = false))
        assertEquals(DarkControlMaterial.SelectedFace, glassActionTint(dark, blue, darkInk, selectedChip = true))
    }
}
