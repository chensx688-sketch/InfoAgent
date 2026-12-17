package com.infoagent.ui.agent

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import com.infoagent.InfoAgentAppUi
import com.infoagent.data.db.BriefFeedbackEntity
import com.infoagent.data.db.BriefSliceEntity
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.repo.BriefVoteStore
import com.infoagent.data.util.DayBoundary
import com.infoagent.data.util.DedupKeys
import com.infoagent.ui.nav.DeepLink
import com.infoagent.ui.theme.InfoAgentTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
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
@Config(application = Application::class, sdk = [34], qualifiers = "w411dp-h850dp-xhdpi")
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class BriefVoteChangeUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private lateinit var db: InfoAgentDatabase

    @Before fun freshSyntheticDatabase() {
        val context = compose.activity.applicationContext
        InfoAgentDatabase.resetSingletonForTest()
        context.deleteDatabase("info_agent.db")
        db = InfoAgentDatabase.get(context)
    }

    private fun clickVisible(label: String) {
        val match = hasText(label) and hasClickAction()
        val list = compose.onNodeWithTag("brief-timeline-list")
        list.performScrollToNode(match)
        val hit = compose.onNode(match)
        val dock = compose.onNodeWithTag("liquid-dock").fetchSemanticsNode().boundsInRoot.top
        val bottom = hit.fetchSemanticsNode().boundsInRoot.bottom
        if (bottom >= dock) {
            list.performSemanticsAction(SemanticsActions.ScrollBy) { assertTrue(it(0f, bottom - dock + 64f)) }
        }
        assertTrue(hit.fetchSemanticsNode().boundsInRoot.bottom < dock)
        hit.assertIsDisplayed().performClick()
    }

    private fun waitFor(label: String) = compose.waitUntil(15_000) {
        compose.onAllNodes(hasText(label)).fetchSemanticsNodes().isNotEmpty()
    }

    @Test fun openLiveBriefVoteThenReplaceAndKeepPreviousChoiceOnSqlFailure() {
        val today = DayBoundary.today()
        val now = System.currentTimeMillis()
        val sliceId = runBlocking { db.briefSliceDao().insert(BriefSliceEntity(
            bizDate = today, trigger = "MORNING", seq = 1, fromTs = now - 99, toTs = now, state = "OK",
            createdAt = now, payloadJson = """{"window":"MORNING","wechat_points":[],
                "memo_status":{"done":0},"plan":{"timeline":[]},
                "recommendations":[{"text":"合成建议：关注实训安排","reason":"合成依据"}]}""",
        )) }
        compose.setContent { InfoAgentTheme(darkTheme = true) {
            InfoAgentAppUi(deepLink = DeepLink(sliceId, today, 12L))
        } }
        waitFor("建议（可反馈）")
        clickVisible("👍 准")
        waitFor("已记录：有帮助")
        compose.onNodeWithText("已选准").assertIsNotEnabled()
        val first = runBlocking { db.agentDao().recommendationVotesAt(sliceId, 0).single() }

        runBlocking { withContext(Dispatchers.IO) {
            db.openHelper.writableDatabase.execSQL("CREATE TRIGGER reject_synthetic_vote BEFORE UPDATE ON brief_feedback " +
                "BEGIN SELECT RAISE(ABORT, 'test failure'); END")
        } }
        clickVisible("改为不准")
        waitFor("反馈未保存，可以重试")
        compose.onNodeWithText("已选准").assertIsNotEnabled()
        assertEquals(first, runBlocking { db.agentDao().recommendationVotesAt(sliceId, 0).single() })
        runBlocking { withContext(Dispatchers.IO) {
            db.openHelper.writableDatabase.execSQL("DROP TRIGGER reject_synthetic_vote")
        } }
        clickVisible("改为不准")
        waitFor("已记录：不合适")
        compose.onNodeWithText("已选不准").assertIsNotEnabled()
        val latest = runBlocking { db.agentDao().recommendationVotesAt(sliceId, 0).single() }
        assertEquals(first.id, latest.id)
        assertEquals(0L, latest.vote)
        clickVisible("改为准")
        waitFor("已记录：有帮助")
        assertEquals(first.id, runBlocking { db.agentDao().recommendationVotesAt(sliceId, 0).single().id })
    }

    @Test fun regularTodayToBriefingRouteShowsV1AsUnattributedAndDoesNotChangeIt() {
        val today = DayBoundary.today()
        val now = System.currentTimeMillis()
        val recommendation = "合成旧票建议"
        val reason = "旧票依据"
        val payload = """{"window":"MORNING","wechat_points":[],"memo_status":{"done":0},
            "plan":{"timeline":[]},"recommendations":[{"text":"$recommendation","reason":"$reason"}]}"""
        val (sliceId, originalVote) = runBlocking {
            val sliceId = db.briefSliceDao().insert(BriefSliceEntity(
                bizDate = today, trigger = "MORNING", seq = 1, fromTs = now - 99, toTs = now, state = "OK",
                createdAt = now, payloadJson = payload,
            ))
            db.agentDao().insertBriefFeedback(BriefFeedbackEntity(
                sliceId = sliceId, section = "recommendation", itemIndex = 0L, vote = 1L,
                reason = "brief-vote-v1:" + DedupKeys.contentHash(recommendation.length.toString() + ":" + recommendation + reason),
                ts = now + 1,
            ))
            sliceId to db.agentDao().recommendationVotesAt(sliceId, 0L).single()
        }
        compose.setContent { InfoAgentTheme(darkTheme = false) { InfoAgentAppUi() } }
        val tab = hasText("简报") and hasClickAction() and hasAnyAncestor(hasTestTag("liquid-dock"))
        compose.onNode(tab).assertIsDisplayed().performClick()
        waitFor("展开依据与原话")
        clickVisible("展开依据与原话")
        waitFor("这条建议有无法确认版本的旧反馈，原记录已保留")
        compose.onNodeWithText("已选准").assertDoesNotExist()
        compose.onNodeWithText("改为不准").assertDoesNotExist()
        compose.onNodeWithText("👍 准").assertDoesNotExist()
        assertEquals(originalVote, runBlocking { db.agentDao().recommendationVotesAt(sliceId, 0L).single() })
    }

    @Test fun failedRoomReadNeverLooksUnvotedAndRereadingRestoresTheSameVote() {
        val today = DayBoundary.today()
        val now = System.currentTimeMillis()
        val payload = """{"window":"MORNING","wechat_points":[],"memo_status":{"done":0},
            "plan":{"timeline":[]},"recommendations":[{"text":"合成读失败测试","reason":"合成依据"}]}"""
        val sliceId = runBlocking {
            db.briefSliceDao().insert(BriefSliceEntity(
                bizDate = today, trigger = "MORNING", seq = 1, fromTs = now - 99, toTs = now, state = "OK",
                createdAt = now, payloadJson = payload,
            )).also { assertEquals("已记录：有帮助", BriefVoteStore.record(db, it, payload, now, 0, true, today)) }
        }
        val original = runBlocking { db.agentDao().recommendationVotesAt(sliceId, 0L).single() }
        fun rename(from: String, to: String) = runBlocking {
            withContext(Dispatchers.IO) { db.openHelper.writableDatabase.execSQL("ALTER TABLE $from RENAME TO $to") }
        }
        rename("brief_feedback", "brief_feedback_synthetic_hold")
        var holding = true
        try {
            compose.setContent { InfoAgentTheme(darkTheme = true) {
                InfoAgentAppUi(deepLink = DeepLink(sliceId, today, 13L))
            } }
            waitFor("暂时读不到反馈")
            compose.onNodeWithText("👍 准").assertDoesNotExist()
            compose.onNodeWithText("改为不准").assertDoesNotExist()
            rename("brief_feedback_synthetic_hold", "brief_feedback")
            holding = false
            clickVisible("重读反馈")
            waitFor("已记录：有帮助")
            compose.onNodeWithText("暂时读不到反馈").assertDoesNotExist()
            assertEquals(original, runBlocking { db.agentDao().recommendationVotesAt(sliceId, 0L).single() })
            clickVisible("改为不准")
            waitFor("已记录：不合适")
            val after = runBlocking { db.agentDao().recommendationVotesAt(sliceId, 0L).single() }
            assertEquals(original.id, after.id)
            assertEquals(0L, after.vote)
        } finally {
            if (holding) rename("brief_feedback_synthetic_hold", "brief_feedback")
        }
    }
}
