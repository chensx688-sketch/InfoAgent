package com.infoagent.ui.messages

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.zIndex
import androidx.compose.ui.test.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.repo.IncomingMessage
import com.infoagent.data.repo.IngestResult
import com.infoagent.data.repo.MessageRepository
import com.infoagent.data.util.DayBoundary
import com.infoagent.ui.memos.LocalMemoEditorHost
import com.infoagent.ui.theme.InfoAgentTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp-xhdpi")
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class MessageSensitiveDialogsUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private lateinit var app: Application
    private lateinit var db: InfoAgentDatabase
    private lateinit var repo: MessageRepository
    private val group = "合成隐私对照群"
    private val start = DayBoundary.dayRange("2026-12-16")[0]

    @Before fun setUp() {
        app = compose.activity.applicationContext as Application
        InfoAgentDatabase.resetSingletonForTest()
        app.deleteDatabase("info_agent.db")
        db = InfoAgentDatabase.get(app)
        repo = MessageRepository(db)
    }

    private suspend fun seed(text: String, min: Long, appSource: String = "wechat"): Long =
        (repo.ingest(IncomingMessage(appSource, group, group, "合成联系人", "IN", "text",
            text, start + min * 60_000L, dedupSalt = "dialogs-$min/$appSource")) as IngestResult.Created).id

    private fun exists(matcher: SemanticsMatcher) =
        compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()

    @Test fun realConversationCopyConfirmationNeverCopiesARecalledOrDeletedBody() {
        val hiddenRecall = "合成已撤回正文"
        val hiddenDelete = "合成已清理正文"
        val retained = "合成未撤回正文"
        val otherApp = "合成另一应用正文"
        val (recall, delete) = runBlocking {
            val a = seed(hiddenRecall, 1)
            val b = seed(hiddenDelete, 2)
            // Store a long, but unmounted early row to make the real confirmation necessary.
            val big = seed("合成占位", 4)
            val sql = db.openHelper.writableDatabase
            sql.execSQL("UPDATE wechat_message SET content = ? WHERE id = ?",
                arrayOf("合成长前段" + "a".repeat(MessageTranscript.MAX_CHARS), big))
            seed(retained, 22)
            seed(otherApp, 23, "qq")
            a to b
        }
        var copied: String? = null
        val vm = MessagesViewModel(app, db) {}
        compose.setContent {
            InfoAgentTheme(darkTheme = true) {
                MessageDetail(vm, group, group, point = null, isGroup = true, onBack = {},
                    onToast = {}, onCopy = { copied = it }, appSource = "wechat", origin = "notification")
            }
        }
        val copyLabel = hasContentDescription("复制本机当天消息")
        compose.waitUntil(15_000) { exists(copyLabel) }
        compose.onAllNodes(copyLabel).filterToOne(hasText("00:22", substring = true)).performClick()
        compose.waitUntil(15_000) { exists(hasText("复制前确认")) }
        assertNull(copied)
        runBlocking {
            repo.markRecalled(recall)
            db.messageDao().deleteById(delete)
            // Keep the safe latest row and let the re-read become small enough to copy whole.
            db.openHelper.writableDatabase.execSQL(
                "DELETE FROM wechat_message WHERE dedup_key = (SELECT dedup_key FROM wechat_message WHERE ts = ? AND app_source = 'wechat')",
                arrayOf(start + 4 * 60_000L),
            )
        }
        compose.onNodeWithText("复制前段").performClick()
        compose.waitUntil(15_000) { copied != null }
        val after = requireNotNull(copied)
        assertTrue(after.contains(retained))
        for (hide in listOf(hiddenRecall, hiddenDelete, otherApp, "合成长前段")) {
            assertFalse(after.contains(hide))
        }
    }

    @Test fun realLongPressConvertDraftHidesOriginalOnRecallButKeepsIndependentTitle() {
        val raw = "合成应该只出现在只读预览"
        val authored = "保留我输入的备注"
        val from = runBlocking { seed(raw, 1) }
        compose.setContent {
            InfoAgentTheme(darkTheme = false) {
                // Robolectric cannot reliably idle the second native Dialog window.
                // Exercise the real long press, MessagesScreen state, form and save callbacks in one root.
                CompositionLocalProvider(LocalMemoEditorHost provides { _, editor ->
                    Box(Modifier.fillMaxSize().zIndex(1f)) { editor() }
                }) { MessagesScreen() }
            }
        }
        compose.waitUntil(15_000) { exists(hasText(group, substring = true) and hasClickAction()) }
        compose.onNode(hasText(group, substring = true) and hasClickAction()).performClick()
        compose.waitUntil(15_000) { exists(hasText(raw) and hasClickAction()) }
        compose.onNode(hasText(raw) and hasClickAction()).performTouchInput { longClick() }
        val convert = compose.onNode(hasText("转为待办") and hasClickAction())
        convert.assertIsDisplayed().performSemanticsAction(SemanticsActions.OnClick) { invoke ->
            assertTrue(invoke())
        }
        val input = hasTestTag("memo-draft")
        val preview = hasTestTag("memo-source-preview")
        try { compose.waitUntil(15_000) { exists(preview and hasText(raw)) } }
        catch (e: ComposeTimeoutException) {
            val roots = compose.onAllNodes(isRoot())
            val tree = roots.fetchSemanticsNodes().indices.joinToString("\n") { roots[it].printToString() }
            throw AssertionError("Synthetic draft failed to become readable:\n" + tree, e)
        }
        compose.onNode(preview).assert(SemanticsMatcher.keyNotDefined(SemanticsActions.CopyText))
        compose.onNode(input).assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("")))
        compose.onNode(input).performTextInput(authored)
        compose.onNodeWithText("保存").assertIsEnabled()
        runBlocking { repo.markRecalled(from) }
        compose.waitUntil(15_000) { !exists(preview) && exists(input and hasText(authored) and !hasText(raw, substring = true)) }
        compose.onNodeWithText("保存").assertIsNotEnabled()
        assertTrue(runBlocking { db.memoDao().anyOpenMemoForMessage(from) == null })
    }
    @Test fun untouchedTitleActuallySavesExactLiveOriginalFromTheRealMessageEntry() {
        val raw = "合成默认来源不需要手填"
        val from = runBlocking { seed(raw, 2) }
        compose.setContent {
            InfoAgentTheme(darkTheme = true) {
                CompositionLocalProvider(LocalMemoEditorHost provides { _, editor ->
                    Box(Modifier.fillMaxSize().zIndex(1f)) { editor() }
                }) { MessagesScreen() }
            }
        }
        compose.waitUntil(15_000) { exists(hasText(group, substring = true) and hasClickAction()) }
        compose.onNode(hasText(group, substring = true) and hasClickAction()).performClick()
        compose.waitUntil(15_000) { exists(hasText(raw) and hasClickAction()) }
        compose.onNode(hasText(raw) and hasClickAction()).performTouchInput { longClick() }
        compose.onNode(hasText("转为待办") and hasClickAction())
            .performSemanticsAction(SemanticsActions.OnClick) { invoke -> assertTrue(invoke()) }
        compose.waitUntil(15_000) { exists(hasTestTag("memo-source-preview") and hasText(raw)) }
        compose.onNodeWithTag("memo-draft")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("")))
        compose.onNodeWithText("保存").assertIsEnabled().performClick()
        compose.waitUntil(15_000) { exists(hasText("已加入临时备忘")) }
        runBlocking {
            val memoId = requireNotNull(db.memoDao().anyOpenMemoForMessage(from))
            assertEquals(raw, db.memoDao().byId(memoId)?.text)
            assertEquals(from, db.memoDao().sourcesOfMemo(memoId).single().msgId)
            assertNull(db.scheduleDao().reminderOfMemo(memoId))
        }
    }

}
