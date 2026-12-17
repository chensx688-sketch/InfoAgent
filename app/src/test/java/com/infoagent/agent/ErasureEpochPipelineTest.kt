package com.infoagent.agent

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.MemoItemEntity
import com.infoagent.data.db.StoredContentClear
import com.infoagent.data.db.StoredContentEpoch
import com.infoagent.data.export.ImportService
import com.infoagent.data.repo.IncomingMessage
import com.infoagent.data.repo.IngestResult
import com.infoagent.data.repo.MessageRepository
import com.infoagent.data.util.DayBoundary
import java.time.LocalDateTime
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class ErasureEpochPipelineTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val day = "2026-11-04"
    private val now = LocalDateTime.parse("${day}T12:00:00").atZone(DayBoundary.zone).toInstant().toEpochMilli()
    private val api = ApiConfig("https://unused.invalid", apiKey = "fake-key", model = "fake-model")
    private lateinit var db: InfoAgentDatabase

    @After fun close() { if (::db.isInitialized) db.close() }
    private fun open(name: String) { db = InfoAgentDatabase.build(context, name) }
    private class Stub(val payload: String, val onRequest: suspend () -> Unit = {}) : AgentClient {
        var count = 0
        override suspend fun complete(config: ApiConfig, messages: List<ChatMessage>, onDelta: ((String) -> Unit)?): ChatResult {
            count++
            onRequest()
            onDelta?.invoke("synthetic fragment")
            return ChatResult(payload, 20, 10)
        }
        override fun cancel() = Unit
    }
    private suspend fun seed(report: String): Long = (MessageRepository(db).ingest(IncomingMessage(
        "wechat", "样本一", "样本一", "样本一", "IN", "text", "请把${report}发给我确认", now - 60_000,
    )) as IngestResult.Created).id
    private fun autoStub(id: Long) = """{"items":[{"title":"发送合成实训材料","source_msg_ids":[$id]}]}"""
    private val brief = """
        {"window":"MANUAL","generated_at":"2026-11-04T12:00:00+08:00","wechat_points":[],
         "memo_status":{"done":0,"pending_daily":[],"pending_temp":[]},"plan":{"timeline":[]},
         "recommendations":[],"tomorrow":null,"risks":[]}
    """.trimIndent()
    private fun auto(client: Stub) = AutoMemoPipeline(db, client, { api }, clock = { now }, dateProvider = { day })
    private fun brief(client: Stub) = BriefingPipeline(db, client, { api }, clock = { now }, dateProvider = { day })

    @Test fun autoMemoOldRunningResponseCannotReviveTasksOrMoveFreshCursor() = runBlocking<Unit> {
        open("epoch-automemo.db")
        val oldId = seed("旧实训报告")
        val request = CompletableDeferred<Unit>()
        val respond = CompletableDeferred<Unit>()
        val old = Stub(autoStub(oldId)) {
            request.complete(Unit)
            respond.await()
        }
        val inProgress = async { auto(old).run() }
        withTimeout(5_000) { request.await() }
        StoredContentClear.run(db)
        val freshId = seed("新实训报告")
        assertTrue(freshId > oldId)
        respond.complete(Unit)
        assertTrue(inProgress.await() is AutoMemoPipeline.Outcome.Skipped)
        assertTrue(db.memoDao().list(day, "TEMP").isEmpty())
        assertNull(db.agentDao().autoMemoProgress())
        val fresh = Stub(autoStub(freshId))
        assertTrue(auto(fresh).run() is AutoMemoPipeline.Outcome.Created)
        val memo = db.memoDao().list(day, "TEMP").single()
        assertEquals(freshId, memo.sourceMsgId)
    }

    @Test fun incrementalAndLegacyBriefDiscardResponseAndStreamingAfterClear() = runBlocking<Unit> {
        open("epoch-briefing.db")
        seed("旧简报样本")
        val oldSlice = Stub(brief) { StoredContentClear.run(db) }
        val slice = brief(oldSlice).generateSlice("MANUAL", force = true)
        assertEquals(1, oldSlice.count)
        assertEquals("SKIPPED", slice.state)
        assertNull(slice.brief)
        assertTrue(db.briefSliceDao().listByDay(day).isEmpty())

        seed("下一个旧简报样本")
        val oldLegacy = Stub(brief) { StoredContentClear.run(db) }
        val chunks = mutableListOf<String>()
        val legacy = brief(oldLegacy).generate("MANUAL", manual = true, force = true, onDelta = { chunks += it })
        assertEquals(1, oldLegacy.count)
        assertNull(legacy.brief)
        assertNull(legacy.rawText)
        assertTrue(chunks.isEmpty())
        assertNull(brief(oldLegacy).latestRun("MANUAL", day))
    }

    @Test fun memoryReplyCannotUseNewRecordThatMatchesAnOldApprovedSnapshot() = runBlocking<Unit> {
        open("epoch-memory.db")
        val memo = MemoItemEntity(id = 77, kind = "TEMP", text = "我更喜欢早上健身", sortOrder = 1,
            cycleDate = day, createdAt = now, updatedAt = now)
        db.memoDao().insert(memo)
        val old = Stub("""{"facts":[{"category":"HABIT","subject":"健身","fact_text":"喜欢早上去健身","refs":["memo:77"]}]}""") {
            StoredContentClear.run(db)
            // A synthetic re-import can recreate an identical memo; identity alone is insufficient.
            db.memoDao().insert(memo)
        }
        val pipeline = MemoryPipeline(context, db, old, { api }, clock = { now }, dateProvider = { day },
            extractionAllowed = { true }, memoApproved = { true })
        assertTrue(pipeline.run() is MemoryPipeline.Outcome.Skipped)
        assertEquals(1, old.count)
        assertTrue(db.memoryDao().allFacts().isEmpty())
        assertEquals(memo, db.memoDao().byId(memo.id))
    }

    @Test fun preClearImportCannotRestoreContentButExplicitFreshImportWorks() = runBlocking<Unit> {
        open("epoch-import.db")
        val payload = """{"schema_version":6,"tables":{"memo_item":[{"id":901,"kind":"TEMP","text":"合成备忘","sort_order":1,
            "done":0,"cycle_date":"$day","origin":"MANUAL","created_at":$now,"updated_at":$now}]}}"""
        try {
            StoredContentEpoch.scoped(db) {
                StoredContentClear.run(db)
                ImportService(db).restore(payload)
            }
            fail("old import unexpectedly completed")
        } catch (_: StoredContentEpoch.Changed) {
            assertNull(db.memoDao().byId(901))
        }
        assertEquals(1, StoredContentEpoch.scoped(db) { ImportService(db).restore(payload) }.memosImported)
        assertEquals("合成备忘", db.memoDao().byId(901)?.text)
    }
}
