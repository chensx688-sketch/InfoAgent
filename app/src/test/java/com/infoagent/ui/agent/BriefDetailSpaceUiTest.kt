package com.infoagent.ui.agent

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.infoagent.InfoAgentAppUi
import com.infoagent.data.db.BriefSliceEntity
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.WechatMessageEntity
import com.infoagent.data.util.DayBoundary
import com.infoagent.ui.nav.DeepLink
import com.infoagent.ui.theme.InfoAgentTheme
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w320dp-h740dp-xhdpi")
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class BriefDetailSpaceUiTest {
    @org.junit.Before
    fun resetTestDatabase() {
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<Application>()
        InfoAgentDatabase.resetSingletonForTest()
        app.deleteDatabase("info_agent.db")
    }

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun normalBriefPageShowsReadableConversationAndPointCounts() {
        val db = InfoAgentDatabase.get(compose.activity.applicationContext)
        val now = System.currentTimeMillis()
        runBlocking {
            db.briefSliceDao().insert(BriefSliceEntity(
                bizDate = DayBoundary.today(), trigger = "MORNING", seq = 1, fromTs = now - 1000, toTs = now,
                state = "OK", createdAt = now, newCount = 3,
                payloadJson = """
                    {"advice":[],"wechat_points":[
                     {"conv":"合成会话甲","point":"合成要点甲"},
                     {"conv":"合成会话甲","point":"合成要点乙"},
                     {"conv":"合成会话乙","point":"合成要点丙"}],
                     "memo_status":{"done":0},"plan":{"timeline":[]}}
                """.trimIndent(),
            ))
        }
        compose.setContent { InfoAgentTheme(darkTheme = false) { InfoAgentAppUi() } }
        compose.onNode(hasText("简报") and hasClickAction() and hasAnyAncestor(hasTestTag("liquid-dock"))).performClick()
        val heading = hasText("消息节奏")
        compose.waitUntil(15_000) {
            compose.onAllNodes(hasText("简报条目")).fetchSemanticsNodes().isNotEmpty()
        }
        val timeline = compose.onNodeWithTag("brief-timeline-list")
        val expand = hasText("展开依据与原话") and hasClickAction()
        timeline.performScrollToNode(expand)
        compose.onNode(expand).assertIsDisplayed().performClick()
        compose.waitUntil(15_000) {
            compose.onAllNodes(heading).fetchSemanticsNodes().isNotEmpty()
        }
        timeline.performScrollToNode(heading)
        compose.onNodeWithText("本窗口 2 个会话 · 3 条要点", substring = true).assertIsDisplayed()
        compose.onNodeWithText("LensCounters(", substring = true).assertDoesNotExist()
    }

    @Test fun realNotificationDestinationOpensCitedOriginalAtLargeFont() {
        val db = InfoAgentDatabase.get(compose.activity.applicationContext)
        val day = DayBoundary.today()
        val now = System.currentTimeMillis()
        val text = "合成原话：实训手簿请在下一节课提交"
        val evidenceId = runBlocking {
            db.messageDao().insert(WechatMessageEntity(
                peerId = "brief-fixture", peerName = "长标题的合成实训消息来源", sender = "合成发送者",
                direction = "IN", msgType = "text", content = text, ts = now, firstTs = now, lastTs = now,
                dedupKey = "brief-detail-space",
            ))
        }
        val sliceId = runBlocking {
            db.briefSliceDao().insert(BriefSliceEntity(
                bizDate = day, trigger = "MORNING", seq = 1, fromTs = now - 1000, toTs = now,
                state = "OK", createdAt = now, newCount = 1,
                payloadJson = """
                  {"advice":[{"who":"较长事项称谓用于验证换行","ask":"交实训手簿","say":"好的，我会提交",
                   "why":"老师通知了提交时间","kind":"reply","basis":"原文","due":"下一节课",
                   "refs":[$evidenceId]}],"wechat_points":[],"memo_status":{"done":0},"plan":{"timeline":[]}}
                """.trimIndent(),
            ))
        }
        assertEquals(text, runBlocking {
            com.infoagent.data.repo.RefFocusBuilder.load(db.messageDao(), listOf(evidenceId))
                .rows.single { it.focused }.msg.content
        })
        compose.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, 1.35f)) {
                InfoAgentTheme(darkTheme = true) { InfoAgentAppUi(deepLink = DeepLink(sliceId, day, 42)) }
            }
        }
        compose.waitUntil(15_000) { compose.onAllNodes(hasText("怎么办")).fetchSemanticsNodes().isNotEmpty() }
        val timeline = compose.onNodeWithTag("brief-timeline-list")
        val matcher = hasText("看原文") and hasClickAction()
        fun touchOriginal(attempt: String) {
            timeline.performScrollToNode(matcher)
            val original = compose.onNode(matcher)
            val dockTop = compose.onNodeWithTag("liquid-dock").fetchSemanticsNode().boundsInRoot.top
            val before = original.fetchSemanticsNode().boundsInRoot
            if (before.bottom >= dockTop) {
                // Lazy-list semantics can find an item below the floating dock; move the
                // whole touch target above it before each opening, including after Back.
                timeline.performSemanticsAction(SemanticsActions.ScrollBy) { scroll ->
                    assertTrue(scroll(0f, before.bottom - dockTop + 64))
                }
            }
            original.assertIsDisplayed().assertHeightIsAtLeast(48.dp)
            val after = original.fetchSemanticsNode().boundsInRoot
            println("BRIEF_ORIGINAL_TOUCH $attempt preBottom=${before.bottom} preCenter=${before.center.y} dockTop=$dockTop postBottom=${after.bottom}")
            assertTrue("$attempt original button must not be behind the lower dock (bounds=$after, dock=$dockTop)",
                after.bottom < dockTop)
            original.performTouchInput { click() }
        }
        touchOriginal("initial")
        try {
            compose.waitUntil(15_000) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }
        } catch (error: androidx.compose.ui.test.ComposeTimeoutException) {
            throw AssertionError("Original route failed after a visible touch:\n" + compose.onRoot().printToString(), error)
        }
        timeline.assertIsNotDisplayed()
        compose.onNodeWithText(text).assertIsDisplayed()
        compose.onNodeWithText("简报依据").assertIsDisplayed()
        runBlocking { db.messageDao().updateRecalled(evidenceId, 1) }
        compose.waitUntil(12_000) {
            compose.onAllNodes(hasText("已撤回")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(text).assertDoesNotExist()
        compose.onNodeWithContentDescription("返回").performClick()
        touchOriginal("reopen")
        try {
            compose.waitUntil(12_000) {
                compose.onAllNodes(hasText("已撤回")).fetchSemanticsNodes().isNotEmpty()
            }
        } catch (error: androidx.compose.ui.test.ComposeTimeoutException) {
            throw AssertionError("Reopening after recall failed after an unobstructed touch:\n" + compose.onRoot().printToString(), error)
        }
        compose.onNodeWithText(text).assertDoesNotExist()
        runBlocking { com.infoagent.data.repo.MessageRepository(db).deleteMessage(evidenceId) }
        compose.waitUntil(12_000) {
            compose.onAllNodes(hasText("这些消息已经被清理，看不到了")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(text).assertDoesNotExist()
    }
}
