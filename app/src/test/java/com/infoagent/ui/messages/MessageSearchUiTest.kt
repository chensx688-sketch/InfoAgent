package com.infoagent.ui.messages

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.Density
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.repo.IncomingMessage
import com.infoagent.data.repo.IngestResult
import com.infoagent.data.repo.MessageRepository
import com.infoagent.ui.design.WorkspaceToolbarAction
import com.infoagent.ui.theme.InfoAgentTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w320dp-h740dp-xhdpi")
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class MessageSearchUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun compactToolbarKeepsFirstConversationAndSearchAndRealMenuActionsUsable() {
        val context = compose.activity.applicationContext
        InfoAgentDatabase.resetSingletonForTest()
        context.deleteDatabase("info_agent.db")
        val db = InfoAgentDatabase.get(context)
        val peer = "合成实训会话"
        val text = "请把测量验收记录发给我"
        val (wechatId, qqId) = runBlocking {
            val repo = MessageRepository(db)
            val now = System.currentTimeMillis()
            val message = repo.ingest(IncomingMessage(
                "wechat", peer, peer, "合成老师", "IN", "text", text, now,
            )) as IngestResult.Created
            val qq = repo.ingest(IncomingMessage(
                "qq", "合成QQ会话", "合成QQ会话", "合成同学", "IN", "text", text, now - 120_000,
            )) as IngestResult.Created
            db.messageDao().updateFlagged(message.id, 2L)
            message.id to qq.id
        }
        val dark = mutableStateOf(false)
        var settingsActions = 0
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.5f)) {
                InfoAgentTheme(darkTheme = dark.value) {
                    MessagesScreen(
                        headerActions = {
                            WorkspaceToolbarAction("设置", onClick = { settingsActions++ }) {
                                Icon(Icons.Outlined.Settings, contentDescription = null)
                            }
                        },
                        onToggleAppearance = { dark.value = !dark.value },
                        darkAppearance = dark.value,
                    )
                }
            }
        }
        fun await(text: String) = compose.waitUntil(15_000) {
            compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
        }
        fun more() = compose.onNodeWithContentDescription("更多操作")
        fun search() = compose.onNodeWithContentDescription("搜索聊天原话")
        fun assertToolbarFits() {
            compose.onNodeWithText("消息").assertIsDisplayed()
            compose.onNodeWithText(peer).assertIsDisplayed()
            val searchBounds = search().assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val moreBounds = more().assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val settingsBounds = compose.onNodeWithContentDescription("设置").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue(searchBounds.right <= moreBounds.left && moreBounds.right <= settingsBounds.left)
            compose.onNodeWithText("手动导入").assertDoesNotExist()
        }
        await(peer)
        assertToolbarFits()
        compose.onNodeWithContentDescription("设置").performClick()
        assertEquals(1, settingsActions)

        search().performClick()
        val field = compose.onNodeWithTag("message-search-field")
        field.assertIsDisplayed().assertIsFocused()
        field.performTextReplacement("测量")
        val exactWechat = "message-search-hit-$wechatId"
        val exactQq = "message-search-hit-$qqId"
        compose.waitUntil(15_000) { compose.onAllNodes(androidx.compose.ui.test.hasTestTag(exactWechat)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag(exactWechat).assertIsDisplayed()
        compose.onNodeWithTag(exactQq).assertIsDisplayed()
        compose.onNodeWithContentDescription("搜索来源：全部来源").performClick()
        compose.onNodeWithText("微信").performClick()
        compose.onNodeWithContentDescription("搜索来源：微信").assertIsDisplayed()
        // A transient loading frame has neither result and is not a completed filter response.
        compose.waitUntil(15_000) {
            compose.onNodeWithTag(exactWechat).isDisplayed() &&
                compose.onAllNodes(androidx.compose.ui.test.hasTestTag(exactQq)).fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithTag(exactWechat).assertIsDisplayed()
        compose.onNodeWithContentDescription("清除搜索").assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription("清除搜索").assertDoesNotExist()
        compose.onNodeWithText("取消").performClick()
        field.assertDoesNotExist()
        assertToolbarFits()

        more().performClick()
        compose.onNodeWithText("手动导入").performClick()
        compose.onNodeWithText("导入消息").assertIsDisplayed()
        compose.onNodeWithText("取消").performClick()

        more().performClick()
        compose.onNodeWithText("已标记").performClick()
        await(text)
        compose.onNodeWithText(text).assertIsDisplayed()
        more().performClick()
        compose.onNodeWithText("全部").performClick()
        await(peer)

        more().performClick()
        compose.onNodeWithText("切换到深色").performClick()
        assertTrue(dark.value)
        assertToolbarFits()
    }
}