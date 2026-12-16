package com.infoagent.ui.messages

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import com.infoagent.ui.theme.InfoAgentTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp-xhdpi")
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class MessageSearchUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun deliberateSearchFocusesImmediatelyAndClearAndCancelAreDiscoverable() {
        compose.setContent { InfoAgentTheme(darkTheme = false) { MessagesScreen() } }
        compose.onNodeWithText("消息").assertIsDisplayed()
        compose.onNodeWithContentDescription("搜索聊天原话").performClick()
        val field = compose.onNodeWithTag("message-search-field")
        field.assertIsDisplayed().assertIsFocused()
        field.performTextReplacement("synthetic-acceptance")
        compose.onNodeWithContentDescription("清除搜索").assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription("清除搜索").assertDoesNotExist()
        compose.onNodeWithText("取消").performClick()
        field.assertDoesNotExist()
        compose.onNodeWithText("消息").assertIsDisplayed()
        compose.onNodeWithContentDescription("手动导入").assertIsDisplayed()
    }
}
