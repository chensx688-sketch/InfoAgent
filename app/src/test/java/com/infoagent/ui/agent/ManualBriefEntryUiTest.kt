package com.infoagent.ui.agent

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.viewModelScope
import com.infoagent.agent.AgentClient
import com.infoagent.agent.ApiConfig
import com.infoagent.agent.ApiHttpException
import com.infoagent.agent.ChatMessage
import com.infoagent.agent.ChatResult
import com.infoagent.data.db.BriefSliceEntity
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.repo.IncomingMessage
import com.infoagent.data.repo.IngestResult
import com.infoagent.data.repo.MessageRepository
import com.infoagent.data.util.DayBoundary
import com.infoagent.ui.theme.InfoAgentTheme
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class ManualBriefEntryUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private lateinit var vm: AgentViewModel
    private lateinit var db: InfoAgentDatabase

    @After fun close() {
        if (::vm.isInitialized) vm.viewModelScope.cancel()
        if (::db.isInitialized) db.close()
    }

    @Test fun actualTimelineButtonUsesOneFakeCallAndReportsEmptyLimitOrMissingModel() {
        val app = compose.activity.application
        db = InfoAgentDatabase.build(app, "manual-brief-entry-local-fixture.db")
        val day = DayBoundary.today()
        val now = System.currentTimeMillis()
        val calls = AtomicInteger()
        val limit = AtomicBoolean(false)
        val configured = AtomicBoolean(true)
        val disclosed = AtomicReference<String>()
        val letReply = CompletableDeferred<Unit>()
        val previous = "请把旧版合同发给我"
        val eligible = "请把测量报告发给我"
        val irrelevant = "哈哈哈哈晚安"
        val resultPayload = """{"window":"MANUAL","wechat_points":[{"conv":"合成老师","point":"已找到测量报告待办"}],
            "memo_status":{"done":0,"pending_daily":[],"pending_temp":[]},"plan":{"timeline":[]},"risks":[]}"""
        val synthetic = object : AgentClient {
            override suspend fun complete(config: ApiConfig, messages: List<ChatMessage>, onDelta: ((String) -> Unit)?): ChatResult {
                val call = calls.incrementAndGet()
                disclosed.set(messages.single { it.role == "user" }.content)
                if (limit.get()) throw ApiHttpException(429, "HTTP 429")
                if (call == 1) letReply.await()
                return ChatResult(resultPayload, tokensIn = 12L, tokensOut = 8L)
            }
            override fun cancel() = Unit
        }
        val repo = MessageRepository(db)
        suspend fun seed(text: String, ts: Long): Long = (repo.ingest(
            IncomingMessage("wechat", "老师", "合成老师", "合成老师", "IN", "text", text, ts),
        ) as IngestResult.Created).id
        runBlocking {
            val prior = seed(previous, now - 120000L)
            db.briefSliceDao().insert(BriefSliceEntity(
                bizDate = day, seq = 1, trigger = "MORNING", fromTs = now - 180000L, toTs = now - 90000L,
                payloadJson = resultPayload, state = "OK", createdAt = now - 90000L, coveredMaxId = prior, newCount = 1,
            ))
            seed(irrelevant, now - 6000L)
            seed(eligible, now - 3000L)
        }
        vm = AgentViewModel(app, db, synthetic) {
            if (configured.get()) ApiConfig(baseUrl = "https://unused.invalid", apiKey = "synthetic-only", model = "fixture")
            else null
        }
        val dark = mutableStateOf(true)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.5f)) {
                InfoAgentTheme(darkTheme = dark.value) { TimelineTab(vm) }
            }
        }
        fun awaitText(text: String) = compose.waitUntil(15_000) {
            compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
        }
        fun organize() = compose.onNodeWithTag("brief-organize-now")
        awaitText("展开依据与原话") // Existing success must not make the action disappear.
        fun assertActionsFit() {
            val dateAction = compose.onNodeWithTag("brief-date-control").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
            val runAction = organize().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
            val dateBounds = dateAction.fetchSemanticsNode().boundsInRoot
            val runBounds = runAction.fetchSemanticsNode().boundsInRoot
            assertTrue("the two actions are on one row without colliding", dateBounds.right <= runBounds.left &&
                kotlin.math.abs(dateBounds.center.y - runBounds.center.y) < 2f)
        }
        assertActionsFit()
        organize().performClick()
        awaitText("正在整理…")
        organize().assertIsNotEnabled()
        compose.waitUntil(15_000) {
            // The AtomicInteger alone does not pump Robolectric's paused main queue:
            // Room has persisted the lease but the real UI coroutine still needs to resume.
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            calls.get() == 1
        }
        assertTrue(eligible in disclosed.get())
        assertFalse(previous in disclosed.get())
        assertFalse(irrelevant in disclosed.get())
        letReply.complete(Unit)
        awaitText("立即整理")
        assertEquals(2, runBlocking { db.briefSliceDao().listByDay(day).count { it.state == "OK" } })

        organize().performClick()
        awaitText("没有新的内容可整理")
        val noContent = runBlocking { db.briefSliceDao().listByDay(day).last() }
        assertEquals("NO_CONTENT", com.infoagent.remind.briefTerminalWithoutOutput(noContent.state, noContent.error))
        assertEquals(1, calls.get())

        runBlocking { seed("麻烦补发工程确认单给我", System.currentTimeMillis() - 5) }
        limit.set(true)
        organize().performClick()
        awaitText("服务暂时限流")
        compose.onNodeWithText("请求过于频繁，请稍后再点「立即整理」").assertIsDisplayed()
        assertEquals(2, calls.get())

        configured.set(false)
        organize().performClick()
        awaitText("需要检查模型配置")
        assertEquals(2, calls.get())

        compose.onNodeWithTag("brief-date-control").performClick()
        awaitText("前一天")
        compose.onNodeWithText("前一天").performClick()
        compose.waitUntil(15_000) { vm.selectedDate.value != day }
        organize().assertDoesNotExist()
        compose.onNodeWithTag("brief-date-control").performClick()
        awaitText("回到今天")
        compose.onNodeWithText("回到今天").performClick()
        awaitText("立即整理")
        compose.runOnIdle { dark.value = false }
        assertActionsFit()
    }
}