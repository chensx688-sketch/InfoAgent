package com.infoagent.ui.nav
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.zIndex
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.MemoItemEntity
import com.infoagent.data.db.MemoSourceEntity
import com.infoagent.data.db.WechatMessageEntity
import com.infoagent.data.util.DayBoundary
import com.infoagent.ui.memos.LocalMemoEditorHost
import com.infoagent.ui.theme.InfoAgentTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp-xhdpi")
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class WorkspaceFlowUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun waitFor(text: String) = compose.waitUntil(timeoutMillis = 15_000) {
        compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
    }

    @Test fun todayManualAddAndMessagesAndSettingsUseTheRealHost() {
        val db = InfoAgentDatabase.get(compose.activity.applicationContext)
        val day = DayBoundary.today()
        val now = System.currentTimeMillis()
        runBlocking {
            db.memoDao().insert(
                MemoItemEntity(kind = "TEMP", text = "样例优先事项", sortOrder = 1, cycleDate = day,
                    assignedTime = now + 10 * 60_000, createdAt = now, updatedAt = now),
            )
        }
        compose.setContent {
            InfoAgentTheme(darkTheme = true) {
                // Robolectric cannot idle a second Android dialog window; keep the app's real
                // editor and save callback but host the form in the same Compose root.
                CompositionLocalProvider(LocalMemoEditorHost provides { _, editor ->
                    Box(Modifier.fillMaxSize().zIndex(1f)) { editor() }
                }) { AppNavHost() }
            }
        }
        waitFor("样例优先事项")
        compose.onNodeWithText("样例优先事项").assertIsDisplayed()
        compose.onNodeWithContentDescription("添加待办").performClick()
        compose.onAllNodes(hasSetTextAction())[0].performTextReplacement("手工录入路径检查")
        compose.onNodeWithText("保存").performClick()
        waitFor("手工录入路径检查")
        val saved = runBlocking { db.memoDao().list(day, "TEMP").single { it.text == "手工录入路径检查" } }
        assertEquals("MANUAL", saved.origin)
        assertNull(saved.assignedTime)

        val dock = compose.onNodeWithTag("liquid-dock")
        dock.performTouchInput {
            down(centerLeft + Offset(width * 0.17f, 0f))
            moveTo(centerLeft + Offset(width * 0.50f, 0f))
        }
        // During preview it is not a committed selection; the dock owns selected semantics.
        compose.onNode(hasText("今日") and hasClickAction()).assertIsSelected()
        dock.performTouchInput { up() }
        compose.onNode(hasText("消息") and hasClickAction()).assertIsSelected()
        compose.onNodeWithContentDescription("设置").performClick()
        waitFor("备份与回收站")
        compose.onNodeWithText("备份与回收站").assertIsDisplayed()
        compose.onNodeWithContentDescription("返回").performClick()
        compose.onNodeWithTag("liquid-dock").assertIsDisplayed()
    }
    @Test fun lightTodayShowsCompactActionsAndRankedLeadOnTheRealHost() {
        val db = InfoAgentDatabase.get(compose.activity.applicationContext)
        val day = DayBoundary.today()
        val now = System.currentTimeMillis()
        runBlocking {
            db.memoDao().insert(MemoItemEntity(kind = "TEMP", text = "光色样例首项", sortOrder = 1,
                cycleDate = day, assignedTime = now + 5 * 60_000, createdAt = now, updatedAt = now))
            db.memoDao().insert(MemoItemEntity(kind = "TEMP", text = "光色样例次项", sortOrder = 2,
                cycleDate = day, createdAt = now, updatedAt = now))
        }
        compose.setContent {
            InfoAgentTheme(darkTheme = false) {
                CompositionLocalProvider(LocalMemoEditorHost provides { _, editor ->
                    Box(Modifier.fillMaxSize().zIndex(1f)) { editor() }
                }) { AppNavHost() }
            }
        }
        waitFor("光色样例首项")
        compose.onNodeWithText("全部备忘").assertIsDisplayed()
        compose.onNodeWithText("收录 0").assertIsDisplayed()
        val lead = compose.onNodeWithText("光色样例首项").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val next = compose.onNodeWithText("光色样例次项").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(lead.top < next.top)
        compose.onNodeWithContentDescription("添加待办").performClick()
        waitFor("添加今日待办")
        compose.onNodeWithText("取消").performClick()
    }

    @Test fun savedAiAndManualMemosOpenInsideTheTodayWorkspace() {
        val db = InfoAgentDatabase.get(compose.activity.applicationContext)
        val day = DayBoundary.today()
        val now = System.currentTimeMillis()
        val todayCutoff = DayBoundary.dayRange(day)[1]
        runBlocking {
            val message = db.messageDao().insert(WechatMessageEntity(
                peerId = "synthetic-source", direction = "IN", msgType = "TEXT",
                content = "真实存储测试，不带任何个人信息", ts = now, firstTs = now, lastTs = now,
                dedupKey = "today-inline-memo-source",
            ))
            val memo = db.memoDao().insert(MemoItemEntity(kind = "TEMP", text = "已写入的 AI 备忘", origin = "AI",
                sortOrder = 1, cycleDate = day, assignedTime = todayCutoff + 60_000,
                sourceMsgId = message, createdAt = now, updatedAt = now))
            db.memoDao().insertSource(MemoSourceEntity(memoId = memo, msgId = message))
            db.memoDao().insert(MemoItemEntity(kind = "TEMP", text = "今日手写备忘", origin = "MANUAL",
                sortOrder = 2, cycleDate = day, createdAt = now, updatedAt = now))
        }
        compose.setContent { InfoAgentTheme(darkTheme = false) { AppNavHost() } }
        waitFor("今日手写备忘")
        waitFor("已写入的 AI 备忘")
        compose.onNodeWithText("已写入的 AI 备忘").assertIsDisplayed()
        // Opening from Today keeps the bottom tab selected and reads the persisted memo list.
        compose.onNodeWithText("全部备忘").assertIsDisplayed().performClick()
        waitFor("已写入的 AI 备忘")
        compose.onNodeWithTag("today-inline-memos").assertIsDisplayed()
        compose.onNode(hasText("今日") and hasClickAction()).assertIsSelected()
        compose.onNodeWithText("已写入的 AI 备忘").assertIsDisplayed()
        // Other real-host tests may leave rows in this Robolectric singleton; validate only
        // the two unique fixtures while still reading the same production Room DAO.
        val saved = runBlocking { db.memoDao().list(day, "TEMP").associateBy { it.text } }
        assertEquals("AI", saved.getValue("已写入的 AI 备忘").origin)
        assertEquals("MANUAL", saved.getValue("今日手写备忘").origin)
        assertEquals(todayCutoff + 60_000, saved.getValue("已写入的 AI 备忘").assignedTime)
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitFor("今日手写备忘")
        compose.onNodeWithTag("today-inline-memos").assertDoesNotExist()
        compose.onNodeWithText("全部备忘").assertIsDisplayed()
    }


    @Test fun fullMemosShowsAndEditsDatedTaskFromPreviousCycleWithoutChangingDeadline() {
        val db = InfoAgentDatabase.get(compose.activity.applicationContext)
        val day = DayBoundary.today()
        val tomorrow = DayBoundary.shift(day, 1)
        val deadline = DayBoundary.dayRange(tomorrow)[0] + 12 * 60 * 60_000L + 34_000L
        val previous = DayBoundary.shift(day, -1)
        val label = "跨日合成任务"
        val (id, expectedPending) = runBlocking {
            val dao = db.memoDao()
            val fixture = dao.insert(MemoItemEntity(kind = "TEMP", text = label, sortOrder = 7, cycleDate = previous,
                assignedTime = deadline, createdAt = 123, updatedAt = 123, origin = "AI"))
            // Include other fixtures if this Robolectric instance shares a synthetic DB.
            val current = dao.list(day, "DAILY") + dao.listKind("STAGE") + dao.list(day, "TEMP")
            fixture to (current.count { it.done == 0L } + dao.observeCrossDayDatedTemp(day).first().size)
        }
        compose.setContent {
            InfoAgentTheme(darkTheme = true) {
                CompositionLocalProvider(LocalMemoEditorHost provides { _, editor ->
                    Box(Modifier.fillMaxSize().zIndex(1f)) { editor() }
                }) { AppNavHost() }
            }
        }
        compose.onNodeWithText("全部备忘").assertIsDisplayed().performClick()
        compose.onNodeWithTag("today-inline-memos").assertIsDisplayed()
        val pendingLabel = "待处理 $expectedPending 件"
        waitFor(pendingLabel)
        compose.onNodeWithText(pendingLabel).assertIsDisplayed()
        val memoList = SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex) and
            hasAnyAncestor(hasTestTag("today-inline-memos"))
        compose.onNode(memoList).performScrollToNode(hasText(label))
        compose.onNodeWithText("跨日待办").assertIsDisplayed()
        compose.onNodeWithText("$tomorrow 12:00", substring = true).assertIsDisplayed()
        // Exercise the same accessible edit action as the row tap, not the nested checkbox
        // or its confirmation control when the list was scrolled under the floating dock.
        val editsMemo = SemanticsMatcher("memo row edit") {
            SemanticsActions.OnClick in it.config && it.config[SemanticsActions.OnClick].label == "编辑备忘"
        }
        compose.onNode(hasText(label) and editsMemo).assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick) { it.invoke() }
        compose.waitUntil(timeoutMillis = 15_000) {
            compose.onAllNodes(hasTestTag("memo-draft")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("memo-draft").performTextReplacement("跨日合成任务改名")
        compose.onNodeWithText("保存").performClick()
        waitFor("跨日合成任务改名")
        val saved = runBlocking { db.memoDao().byId(id)!! }
        assertEquals(deadline, saved.assignedTime)
        assertEquals(previous, saved.cycleDate)
        assertEquals(123L, saved.createdAt)
        assertEquals(7L, saved.sortOrder)
    }

}
