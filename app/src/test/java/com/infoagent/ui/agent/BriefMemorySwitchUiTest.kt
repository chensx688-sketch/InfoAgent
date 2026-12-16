package com.infoagent.ui.agent

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import com.infoagent.ui.theme.InfoAgentTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp-xhdpi")
class BriefMemorySwitchUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun sharedNativeSwitchPreviewsThenCommitsOnceAndCancelsOutOfRail() {
        var position: Float? = null
        val selections = mutableListOf<Int>()
        compose.setContent {
            InfoAgentTheme(darkTheme = false) {
                var selected by remember { mutableIntStateOf(0) }
                BriefMemorySwitch(selected = selected, onSelect = {
                    selections += it
                    selected = it
                }, onPreview = { position = it?.lensPosition })
            }
        }
        val rail = compose.onNodeWithTag("brief-memory-switch")
        rail.performTouchInput {
            down(centerLeft + Offset(width * 0.25f, 0f))
            moveTo(centerLeft + Offset(width * 0.75f, 0f))
        }
        compose.runOnIdle {
            assertNotNull(position)
            assertEquals(emptyList<Int>(), selections)
        }
        compose.onNodeWithText("简报").assertIsSelected()
        compose.onNodeWithText("记忆").assertIsNotSelected()
        rail.performTouchInput { up() }
        compose.onNodeWithText("记忆").assertIsSelected()
        compose.runOnIdle {
            assertNull(position)
            assertEquals(listOf(1), selections)
        }
        rail.performTouchInput {
            down(centerLeft + Offset(width * 0.75f, 0f))
            moveTo(centerLeft + Offset(width * 0.25f, 0f))
            moveTo(centerLeft + Offset(width * 0.25f, -height.toFloat()))
            up()
        }
        compose.onNodeWithText("记忆").assertIsSelected()
        compose.runOnIdle {
            assertNull(position)
            assertEquals(listOf(1), selections)
        }
        compose.onNodeWithText("简报").performClick().assertIsSelected()
        compose.runOnIdle { assertEquals(listOf(1, 0), selections) }
    }
}
