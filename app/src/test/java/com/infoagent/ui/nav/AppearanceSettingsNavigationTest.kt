package com.infoagent.ui.nav

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.infoagent.ui.theme.InfoAgentTheme
import com.infoagent.ui.theme.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp-xhdpi")
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class AppearanceSettingsNavigationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun openingMessagesAndSettingsKeepsSystemUntilAnExplicitThemeChoice() {
        val context = compose.activity.applicationContext
        ThemeMode.set(context, ThemeMode.SYSTEM)
        try {
            compose.setContent { InfoAgentTheme(darkTheme = false) { AppNavHost() } }
            compose.onNodeWithContentDescription("切换到深色").assertDoesNotExist()
            compose.onNode(hasText("消息") and hasClickAction()).performClick()
            compose.onNodeWithContentDescription("切换到深色").assertDoesNotExist()
            assertEquals(ThemeMode.SYSTEM, ThemeMode.mode.value)
            compose.onNodeWithContentDescription("设置").performClick()
            compose.waitUntil(15_000) { compose.onAllNodesWithText("主题").fetchSemanticsNodes().isNotEmpty() }
            assertEquals(ThemeMode.SYSTEM, ThemeMode.mode.value)
            compose.onNodeWithText("主题").performClick()
            check(compose.onAllNodesWithText("跟随系统").fetchSemanticsNodes().isNotEmpty())
            compose.onNodeWithText("始终浅色").assertExists()
            compose.onNodeWithText("始终深色").performClick()
            compose.runOnIdle { assertEquals(ThemeMode.DARK, ThemeMode.mode.value) }
        } finally {
            ThemeMode.set(context, ThemeMode.SYSTEM)
        }
    }
}
