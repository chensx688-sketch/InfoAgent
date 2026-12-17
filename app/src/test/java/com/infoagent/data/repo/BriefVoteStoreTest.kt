package com.infoagent.data.repo

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.infoagent.data.db.BriefFeedbackEntity
import com.infoagent.data.db.BriefSliceEntity
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.MemoryFactEntity
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class BriefVoteStoreTest {
    @Test fun canonicalCardsThenReplayAfterDatabaseReopenOnlyCountOnce() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "brief-vote-test.db"
        context.deleteDatabase(name)
        var db = InfoAgentDatabase.build(context, name)
        val today = "2026-12-16"
        try {
            val factId = db.memoryDao().insertFact(MemoryFactEntity(category = "PREFERENCE", factText = "无关记忆",
                confidence = 80, evidenceCount = 2, status = "ACTIVE", createdAt = 1, updatedAt = 1))
            val payload = """
                {"window":"MORNING","generated_at":"2026-12-16T10:00:00+08:00",
                "wechat_points":[],"memo_status":{"done":0,"pending_daily":[],"pending_temp":[]},
                "plan":{"timeline":[]},
                "recommendations":[
                {"text":"同名","reason":"甲","memory_refs":[$factId]},
                {"text":"同名","reason":"乙","memory_refs":[$factId]},
                {"text":"旧位置","reason":"丙","memory_refs":[$factId]}]}
            """.trimIndent()
            suspend fun insert(day: String) = db.briefSliceDao().insert(BriefSliceEntity(
                bizDate = day, seq = 1, trigger = "MORNING", fromTs = 1, toTs = 2,
                payloadJson = payload, state = "OK", createdAt = 3,
            ))
            val slice = insert(today)
            val old = insert("2026-12-15")
            db.agentDao().insertBriefFeedback(BriefFeedbackEntity(sliceId = slice,
                section = "recommendation", itemIndex = 2, vote = 1L, ts = 1))
            suspend fun vote(at: Int, up: Boolean, data: String = payload) =
                BriefVoteStore.record(db, slice, data, at, up, today)
            assertTrue(BriefVoteStore.record(db, old, payload, 0, true, today).contains("不是今天"))
            assertTrue(vote(0, true, payload + " ").contains("已变化"))
            assertEquals("没有这条建议，未记录反馈", vote(4, true))
            assertEquals(List(5) { "已记录：有帮助" }, (1..5).map { async { vote(0, true) } }.awaitAll())
            assertEquals("已记录：不合适", vote(1, false))
            assertTrue(vote(2, false).contains("旧反馈"))
            db.close()
            db = InfoAgentDatabase.build(context, name)
            val beforeRead = db.agentDao().recentBriefFeedback(20)
            val restored = BriefVoteStore.receipts(db, slice, payload)
            assertEquals("已记录：有帮助", restored[0])
            assertEquals("已记录：不合适", restored[1])
            assertTrue(restored[2].orEmpty().contains("旧反馈"))
            assertNull(restored[3])
            assertTrue(BriefVoteStore.receipts(db, slice, payload + " ").isEmpty())
            assertTrue(BriefVoteStore.receipts(db, old, payload).isEmpty())
            assertEquals(beforeRead, db.agentDao().recentBriefFeedback(20))
            assertEquals("已记录：有帮助", vote(0, false))
            assertEquals(3, db.agentDao().recentBriefFeedback(20).size)
            assertEquals(0L, db.memoryDao().factById(factId)?.feedbackSum)
            assertEquals(80L, db.memoryDao().factById(factId)?.confidence)
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }
}
