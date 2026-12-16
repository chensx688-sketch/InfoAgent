package com.infoagent.ui.agent

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.infoagent.ui.design.LiquidButton
import com.infoagent.ui.design.LiquidOutlinedButton
import com.infoagent.ui.theme.InfoAgentTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class SettingsActionsUiTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun largeTextWrapsRealActionsInsideNarrowPanelAndWidePanelKeepsOneLine() {
        val narrow = mutableStateOf(true)
        var tap: String? = null
        compose.setContent {
            val physicalDensity = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(physicalDensity, fontScale = 1.35f)) {
                InfoAgentTheme(darkTheme = narrow.value) {
                    Box(Modifier.width(if (narrow.value) 104.dp else 350.dp)) {
                        SettingsActions {
                            LiquidButton(onClick = { tap = "export" }) { androidx.compose.material3.Text("导出备份") }
                            LiquidOutlinedButton(onClick = { tap = "import" }) { androidx.compose.material3.Text("导入恢复") }
                        }
                    }
                }
            }
        }
        val primary = compose.onNodeWithText("导出备份").assertIsDisplayed()
        val secondary = compose.onNodeWithText("导入恢复").assertIsDisplayed()
        primary.assertHeightIsAtLeast(48.dp)
        secondary.assertHeightIsAtLeast(48.dp)
        val firstNarrow = primary.fetchSemanticsNode().boundsInRoot
        val secondNarrow = secondary.fetchSemanticsNode().boundsInRoot
        assertTrue("first=$firstNarrow second=$secondNarrow", secondNarrow.top > firstNarrow.bottom)
        secondary.performClick()
        assertEquals("import", tap)
        compose.runOnIdle { narrow.value = false }
        val firstWide = primary.fetchSemanticsNode().boundsInRoot
        val secondWide = secondary.fetchSemanticsNode().boundsInRoot
        assertEquals(firstWide.top, secondWide.top, 1f)
        assertTrue(secondWide.left > firstWide.right)
        primary.performClick()
        assertEquals("export", tap)
    }
}
