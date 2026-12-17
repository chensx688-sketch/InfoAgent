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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.zIndex
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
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
class WorkspaceFlowUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Before fun resetSyntheticDatabase() {
        InfoAgentDatabase.resetSingletonForTest()
        compose.activity.applicationContext.deleteDatabase("info_agent.db")
    }

    private fun submitMemoDraft(text: String) {
        compose.onNodeWithTag("memo-draft").assertIsDisplayed().performTextReplacement(text)
        compose.onNode(hasText("保存") and hasClickAction()).assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick) { assertTrue(it.invoke()) }
    }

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
        val createdLabel = "手工录入路径检查"
        submitMemoDraft(createdLabel)
        compose.waitUntil(15_000) {
            runBlocking { db.memoDao().list(day, "TEMP").any { it.text == createdLabel } }
        }
        val todayList = SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex)
        compose.onNode(todayList).performScrollToNode(hasText(createdLabel))
        compose.onNodeWithText(createdLabel).assertIsDisplayed()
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
        compose.onNode(hasText("收录", substring = true)).assertDoesNotExist()
        val lead = compose.onNodeWithText("光色样例首项").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val next = compose.onNodeWithText("光色样例次项").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(lead.top < next.top)
        compose.onNodeWithContentDescription("添加待办").performClick()
        waitFor("添加今日待办")
        compose.onNodeWithText("取消").performClick()
    }

    @Test fun savedAiAndManualMemosOpenInTheCommonMemoDestination() {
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
        compose.setContent {
            val density = androidx.compose.ui.platform.LocalDensity.current.density
            CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides
                androidx.compose.ui.unit.Density(density, fontScale = 1.35f)) {
                InfoAgentTheme(darkTheme = false) {
                    Box(Modifier.width(320.dp).fillMaxHeight()) { AppNavHost() }
                }
            }
        }
        waitFor("今日手写备忘")
        waitFor("已写入的 AI 备忘")
        compose.onNodeWithText("已写入的 AI 备忘").assertIsDisplayed()
        compose.onNodeWithTag("today-memos-shelf").assertIsDisplayed()
        compose.onNodeWithText("今日手写备忘").assertIsDisplayed()
        compose.onNode(hasText("收录", substring = true)).assertDoesNotExist()
        compose.onNodeWithText("今日手写备忘").performClick()
        waitFor("待办详情")
        compose.onNodeWithText("今日手写备忘").assertIsDisplayed()
        compose.onNodeWithContentDescription("返回").performClick()
        waitFor("全部备忘")
        // Opening from Today keeps the bottom tab selected and reads the persisted memo list.
        compose.onNodeWithText("全部备忘").assertIsDisplayed().performClick()
        waitFor("已写入的 AI 备忘")
        compose.onNodeWithTag("memo-library").assertIsDisplayed()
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
        compose.onNodeWithTag("memo-library").assertDoesNotExist()
        compose.onNodeWithText("全部备忘").assertIsDisplayed()
        compose.onNode(hasText("消息") and hasClickAction()).performClick()
        compose.onNodeWithContentDescription("更多操作").performClick()
        compose.onNodeWithText("采集与 AI").performClick()
        waitFor("去备忘")
        compose.onNodeWithText("去备忘").performClick()
        compose.onNodeWithTag("memo-library").assertIsDisplayed()
        compose.onNode(hasText("消息") and hasClickAction()).assertIsSelected()
        compose.onNodeWithText("仅 AI 整理").assertIsDisplayed()
        compose.onNodeWithContentDescription("返回").performClick()
        waitFor("去备忘")
        compose.onNodeWithTag("memo-library").assertDoesNotExist()
        compose.onNode(hasText("消息") and hasClickAction()).assertIsSelected()
    }


    @Test fun emptyTodayShelfStillFitsPrimaryActionsAtLargeDarkText() {
        val db = InfoAgentDatabase.get(compose.activity.applicationContext)
        // Robolectric Application only; ensure this fixture is truly empty even if another
        // test's synthetic database is still open in the same JVM.
        runBlocking(kotlinx.coroutines.Dispatchers.IO) { db.clearAllTables() }
        compose.setContent {
            val density = androidx.compose.ui.platform.LocalDensity.current.density
            CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides
                androidx.compose.ui.unit.Density(density, fontScale = 1.5f)) {
                InfoAgentTheme(darkTheme = true) {
                    Box(Modifier.width(320.dp).fillMaxHeight()) { AppNavHost() }
                }
            }
        }
        waitFor("今天还没有待办，可以手动添加。")
        compose.onNodeWithTag("today-memos-shelf").assertIsDisplayed()
        val all = compose.onNodeWithText("全部备忘").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val add = compose.onNodeWithContentDescription("添加待办").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(all.right <= add.left)
        assertTrue(add.height >= 48f)
        compose.onNode(hasText("收录", substring = true)).assertDoesNotExist()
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
            fixture to (current.count { it.done == 0L } + dao.observeCrossDayOpenTemp(day).first().size)
        }
        compose.setContent {
            InfoAgentTheme(darkTheme = true) {
                CompositionLocalProvider(LocalMemoEditorHost provides { _, editor ->
                    Box(Modifier.fillMaxSize().zIndex(1f)) { editor() }
                }) { AppNavHost() }
            }
        }
        openMemoShelfAfterFirstLayout()
        compose.onNodeWithTag("memo-library").assertIsDisplayed()
        val pendingLabel = "待处理 $expectedPending 件"
        waitFor(pendingLabel)
        compose.onNodeWithText(pendingLabel).assertIsDisplayed()
        val memoList = SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex) and
            hasAnyAncestor(hasTestTag("memo-library"))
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
        val renamed = "跨日合成任务改名"
        submitMemoDraft(renamed)
        compose.waitUntil(15_000) { runBlocking { db.memoDao().byId(id)?.text == renamed } }
        compose.onNode(memoList).performScrollToNode(hasText(renamed))
        compose.onNodeWithText(renamed).assertIsDisplayed()
        val saved = runBlocking { db.memoDao().byId(id)!! }
        assertEquals(deadline, saved.assignedTime)
        assertEquals(previous, saved.cycleDate)
        assertEquals(123L, saved.createdAt)
        assertEquals(7L, saved.sortOrder)
    }

    @Test
    @Config(qualifiers = "w320dp-h700dp-xhdpi")
    fun memoLibraryEntryCanBeTouchedAtLargeFontWithoutScrollingToday() {
        val db = InfoAgentDatabase.get(compose.activity.applicationContext)
        val day = DayBoundary.today()
        val now = System.currentTimeMillis()
        runBlocking {
            db.memoDao().insert(MemoItemEntity(kind = "TEMP", text = "窄屏合成备忘",
                sortOrder = 1, cycleDate = day, createdAt = now, updatedAt = now))
        }
        compose.setContent {
            val base = androidx.compose.ui.platform.LocalDensity.current
            CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides
                androidx.compose.ui.unit.Density(base.density, 1.35f)) {
                InfoAgentTheme(darkTheme = false) { AppNavHost() }
            }
        }
        openMemoShelfAfterFirstLayout()
        compose.onNodeWithTag("memo-library").assertIsDisplayed()
    }

    private fun openMemoShelfAfterFirstLayout() {
        val allMemos = compose.onNode(hasText("全部备忘") and hasClickAction() and
            hasAnyAncestor(hasTestTag("today-memos-shelf")))
        compose.waitUntil(15_000) { allMemos.isDisplayed() }
        val destinationVisible = allMemos.fetchSemanticsNode().boundsInRoot
        val dockTop = compose.onNodeWithTag("liquid-dock").fetchSemanticsNode().boundsInRoot.top
        assertTrue("Memo entry should stay above the dock on Today without a swipe",
            destinationVisible.bottom < dockTop)
        allMemos.performTouchInput { click(center) }
        compose.waitUntil(15_000) { compose.onNodeWithTag("memo-library").isDisplayed() }
    }

    @Test fun settingsBackStaysLeadingAndUsesTheSameStackAsSystemBack() {
        compose.setContent {
            val density = androidx.compose.ui.platform.LocalDensity.current.density
            CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides
                androidx.compose.ui.unit.Density(density, 1.25f)) {
                InfoAgentTheme(darkTheme = true) { AppNavHost() }
            }
        }
        compose.onNodeWithContentDescription("设置").performClick()
        waitFor("消息采集")
        fun verifyLeading(title: String) {
            val back = compose.onNodeWithContentDescription("返回").assertIsDisplayed()
                .fetchSemanticsNode().boundsInRoot
            val heading = compose.onNodeWithText(title).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue(back.right <= heading.left)
        }
        verifyLeading("设置")
        compose.onNodeWithText("消息采集").performClick()
        waitFor("权限状态")
        verifyLeading("消息采集")
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitFor("备份与回收站")
        verifyLeading("设置")
        compose.onNodeWithContentDescription("返回").performClick()
        compose.onNodeWithTag("liquid-dock").assertIsDisplayed()
    }
    @Test fun memoShortcutOpensCanonicalMemoryAndPreservesRoomActions() {
        val db = InfoAgentDatabase.get(compose.activity.applicationContext)
        val label = "独立合成长久记忆"
        val id = runBlocking {
            db.memoryDao().insertFact(com.infoagent.data.db.MemoryFactEntity(
                category = "HABIT", subject = "synthetic-memory24", factText = label, confidence = 70,
                evidenceCount = 1, status = "ACTIVE", sourceRefs = "user", createdAt = 1L, updatedAt = 1L,
            ))
        }
        compose.setContent { InfoAgentTheme(darkTheme = false) { AppNavHost(startRoute = "memos") } }
        val memos = SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex) and
            hasAnyAncestor(hasTestTag("memo-library"))
        compose.onNode(memos).performScrollToNode(hasText("管理长期记忆"))
        compose.onNodeWithText("管理长期记忆").performClick()
        val memory = compose.onNodeWithTag("memory-list")
        // This fixture has exactly one first-screen memory. Wait for its initial Room emission,
        // not merely the navigation container's first empty/loading frame.
        waitFor(label)
        memory.performScrollToNode(hasText(label))
        compose.onNodeWithText("有用").performClick()
        compose.waitUntil(15_000) { runBlocking { db.memoryDao().factById(id)?.feedbackSum == 2L } }
        compose.onNodeWithText("标为过期").performClick()
        compose.waitUntil(15_000) { runBlocking { db.memoryDao().factById(id)?.validTo != null } }
        // Room commits before its Flow has delivered the new list to Compose.
        compose.waitUntil(15_000) { compose.onAllNodes(hasText("标为过期")).fetchSemanticsNodes().isEmpty() }
        memory.performScrollToNode(hasText("历史记录"))
        compose.onNodeWithText("历史记录").assertIsDisplayed()
        memory.performScrollToNode(hasText("恢复有效"))
        compose.onNodeWithText("恢复有效").performClick()
        compose.waitUntil(15_000) { runBlocking { db.memoryDao().factById(id)?.validTo == null } }
        assertEquals("ACTIVE", runBlocking { db.memoryDao().factById(id)?.status })
        compose.onNodeWithContentDescription("返回").performClick()
        compose.onNodeWithTag("memo-library").assertIsDisplayed()
    }

    @Test fun todayCalendarKeepsTheDraftAndPersistsTomorrowWithoutAReminder() {
        val db = InfoAgentDatabase.get(compose.activity.applicationContext)
        val tomorrow = DayBoundary.shift(DayBoundary.today(), 1)
        val label = "合成：只选明天、不设提醒"
        compose.setContent {
            InfoAgentTheme(darkTheme = false) {
                CompositionLocalProvider(
                    LocalMemoEditorHost provides { _, editor ->
                        Box(Modifier.fillMaxSize().zIndex(1f)) { editor() }
                    },
                    com.infoagent.ui.memos.LocalMemoCalendar provides { _, _, picked ->
                        picked(java.time.LocalDate.parse(tomorrow))
                    },
                ) { AppNavHost() }
            }
        }
        compose.waitUntil(15_000) {
            compose.onAllNodes(androidx.compose.ui.test.hasContentDescription("添加待办")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription("添加待办").assertIsDisplayed().performClick()
        compose.onNodeWithTag("memo-draft").performTextReplacement(label)
        compose.onNodeWithText("待办日期：${DayBoundary.today()}").performClick()
        compose.onNodeWithText("待办日期：$tomorrow").assertIsDisplayed()
        compose.onNodeWithText("提醒：不提醒").assertIsDisplayed()
        compose.onNodeWithText("保存").performClick()
        compose.waitUntil(15_000) {
            runBlocking { db.memoDao().list(tomorrow, "TEMP").any { it.text == label } }
        }
        val memo = runBlocking { db.memoDao().list(tomorrow, "TEMP").single { it.text == label } }
        assertNull(memo.assignedTime)
        assertEquals(-1, memo.reminderLeadMinutes)
        assertNull(runBlocking { db.scheduleDao().reminderOfMemo(memo.id) })
        compose.onNodeWithText("全部备忘").performClick()
        val futureList = SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex) and
            hasAnyAncestor(hasTestTag("memo-library"))
        compose.onNode(futureList).performScrollToNode(hasText(label))
        compose.onNodeWithText(label).assertIsDisplayed()
    }
}
