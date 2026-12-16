package com.infoagent.ui.agent

import android.app.Application
import android.app.NotificationManager
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.viewmodel.compose.viewModel
import com.infoagent.ui.theme.InfoAgentTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp-xhdpi")
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class RetiredIslandSettingsUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun captureSettingsDoNotAdvertiseOrSendLegacyIslandTests() {
        val context = compose.activity.applicationContext
        val prefs = context.getSharedPreferences("ui_state", Context.MODE_PRIVATE)
        assertTrue(prefs.edit().putBoolean("island_enabled", true).commit())
        val notificationManager = shadowOf(context.getSystemService(NotificationManager::class.java))
        val previousCount = notificationManager.size()
        compose.setContent {
            InfoAgentTheme(darkTheme = false) {
                SettingsScreen(section = "capture", vm = viewModel())
            }
        }
        compose.onNodeWithText("消息采集").assertIsDisplayed()
        compose.onNodeWithText("测试系统岛").assertDoesNotExist()
        compose.onNodeWithText("岛装饰").assertDoesNotExist()
        compose.onNodeWithText("Live Updates", substring = true).assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(previousCount, notificationManager.size())
            assertTrue(prefs.getBoolean("island_enabled", false))
        }
    }
}
