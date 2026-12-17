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
    @Test fun canonicalCardsCanReplaceABallotAfterReopenWithoutIncreasingTheCount() = runBlocking {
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
                BriefVoteStore.record(db, slice, data, 3L, at, up, today)
            assertTrue(BriefVoteStore.record(db, old, payload, 3L, 0, true, today).contains("不是今天"))
            assertTrue(vote(0, true, payload + " ").contains("已变化"))
            assertEquals("没有这条建议，未记录反馈", vote(4, true))
            assertEquals(List(5) { "已记录：有帮助" }, (1..5).map { async { vote(0, true) } }.awaitAll())
            assertEquals("已记录：不合适", vote(1, false))
            assertTrue(vote(2, false).contains("旧反馈"))
            db.close()
            db = InfoAgentDatabase.build(context, name)
            val beforeRead = db.agentDao().recentBriefFeedback(20)
            val restored = requireNotNull(BriefVoteStore.receipts(db, slice, payload, 3L))
            assertEquals("已记录：有帮助", restored[0])
            assertEquals("已记录：不合适", restored[1])
            assertTrue(restored[2].orEmpty().contains("旧反馈"))
            assertNull(restored[3])
            assertNull(BriefVoteStore.receipts(db, slice, payload + " ", 3L))
            assertEquals(emptyMap<Int, String>(), BriefVoteStore.receipts(db, old, payload, 3L))
            assertEquals(beforeRead, db.agentDao().recentBriefFeedback(20))
            val originalVote = db.agentDao().recommendationVotesAt(slice, 0).single()
            assertEquals("已记录：不合适", vote(0, false))
            assertEquals(List(4) { "已记录：不合适" }, (1..4).map { async { vote(0, false) } }.awaitAll())
            val revisedVote = db.agentDao().recommendationVotesAt(slice, 0).single()
            assertEquals(originalVote.id, revisedVote.id)
            assertEquals(0L, revisedVote.vote)
            assertEquals(3, db.agentDao().recentBriefFeedback(20).size)
            db.close()
            db = InfoAgentDatabase.build(context, name)
            assertEquals("已记录：不合适", BriefVoteStore.receipts(db, slice, payload, 3L)?.get(0))
            assertEquals(0L, db.memoryDao().factById(factId)?.feedbackSum)
            assertEquals(80L, db.memoryDao().factById(factId)?.confidence)
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }
    @Test fun v1SameSuggestionAcrossOverlappingOrBackwardClockRevisionsIsNeverAdopted() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "brief-vote-legacy-revision-test.db"
        context.deleteDatabase(name)
        val db = InfoAgentDatabase.build(context, name)
        val today = "2026-12-16"
        fun body(done: Int, reason: String) = """{"window":"MORNING","wechat_points":[],"memo_status":{"done":$done},
          "plan":{"timeline":[]},"recommendations":[{"text":"同名建议","reason":"$reason"}]}"""
        try {
            val oldBody = body(0, "甲")
            val slice = db.briefSliceDao().insert(BriefSliceEntity(
                bizDate = today, seq = 1, trigger = "MORNING", fromTs = 1, toTs = 2,
                payloadJson = oldBody, state = "OK", createdAt = 100L,
            ))
            val oldIdentity = "brief-vote-v1:" + com.infoagent.data.util.DedupKeys.contentHash("4:同名建议甲")
            val dao = db.agentDao()
            dao.insertBriefFeedback(BriefFeedbackEntity(sliceId = slice, section = "recommendation",
                itemIndex = 0, vote = 1L, reason = oldIdentity, ts = 200L))
            val old = dao.recommendationVotesAt(slice, 0).single()

            suspend fun ensureAmbiguous(payload: String, startedAt: Long) {
                val read = requireNotNull(BriefVoteStore.receipts(db, slice, payload, startedAt))
                assertTrue(BriefVoteStore.blocked(read[0]))
                assertNull(BriefVoteStore.choice(read[0]))
                assertTrue(BriefVoteStore.blocked(
                    BriefVoteStore.record(db, slice, payload, startedAt, 0, false, today),
                ))
                assertEquals(old, dao.recommendationVotesAt(slice, 0).single())
            }
            ensureAmbiguous(oldBody, 100)
            suspend fun replace(payload: String, created: Long) = db.briefSliceDao().updateResult(
                slice, payload, 0, 0, 0, 0.0, "OK", null, 0, "", created,
            )
            // B began at 150, before a user voted at 200 on still-visible A.
            val second = body(1, "甲")
            replace(second, 150)
            assertNull(BriefVoteStore.receipts(db, slice, oldBody, 100))
            ensureAmbiguous(second, 150)
            // Device wall clock moves backward before the next same-wording revision starts.
            val afterClockRollback = body(2, "甲")
            replace(afterClockRollback, 80)
            ensureAmbiguous(afterClockRollback, 80)

            // A different reason proves the V1 row does not concern this recommendation.
            val different = body(3, "乙")
            replace(different, 70)
            assertEquals(emptyMap<Int, String>(), BriefVoteStore.receipts(db, slice, different, 70))
            assertEquals("已记录：有帮助", BriefVoteStore.record(db, slice, different, 70, 0, true, today))
            val v2First = dao.recommendationVotesAt(slice, 0).last()
            assertTrue(v2First.reason.orEmpty().startsWith("brief-vote-v2:"))

            // V2 from the same text/reason and id is still isolated by full-version evidence.
            val differentRevision = body(4, "乙")
            replace(differentRevision, 60)
            assertEquals(emptyMap<Int, String>(), BriefVoteStore.receipts(db, slice, differentRevision, 60))
            assertEquals("已记录：有帮助", BriefVoteStore.record(db, slice, differentRevision, 60, 0, true, today))
            val v2Second = dao.recommendationVotesAt(slice, 0).last()
            assertTrue(v2Second.id > v2First.id)
            assertEquals("已记录：不合适", BriefVoteStore.record(db, slice, differentRevision, 60, 0, false, today))
            val audit = dao.recommendationVotesAt(slice, 0)
            assertEquals(3, audit.size)
            assertEquals(listOf(old, v2First), audit.take(2))
            assertEquals(v2Second.id, audit.last().id)
            assertEquals(0L, audit.last().vote)
            assertEquals("已记录：不合适", BriefVoteStore.receipts(db, slice, differentRevision, 60)?.get(0))
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }
}
