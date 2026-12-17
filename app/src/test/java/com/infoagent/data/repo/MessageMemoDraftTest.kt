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
            val draftA = repo.prepareMessageMemo(a) as MessageMemoDraftResult.Ready
            val draftB = repo.prepareMessageMemo(b) as MessageMemoDraftResult.Ready
            assertEquals(a, draftA.sourceId)
            assertEquals("同一个标题", draftA.text)
            assertTrue(repo.temp("2026-12-16").isEmpty())
            val first = repo.saveMessageMemo(draftA, "  编辑后的标题  ", "2026-12-16") as MessageMemoSaveResult.Created
            val second = repo.saveMessageMemo(draftB, "编辑后的标题", "2026-12-16") as MessageMemoSaveResult.Created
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
            assertEquals(MessageMemoSaveResult.Existing(first.memoId), repo.saveMessageMemo(draftA, "不应覆盖", "2026-12-17"))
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
            val draftA = repo.prepareMessageMemo(a) as MessageMemoDraftResult.Ready
            val draftB = repo.prepareMessageMemo(b) as MessageMemoDraftResult.Ready
            db.messageDao().updateRecalled(a, 1)
            db.messageDao().deleteById(b)
            assertEquals(MessageMemoSaveResult.Unavailable, repo.saveMessageMemo(draftA, null, "2026-12-16"))
            assertEquals(MessageMemoSaveResult.Unavailable, repo.saveMessageMemo(draftB, "test", "2026-12-16"))
            assertTrue(repo.temp("2026-12-16").isEmpty())
        } finally { db.close() }
    }

    @Test fun sameNumberAndTitleFromReplacementAppCannotBeSavedAsOriginal() = runBlocking {
        val db = InfoAgentDatabase.build(context, "message-memo-draft-replaced.db")
        try {
            val repo = MemoRepository(db)
            val id = seed(db, "original-wechat")
            val original = requireNotNull(db.messageDao().findById(id))
            val draft = repo.prepareMessageMemo(id) as MessageMemoDraftResult.Ready
            db.messageDao().deleteById(id)
            assertEquals(id, db.messageDao().insert(original.copy(appSource = "qq", dedupKey = "replacement-qq")))
            assertFalse(draft.matches(requireNotNull(db.messageDao().findById(id))))
            assertEquals(MessageMemoSaveResult.Unavailable, repo.saveMessageMemo(draft, null, "2026-12-16"))
            assertTrue(repo.temp("2026-12-16").isEmpty())
        } finally { db.close() }
    }

    @Test fun defaultAndCustomTitlesKeepExactIdsForIdenticallyNamedSourcesAcrossApps() = runBlocking {
        val db = InfoAgentDatabase.build(context, "message-memo-optional-title.db")
        try {
            val repo = MemoRepository(db)
            val wx = seed(db, "same-title-wx")
            val qq = db.messageDao().insert(requireNotNull(db.messageDao().findById(wx))
                .copy(id = 0L, appSource = "qq", dedupKey = "same-title-qq"))
            val a = repo.prepareMessageMemo(wx) as MessageMemoDraftResult.Ready
            val b = repo.prepareMessageMemo(qq) as MessageMemoDraftResult.Ready
            val defaultMemo = repo.saveMessageMemo(a, null) as MessageMemoSaveResult.Created
            val customMemo = repo.saveMessageMemo(b, "  我自己填的  ") as MessageMemoSaveResult.Created
            assertEquals("同一个标题", db.memoDao().byId(defaultMemo.memoId)?.text)
            assertEquals("我自己填的", db.memoDao().byId(customMemo.memoId)?.text)
            assertEquals(wx, db.memoDao().sourcesOfMemo(defaultMemo.memoId).single().msgId)
            assertEquals(qq, db.memoDao().sourcesOfMemo(customMemo.memoId).single().msgId)
            assertNull(db.scheduleDao().reminderOfMemo(customMemo.memoId))
        } finally { db.close() }
    }

    @Test fun failingSourceInsertLeavesNoOrphanAndCanRetry() = runBlocking {
        val db = InfoAgentDatabase.build(context, "message-memo-draft-atomic-test.db")
        try {
            val repo = MemoRepository(db)
            val source = seed(db, "atomic")
            val draft = repo.prepareMessageMemo(source) as MessageMemoDraftResult.Ready
            val sql = db.openHelper.writableDatabase
            sql.execSQL("CREATE TRIGGER test_abort_source BEFORE INSERT ON memo_source BEGIN SELECT RAISE(ABORT, 'test only'); END")
            assertTrue(runCatching { repo.saveMessageMemo(draft, "test", "2026-12-16") }.isFailure)
            assertTrue(repo.temp("2026-12-16").isEmpty())
            sql.execSQL("DROP TRIGGER test_abort_source")
            val result = repo.saveMessageMemo(draft, "test", "2026-12-16") as MessageMemoSaveResult.Created
            assertEquals(source, db.memoDao().sourcesOfMemo(result.memoId).single().msgId)
        } finally { db.close() }
    }
}
