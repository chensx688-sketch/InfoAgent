package com.infoagent.ui.nav

import android.app.Application
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.infoagent.ui.theme.InfoAgentTheme
import com.infoagent.ui.theme.DockFrostPreference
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

    @Test fun upgradedAppearanceDefaultsToFrostThenSettingsSwitchRestoresThePreviousDock() {
        val context = compose.activity.applicationContext
        val preferences = context.getSharedPreferences("ui_state", Context.MODE_PRIVATE)
        // An older installation has a real theme choice, but not the new preference.
        preferences.edit().remove("dock_frost_enabled").putInt("theme_mode", ThemeMode.DARK).commit()
        ThemeMode.init(context)
        DockFrostPreference.init(context)
        try {
            compose.setContent { InfoAgentTheme(darkTheme = true) { AppNavHost() } }
            compose.onNodeWithTag("liquid-dock-frost-rail").assertIsDisplayed()
            compose.onNodeWithTag("liquid-dock-lens").assertDoesNotExist()
            compose.onNodeWithContentDescription("设置").performClick()
            val toggle = hasContentDescription("底栏磨砂")
            val settings = compose.onNodeWithTag("settings-home-list")
            compose.waitUntil(15_000) { compose.onAllNodesWithText("主题").fetchSemanticsNodes().isNotEmpty() }
            settings.performScrollToNode(toggle)
            compose.onNode(toggle).assertIsOn().performClick().assertIsOff()
            compose.onNodeWithContentDescription("返回").performClick()
            compose.onNodeWithTag("liquid-dock-lens").assertIsDisplayed()
            compose.onNodeWithTag("liquid-dock-frost-rail").assertDoesNotExist()
            // Reload the stored value just as a cold MainActivity does; the theme remains independent.
            compose.runOnIdle {
                assertEquals(false, preferences.getBoolean("dock_frost_enabled", true))
                DockFrostPreference.init(context)
                assertEquals(false, DockFrostPreference.enabled.value)
                assertEquals(ThemeMode.DARK, preferences.getInt("theme_mode", -1))
            }
            compose.onNodeWithContentDescription("设置").performClick()
            compose.waitUntil(15_000) { compose.onAllNodesWithText("主题").fetchSemanticsNodes().isNotEmpty() }
            settings.performScrollToNode(toggle)
            compose.onNode(toggle).assertIsOff().performClick().assertIsOn()
            compose.onNodeWithContentDescription("返回").performClick()
            compose.onNodeWithTag("liquid-dock-frost-rail").assertIsDisplayed()
            compose.onNode(hasText("简报") and hasClickAction()).performClick()
            // Compact 简报 / 记忆 remains on the existing renderer.
            compose.onNodeWithTag("brief-memory-switch-lens", useUnmergedTree = true).assertIsDisplayed()
            compose.onNodeWithTag("brief-memory-switch-frost-rail", useUnmergedTree = true).assertDoesNotExist()
        } finally {
            preferences.edit().remove("dock_frost_enabled").remove("theme_mode").commit()
            DockFrostPreference.init(context)
            ThemeMode.init(context)
        }
    }
}
