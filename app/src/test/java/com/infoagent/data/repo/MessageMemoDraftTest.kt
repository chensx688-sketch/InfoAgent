package com.infoagent.data.repo

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.WechatMessageEntity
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
class MessageMemoDraftTest {
    private val context get() = ApplicationProvider.getApplicationContext<Application>()
    private suspend fun seed(db: InfoAgentDatabase, key: String) = db.messageDao().insert(
        WechatMessageEntity(peerId = "synthetic", peerName = "测例群", sender = "成员", direction = "IN",
            msgType = "text", content = "同一个标题", ts = 1000L, firstTs = 1000L, lastTs = 1000L, dedupKey = key),
    )

    @Test fun draftReadDoesNotWriteAndExactSourceDeduplicatesAcrossReopen() = runBlocking {
        var db = InfoAgentDatabase.build(context, "message-memo-draft-test.db")
        try {
            var repo = MemoRepository(db)
            val a = seed(db, "source-a")
            val b = seed(db, "source-b")
            assertEquals(MessageMemoDraftResult.Ready(a, "同一个标题"), repo.prepareMessageMemo(a))
            assertTrue(repo.temp("2026-12-16").isEmpty())
            val first = repo.saveMessageMemo(a, "  编辑后的标题  ", "2026-12-16") as MessageMemoSaveResult.Created
            val second = repo.saveMessageMemo(b, "编辑后的标题", "2026-12-16") as MessageMemoSaveResult.Created
            assertNotEquals(first.memoId, second.memoId)
            assertEquals("编辑后的标题", db.memoDao().byId(first.memoId)?.text)
            assertNull(db.memoDao().byId(first.memoId)?.assignedTime)
            assertNull(db.scheduleDao().reminderOfMemo(first.memoId))
            assertEquals(a, db.memoDao().sourcesOfMemo(first.memoId).single().msgId)
            assertEquals(b, db.memoDao().sourcesOfMemo(second.memoId).single().msgId)
            db.close()
            db = InfoAgentDatabase.build(context, "message-memo-draft-test.db")
            repo = MemoRepository(db)
            assertEquals(MessageMemoDraftResult.Existing(first.memoId), repo.prepareMessageMemo(a))
            assertEquals(MessageMemoSaveResult.Existing(first.memoId), repo.saveMessageMemo(a, "不应覆盖", "2026-12-17"))
            assertTrue(repo.temp("2026-12-17").isEmpty())
            assertEquals("编辑后的标题", db.memoDao().byId(first.memoId)?.text)
        } finally { db.close() }
    }

    @Test fun recallOrDeletionAfterDraftCannotCreateMemo() = runBlocking {
        val db = InfoAgentDatabase.build(context, "message-memo-draft-stale-test.db")
        try {
            val repo = MemoRepository(db)
            val a = seed(db, "recall")
            val b = seed(db, "delete")
            assertTrue(repo.prepareMessageMemo(a) is MessageMemoDraftResult.Ready)
            assertTrue(repo.prepareMessageMemo(b) is MessageMemoDraftResult.Ready)
            db.messageDao().updateRecalled(a, 1)
            db.messageDao().deleteById(b)
            assertEquals(MessageMemoSaveResult.Unavailable, repo.saveMessageMemo(a, "test", "2026-12-16"))
            assertEquals(MessageMemoSaveResult.Unavailable, repo.saveMessageMemo(b, "test", "2026-12-16"))
            assertTrue(repo.temp("2026-12-16").isEmpty())
        } finally { db.close() }
    }

    @Test fun failingSourceInsertLeavesNoOrphanAndCanRetry() = runBlocking {
        val db = InfoAgentDatabase.build(context, "message-memo-draft-atomic-test.db")
        try {
            val repo = MemoRepository(db)
            val source = seed(db, "atomic")
            val sql = db.openHelper.writableDatabase
            sql.execSQL("CREATE TRIGGER test_abort_source BEFORE INSERT ON memo_source BEGIN SELECT RAISE(ABORT, 'test only'); END")
            assertTrue(runCatching { repo.saveMessageMemo(source, "test", "2026-12-16") }.isFailure)
            assertTrue(repo.temp("2026-12-16").isEmpty())
            sql.execSQL("DROP TRIGGER test_abort_source")
            val result = repo.saveMessageMemo(source, "test", "2026-12-16") as MessageMemoSaveResult.Created
            assertEquals(source, db.memoDao().sourcesOfMemo(result.memoId).single().msgId)
        } finally { db.close() }
    }
}
