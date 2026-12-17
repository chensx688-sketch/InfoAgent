package com.infoagent.agent

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.repo.IncomingMessage
import com.infoagent.data.repo.MessageRepository
import com.infoagent.data.util.DayBoundary
import com.infoagent.remind.briefTerminalWithoutOutput
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class BriefingSkipEvidenceTest {
    private val day = "2026-11-04"
    private val todayStart = DayBoundary.dayRange(day)[0]
    private var now = todayStart + 10L * 3_600_000
    private lateinit var db: InfoAgentDatabase
    private var calls = 0

    private val client = object : AgentClient {
        override suspend fun complete(config: ApiConfig, messages: List<ChatMessage>, onDelta: ((String) -> Unit)?): ChatResult {
            calls++
            return ChatResult("""
                {"window":"MANUAL","generated_at":"2026-11-04T10:00:00+08:00","wechat_points":[],
                 "memo_status":{"done":0,"pending_daily":[],"pending_temp":[]},"plan":{"timeline":[]},
                 "recommendations":[],"tomorrow":null,"risks":[]}
            """.trimIndent(), 1, 1)
        }
        override fun cancel() = Unit
    }

    private fun open(name: String) {
        db = InfoAgentDatabase.build(ApplicationProvider.getApplicationContext<Context>(), name)
    }

    @After fun close() { if (::db.isInitialized) db.close() }

    private fun pipeline() = BriefingPipeline(
        db, client, { ApiConfig(baseUrl = "https://unused.invalid", apiKey = "fake", model = "fake") },
        clock = { now }, dateProvider = { day },
    )

    private suspend fun ingest(peer: String, text: String, ts: Long) {
        MessageRepository(db).ingest(IncomingMessage("wechat", peer, peer, peer, "IN", "text", text, ts))
    }

    @Test fun manualSkipPersistsCheckedAndFilteredInsteadOfInventingZero() = runBlocking<Unit> {
        open("r07-manual-filtered-room.db")
        val withheldText = "合成不外发：请把图纸交给我"
        ingest("合成静音会话", withheldText, now - 60_000)
        db.messageDao().setConversationMuted("合成静音会话", 1L)
        val run = pipeline().generateSlice("MANUAL", force = true)
        val persisted = requireNotNull(db.briefSliceDao().byId(run.sliceId))
        assertEquals("SKIPPED", persisted.state)
        assertEquals(0, calls)
        assertEquals("NO_CONTENT", briefTerminalWithoutOutput(persisted.state, persisted.error))
        assertTrue(persisted.error.orEmpty().contains("本段检查了 1 条"))
        assertTrue(persisted.error.orEmpty().contains("其中 1 条"))
        assertFalse(persisted.error.orEmpty().contains(withheldText))
        assertFalse(persisted.error.orEmpty().contains("合成静音会话"))
        assertFalse(persisted.error.orEmpty().contains("内 0 条"))
    }

    @Test fun delayedScheduleCountsOnlyThePlanThroughItsOriginalCutoff() = runBlocking<Unit> {
        open("r07-historical-empty-room.db")
        ingest("合成早间会话", "请在今天十二点前提交实训图纸", now - 60_000)
        assertEquals("OK", pipeline().generateSlice("MANUAL", force = true).state)
        assertEquals(1, calls)
        val cutoff = now + 3_600_000L
        val after = "合成晚于截止记录，不属于这个窗口"
        ingest("合成同日较晚会话", after, cutoff + 60_000)
        now = DayBoundary.dayRange(DayBoundary.shift(day, 1))[0] + 10L * 3_600_000
        ingest("合成次日会话", "合成 next-day 条目", now - 60_000)
        val run = pipeline().generateSlice("AFTERNOON", historicalUpperBoundTs = cutoff, scheduledBizDate = day)
        val persisted = requireNotNull(db.briefSliceDao().byId(run.sliceId))
        assertEquals("SKIPPED", persisted.state)
        assertEquals(day, persisted.bizDate)
        assertEquals(cutoff, persisted.toTs)
        assertEquals(1, calls)
        assertEquals("NO_CONTENT", briefTerminalWithoutOutput(persisted.state, persisted.error))
        assertTrue(persisted.error.orEmpty().contains("当天截至本段结束共记录 1 条"))
        assertFalse(persisted.error.orEmpty().contains(after))
        assertFalse(persisted.error.orEmpty().contains("最近一条"))
    }
}
