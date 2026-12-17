package com.infoagent.ui.agent

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isOn
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.infoagent.data.db.AiConversationPrivacy
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.repo.IncomingMessage
import com.infoagent.data.repo.MessageRepository
import com.infoagent.ui.theme.InfoAgentTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w320dp-h740dp-xhdpi")
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class AiConversationPrivacyUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Before fun reset() {
        InfoAgentDatabase.resetSingletonForTest()
        compose.activity.applicationContext.deleteDatabase("info_agent.db")
    }

    @Test fun sameNameShowsTwoPrivacyControlsAndDoesNotMuteNotificationCollection() {
        val db = InfoAgentDatabase.get(compose.activity.applicationContext)
        val peer = "合成同名"
        val policy = AiConversationPrivacy(db)
        runBlocking {
            for (source in listOf("wechat", "qq")) {
                MessageRepository(db).ingest(IncomingMessage(source, peer, peer, "合成", "IN", "text",
                    "请把合成图纸发给我", System.currentTimeMillis() - 1000))
            }
        }
        compose.setContent {
            InfoAgentTheme(darkTheme = true) {
                Column(Modifier.verticalScroll(rememberScrollState())) { CaptureScopeSection(LocalContext.current) }
            }
        }
        val entry = "选择要采集的群聊 / 个人（1）"
        compose.waitUntil(15_000) { compose.onAllNodes(hasText(entry)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(entry).performScrollTo().assertIsDisplayed().performClick()
        val wx = "${peer}（微信）仅本地，不进 AI"
        val qq = "${peer}（QQ）仅本地，不进 AI"
        compose.waitUntil(15_000) {
            compose.onAllNodes(hasContentDescription(wx) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription(qq).assertIsOff()
        compose.onNodeWithContentDescription(wx).performScrollTo().assertIsOff().assertIsDisplayed().performClick()
        compose.waitUntil(15_000) { runBlocking { policy.snapshot().rules.singleOrNull()?.localOnly == true } }
        compose.waitUntil(15_000) {
            compose.onAllNodes(hasContentDescription(wx) and isOn()).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription(wx).assertIsOn()
        compose.onNodeWithContentDescription(qq).assertIsOff()
        runBlocking {
            assertEquals(0L, db.messageDao().conversation(peer)?.muted)
            assertEquals("wechat", policy.snapshot().rules.single().appSource)
            assertTrue(db.ftsStore.search("合成图纸").isNotEmpty())
        }
    }

    @Test fun sharedCaptureCanResumeOnlyAfterExplicitTwoAppConfirmation() {
        val db = InfoAgentDatabase.get(compose.activity.applicationContext)
        val name = "确认两边合成同名"
        runBlocking {
            for (app in listOf("wechat", "qq")) {
                MessageRepository(db).ingest(IncomingMessage(app, name, name, "合成发送者", "IN", "text",
                    "请把合成报告发给我", System.currentTimeMillis() - 1000))
            }
            db.messageDao().setConversationMuted(name, 1L)
        }
        compose.setContent {
            InfoAgentTheme(darkTheme = false) {
                Column(Modifier.verticalScroll(rememberScrollState())) { CaptureScopeSection(LocalContext.current) }
            }
        }
        fun waitFor(label: String) = compose.waitUntil(15_000) {
            compose.onAllNodes(hasText(label)).fetchSemanticsNodes().isNotEmpty()
        }
        val group = "选择要采集的群聊 / 个人（1）"
        val resume = "恢复此同名项的微信和 QQ 采集"
        val confirm = "同时恢复两边"
        waitFor(group)
        compose.onNodeWithText(group).performScrollTo().performClick()
        waitFor(resume)
        fun showConfirmation() {
            compose.onNodeWithText(resume).performScrollTo().assertIsDisplayed().performClick()
            waitFor(confirm)
            assertEquals(1L, runBlocking { db.messageDao().conversation(name)?.muted })
        }
        showConfirmation()
        compose.onNodeWithText("取消").performClick()
        assertEquals(1L, runBlocking { db.messageDao().conversation(name)?.muted })
        showConfirmation()
        compose.onNodeWithText(confirm).performClick()
        compose.waitUntil(15_000) { runBlocking { db.messageDao().conversation(name)?.muted == 0L } }
        assertTrue(runBlocking { AiConversationPrivacy(db).snapshot().rules.isEmpty() })
    }

}
