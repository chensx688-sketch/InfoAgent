package com.infoagent.agent

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.export.ExportService
import com.infoagent.data.repo.IncomingMessage
import com.infoagent.data.repo.MessageRepository
import com.infoagent.data.util.DayBoundary
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode
import java.io.ByteArrayOutputStream
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class BriefOverflowPipelineTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val day = "2026-11-04"
    private var now = DayBoundary.dayRange(day)[0] + 10L * 3_600_000
    private lateinit var db: InfoAgentDatabase

    @After fun close() { if (::db.isInitialized) db.close() }

    private class Client : AgentClient {
        val ids = mutableListOf<Set<Long>>()
        var unknown = false
        override suspend fun complete(config: ApiConfig, messages: List<ChatMessage>, onDelta: ((String) -> Unit)?): ChatResult {
            val ref = Regex("""\[#(\d+)]""")
            ids += ref.findAll(messages.last().content).map { it.groupValues[1].toLong() }.toSet()
            if (unknown) throw IOException("synthetic remote outcome unknown")
            return ChatResult("""
                {"window":"MANUAL","generated_at":"2026-11-04T10:00:00+08:00",
                 "wechat_points":[],"memo_status":{"done":0,"pending_daily":[],"pending_temp":[]},
                 "plan":{"timeline":[]},"recommendations":[],"tomorrow":null,"risks":[]}
            """.trimIndent(), 40, 20)
        }
        override fun cancel() = Unit
    }

    private fun open(name: String) { db = InfoAgentDatabase.build(context, name) }
    private fun pipeline(client: Client) = BriefingPipeline(
        db, client, { ApiConfig(baseUrl = "https://unused.invalid", apiKey = "fake-key", model = "fake-model") },
        clock = { now }, dateProvider = { day },
    )

    private suspend fun calculate(client: Client) = pipeline(client).generateSlice("MANUAL", force = true)

    private suspend fun seedSeven(): Set<Long> {
        val messages = MessageRepository(db)
        repeat(7) { number ->
            messages.ingest(IncomingMessage(
                "wechat", "合成实训联系人", "合成实训联系人", "合成实训联系人", "IN", "text",
                "请把实训材料编号 ${number + 1} 发给我确认", now - (8 - number) * 60_000L,
            ))
        }
        return db.messageDao().messagesAfterId(0, 10).mapTo(hashSetOf()) { it.id }.also { assertEquals(7, it.size) }
    }

    @Test fun seventhSurvivesCoveredCursorAndRealRoomReopenThenIsConsumedOnce() = runBlocking<Unit> {
        val dbName = "brief-real-overflow-reopen.db"
        open(dbName)
        val original = seedSeven()
        val model = Client()
        val first = calculate(model)
        assertEquals("OK", first.state)
        assertEquals(6, model.ids.single().size)
        assertEquals(1, first.stats?.deferredMessages)
        val omitted = original - model.ids.single()
        assertEquals(1, omitted.size)
        assertEquals(original.max(), db.briefSliceDao().maxCoveredId(day))
        val export = ByteArrayOutputStream()
        ExportService(db).exportTo(export)
        assertFalse("brief_overflow" in export.toString("UTF-8"))
        db.close()
        open(dbName)
        now += 6 * 60_000
        assertEquals("OK", calculate(model).state)
        assertEquals(omitted, model.ids.last())
        assertEquals("APPLIED", db.briefOverflowDao().receipts(omitted.toList()).single().state)
        now += 6 * 60_000
        assertEquals("SKIPPED", calculate(model).state)
        assertEquals(2, model.ids.size)
    }

    @Test fun totalPromptCeilingLeavesOtherConversationsForLaterInsteadOfLosingThem() = runBlocking<Unit> {
        open("brief-real-overflow-character-cap.db")
        val repo = MessageRepository(db)
        repeat(120) { n ->
            val peer = "合成联系人 $n"
            repo.ingest(IncomingMessage("wechat", peer, peer, peer, "IN", "text",
                "请审阅测量报告编号 $n 再回复我，" + "这是合成的现场报告。".repeat(16), now - (121 - n) * 60_000L))
        }
        val original = db.messageDao().messagesAfterId(0, 130).mapTo(hashSetOf()) { it.id }
        assertEquals(120, original.size)
        val model = Client()
        val first = calculate(model)
        assertEquals("OK", first.state)
        check(requireNotNull(first.stats).deferredMessages > 0)
        assertEquals(original.size, requireNotNull(first.stats).deferredMessages + model.ids.first().size)
        repeat(4) {
            if (model.ids.flatten().toSet() != original) {
                now += 6 * 60_000
                assertEquals("OK", calculate(model).state)
            }
        }
        assertEquals(original, model.ids.flatten().toSet())
        assertEquals(original.size, model.ids.sumOf { it.size })
    }

    @Test fun recalledOverflowIsNotTransmittedEvenThoughTheRawAddressStillExists() = runBlocking<Unit> {
        open("brief-real-overflow-recall.db")
        val original = seedSeven()
        val model = Client()
        assertEquals("OK", calculate(model).state)
        val omitted = (original - model.ids.single()).single()
        db.messageDao().updateRecalled(omitted, 1)
        now += 6 * 60_000
        assertEquals("SKIPPED", calculate(model).state)
        assertEquals(1, model.ids.size)
        assertEquals("WITHHELD", db.briefOverflowDao().receipts(listOf(omitted)).single().state)
    }

    @Test fun ambiguousOfferNeverReappearsInNormalRunOrExplicitLegacyRetry() = runBlocking<Unit> {
        open("brief-real-overflow-uncertain.db")
        val original = seedSeven()
        val model = Client()
        assertEquals("OK", calculate(model).state)
        val omitted = original - model.ids.single()
        now += 6 * 60_000
        model.unknown = true
        val failed = calculate(model)
        assertEquals("FAILED", failed.state)
        assertEquals(omitted, model.ids.last())
        assertEquals("OFFERED", db.briefOverflowDao().receipts(omitted.toList()).single().state)
        model.unknown = false
        now += 6 * 60_000
        assertEquals("SKIPPED", calculate(model).state)
        assertEquals("SKIPPED", pipeline(model).retrySlice(failed.sliceId).state)
        assertEquals(2, model.ids.size)
    }
}
