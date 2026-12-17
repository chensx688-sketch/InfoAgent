package com.infoagent.ui.agent

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.zIndex
import com.infoagent.data.db.BriefSliceEntity
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.repo.MemoRepository
import com.infoagent.data.util.DayBoundary
import com.infoagent.ui.memos.LocalMemoEditorHost
import com.infoagent.ui.nav.AppNavHost
import com.infoagent.ui.nav.DeepLink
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
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp-xhdpi")
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class BriefMemoLinkUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val day = DayBoundary.today()
    private val payload = """{"window":"MORNING","generated_at":"2026-12-16T10:00:00+08:00",
        "wechat_points":[],"memo_status":{"done":0,"pending_daily":[],"pending_temp":[]},
        "plan":{"timeline":[]},"recommendations":[{"text":"草稿标题","reason":"合成建议"}]}"""
    private lateinit var db: InfoAgentDatabase
    private var sliceId = 0L

    @Before fun setup() {
        val context = compose.activity.applicationContext
        InfoAgentDatabase.resetSingletonForTest()
        context.deleteDatabase("info_agent.db")
        db = InfoAgentDatabase.get(context)
        val now = System.currentTimeMillis()
        sliceId = runBlocking {
            db.briefSliceDao().insert(BriefSliceEntity(bizDate = day, seq = 1, trigger = "MORNING",
                fromTs = now - 1000, toTs = now, payloadJson = payload, state = "OK", createdAt = now))
        }
    }

    private fun show(link: DeepLink?) {
        compose.setContent {
            InfoAgentTheme(darkTheme = true) {
                // Use the production form in one root, as in WorkspaceFlowUiTest.
                CompositionLocalProvider(LocalMemoEditorHost provides { _, editor ->
                    Box(Modifier.fillMaxSize().zIndex(1f)) { editor() }
                }) { AppNavHost(startRoute = if (link == null) "agent" else "today", deepLink = link) }
            }
        }
    }

    private fun awaitAction(text: String) {
        val matcher = hasText(text) and hasClickAction()
        compose.waitUntil(15_000) { compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun tap(text: String) {
        awaitAction(text)
        val matcher = hasText(text) and hasClickAction()
        val list = compose.onNodeWithTag("brief-timeline-list")
        list.performScrollToNode(matcher)
        val action = compose.onNode(matcher)
        val dockTop = compose.onNodeWithTag("liquid-dock").fetchSemanticsNode().boundsInRoot.top
        val bottom = action.fetchSemanticsNode().boundsInRoot.bottom
        if (bottom >= dockTop) list.performSemanticsAction(SemanticsActions.ScrollBy) { scroll ->
            assertTrue(scroll(0f, bottom - dockTop + 64))
        }
        action.assertIsDisplayed().performClick()
    }

    @Test fun notificationEntryCreatesEditedMemoAndReopensExactTask() {
        val unrelated = runBlocking { MemoRepository(db).add("TEMP", "草稿标题") }
        show(DeepLink(sliceId, day, 42))
        tap("转为待办")
        awaitAction("保存")
        compose.onNodeWithTag("memo-draft").assertIsDisplayed().performTextReplacement("只打开我编辑的待办")
        compose.onNode(hasText("保存") and hasClickAction()).assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick) { assertTrue(it.invoke()) }
        tap("查看待办")
        awaitAction("编辑待办")
        compose.onNodeWithTag("exact-memo-detail").assertIsDisplayed()
        compose.onNodeWithText("只打开我编辑的待办").assertIsDisplayed()
        compose.onNodeWithText("标为完成").performClick()
        awaitAction("恢复为未完成")
        runBlocking {
            val rows = MemoRepository(db).temp()
            assertEquals(2, rows.size)
            assertEquals(0L, db.memoDao().byId(unrelated)?.done)
            assertEquals(1L, rows.single { it.id != unrelated }.done)
        }
    }

    @Test fun ordinaryTabReopensExistingTaskAfterEditingAndHandlesRemoval() {
        val memo = runBlocking {
            val service = BriefSuggestionMemo(db)
            requireNotNull(service.save(requireNotNull(service.prepare(sliceId, payload, 0)), "已保存"))
                .also { MemoRepository(db).updateText(it, "后来修改的新标题", null) }
        }
        show(null)
        tap("展开依据与原话")
        tap("查看待办")
        awaitAction("编辑待办")
        compose.onNodeWithText("后来修改的新标题").assertIsDisplayed()
        runBlocking { assertTrue(MemoRepository(db).delete(memo)) }
        awaitAction("查看全部备忘")
        compose.onNodeWithText("找不到这条待办").assertIsDisplayed()
        compose.onNodeWithText("编辑待办").assertDoesNotExist()
    }
}
