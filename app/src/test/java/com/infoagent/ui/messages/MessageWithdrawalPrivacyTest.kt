package com.infoagent.ui.messages

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.repo.IncomingMessage
import com.infoagent.data.repo.IngestResult
import com.infoagent.data.repo.MessageRepository
import com.infoagent.ui.theme.InfoAgentTheme
import kotlinx.coroutines.flow.first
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
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp-xhdpi")
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class MessageWithdrawalPrivacyTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private lateinit var db: InfoAgentDatabase
    private lateinit var repo: MessageRepository

    @Before fun setUp() {
        val app = compose.activity.applicationContext
        InfoAgentDatabase.resetSingletonForTest()
        app.deleteDatabase("info_agent.db")
        db = InfoAgentDatabase.get(app)
        repo = MessageRepository(db)
    }

    private val now = System.currentTimeMillis()

    private suspend fun seed(name: String, text: String, step: Long, app: String = "wechat"): Long =
        (repo.ingest(IncomingMessage(app, name, name, "合成联系人", "IN", "text",
            text, now + step, dedupSalt = "$step/$app")) as IngestResult.Created).id

    @Test fun latestRecalledEntryKeepsItsConversationButNeverReturnsBodyFromPreview() = runBlocking {
        val normal = seed("合成项目群", "对照文本保留", 0L)
        val withdrawn = seed("合成项目群", "这一条撤回原文", -120_000)
        val otherSource = seed("合成项目群", "另一来源同名不损失", 120_000, "qq")
        repo.markRecalled(withdrawn)
        val previews = db.messageDao().observeHistoryPreviews().first().associateBy { it.appSource }
        assertEquals(withdrawn, previews.getValue("wechat").latestId)
        assertEquals("", previews.getValue("wechat").content)
        assertEquals("recall", previews.getValue("wechat").msgType)
        assertEquals(otherSource, previews.getValue("qq").latestId)
        assertEquals("另一来源同名不损失", previews.getValue("qq").content)
        assertTrue(repo.deleteMessage(withdrawn))
        assertEquals(normal, db.messageDao().observeHistoryPreviews().first().single { it.appSource == "wechat" }.latestId)
        assertEquals("对照文本保留", db.messageDao().observeHistoryPreviews().first().single { it.appSource == "wechat" }.content)
    }

    @Test fun searchAndNeighborSkipWithdrawnBeforeLimitWithoutDroppingVisibleMatches() = runBlocking {
        val old = seed("合成项目群", "匹配原话留在这里", 0L)
        val secret = seed("合成项目群", "匹配原话这是撤回秘密", 120_000)
        val newest = seed("合成项目群", "合法目标句尾", 240_000)
        val qq = seed("合成项目群", "匹配原话另一应用", 360_000, "qq")
        repo.markRecalled(secret)
        assertEquals(listOf(old), repo.search("匹配原话", limit = 1, appSource = "wechat").map { it.id })
        assertEquals(listOf(qq), repo.search("匹配原话", limit = 1, appSource = "qq").map { it.id })
        assertTrue(repo.search("撤回秘密").isEmpty())
        assertEquals(setOf(old, qq), db.messageDao().observeSearchVisibleIds(listOf(old, qq, secret)).first().toSet())
        val app = compose.activity.applicationContext as Application
        val vm = MessagesViewModel(app)
        assertEquals(setOf(old, qq), vm.visibleOriginalIds(listOf(old, qq, secret)).first().value?.toSet())
        assertEquals(old, vm.watchSearchResults("匹配原话", "wechat").first().single().hit.id)
        assertEquals(old, db.messageDao().messageBefore("合成项目群","wechat","notification",now + 240_000,newest)?.id)
        assertEquals(newest, db.messageDao().messageAfter("合成项目群","wechat","notification",now,old)?.id)
    }

    @Test fun alreadyOpenOriginalAndSearchResultLoseBodyWhenLocallyRecalled() {
        val safe = "合成常规对照消息"
        val raw = "合成撤回唯一词正文"
        val id = runBlocking {
            seed("合成会话", safe, 0L)
            seed("合成会话", raw, 120_000)
        }
        compose.setContent { InfoAgentTheme(darkTheme = false) { MessagesScreen() } }
        compose.waitUntil(15_000) { compose.onAllNodes(hasText("合成会话")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("搜索聊天原话").performClick()
        compose.onNodeWithTag("message-search-field").performTextReplacement("撤回唯一词")
        awaitRenderedSearch { compose.onAllNodes(hasText(raw)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("message-search-hit-$id").assertIsDisplayed().performClick()
        compose.onNodeWithText("消息原话").assertIsDisplayed()
        runBlocking { repo.markRecalled(id) }
        compose.waitUntil(15_000) {
            compose.onAllNodes(hasText(raw, substring = true)).fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithText("这条消息已撤回").assertIsDisplayed()
        compose.onNodeWithText("复制").assertDoesNotExist()
    }

    private fun awaitRenderedSearch(condition: () -> Boolean) {
        try { compose.waitUntil(15_000, condition) }
        catch (e: ComposeTimeoutException) {
            throw AssertionError("Synthetic search UI did not render:\n" + compose.onRoot().printToString(), e)
        }
    }

    @Test fun removingAnAlreadyVisibleSearchHitKeepsTheOtherSourceVisible() {
        val shared = "合成待删除与保留关键字"
        val (deleted, preserved) = runBlocking {
            seed("合成微信会话", shared, 0L) to seed("合成 QQ 会话", shared, 120_000, "qq")
        }
        compose.setContent { InfoAgentTheme(darkTheme = true) { MessagesScreen() } }
        compose.waitUntil(15_000) { compose.onAllNodes(hasText("合成微信会话")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("搜索聊天原话").performClick()
        compose.onNodeWithTag("message-search-field").performTextReplacement("待删除与保留")
        val removedTag = "message-search-hit-$deleted"
        val safeTag = "message-search-hit-$preserved"
        awaitRenderedSearch {
            compose.onAllNodes(androidx.compose.ui.test.hasTestTag(removedTag)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag(safeTag).assertIsDisplayed()
        assertTrue(runBlocking { repo.deleteMessage(deleted) })
        compose.waitUntil(15_000) {
            compose.onAllNodes(androidx.compose.ui.test.hasTestTag(removedTag)).fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithTag(safeTag).assertIsDisplayed()
    }
}
