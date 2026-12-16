package com.infoagent.ui.design

import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertTrue
import org.junit.Test

class DarkControlMaterialTest {
    @Test fun ordinaryDarkActionsKeepTheirDarkCoreWhileSelectionKeepsTeaInkLegible() {
        assertTrue(DarkControlMaterial.PrimaryFaceAlpha <= .085f)
        assertTrue(DarkControlMaterial.SelectedRadioFaceAlpha <= .07f)
        val contrast = (DarkControlMaterial.SelectedFace.luminance() + .05f) /
            (DarkControlMaterial.SelectedInk.luminance() + .05f)
        assertTrue("Selected ink contrast: $contrast", contrast >= 4.5f)
    }
}
