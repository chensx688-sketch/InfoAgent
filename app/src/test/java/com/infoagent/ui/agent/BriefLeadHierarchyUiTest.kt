package com.infoagent.ui.agent

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.infoagent.data.db.BriefSliceEntity
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.util.DayBoundary
import com.infoagent.ui.nav.AppNavHost
import com.infoagent.ui.theme.InfoAgentTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h760dp-xhdpi")
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class BriefLeadHierarchyUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun lastSuccessfulConclusionIsFirstAndOpensTheExactEvidenceWithoutStartingAModel() {
        val app = compose.activity.applicationContext
        InfoAgentDatabase.resetSingletonForTest()
        app.deleteDatabase("info_agent.db")
        val db = InfoAgentDatabase.get(app)
        val now = System.currentTimeMillis()
        val day = DayBoundary.today()
        val conclusion = "合成结论：先核对实训图纸"
        val payload = """{"window":"MORNING","wechat_points":[],"memo_status":{"done":0,"pending_daily":[],"pending_temp":[]},
            "plan":{"timeline":[]},"recommendations":[{"text":"$conclusion","reason":"合成的原文依据"}]}"""
        val (ok, failed) = runBlocking {
            val first = db.briefSliceDao().insert(BriefSliceEntity(bizDate = day, seq = 1, trigger = "MORNING",
                fromTs = now - 12_000L, toTs = now - 6_000L, payloadJson = payload, state = "OK",
                createdAt = now - 6_000L))
            val second = db.briefSliceDao().insert(BriefSliceEntity(bizDate = day, seq = 2, trigger = "EVENING",
                fromTs = now - 6_000L, toTs = now, payloadJson = null, state = "FAILED",
                createdAt = now))
            first to second
        }
        compose.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, 1.3f)) {
                InfoAgentTheme(darkTheme = true) { AppNavHost(startRoute = "agent") }
            }
        }
        val lead = hasTestTag("brief-lead-conclusion")
        val leadText = hasText(conclusion) and hasAnyAncestor(lead)
        compose.waitUntil(15_000) { compose.onAllNodes(leadText, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(leadText, useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("上次成功整理").assertIsDisplayed()
        compose.onNodeWithText("立即整理").assertHasClickAction().assertHeightIsAtLeast(48.dp)
        val evidence = compose.onNodeWithText("展开依据与原话")
        evidence.assertIsDisplayed().assertHeightIsAtLeast(48.dp).performClick()
        compose.waitUntil(15_000) { runBlocking { db.briefSliceDao().byId(ok)?.readAt != null } }
        runBlocking {
            assertNotNull(db.briefSliceDao().byId(ok)?.readAt)
            assertNull(db.briefSliceDao().byId(failed)?.readAt)
        }
        compose.onNodeWithTag("brief-timeline-list").performScrollToNode(hasText("联网查一下"))
        compose.onNodeWithText("联网查一下").assertIsDisplayed().assertHasClickAction()
    }
}
