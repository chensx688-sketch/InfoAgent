package com.infoagent.ui.agent

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.infoagent.data.db.BriefSliceEntity
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.StoredContentClear
import com.infoagent.data.export.ExportService
import com.infoagent.data.export.ImportService
import com.infoagent.data.export.RecycleController
import com.infoagent.data.repo.MemoRepository
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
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
class BriefMemoLinkTest {
    private val payload = """{"wechat_points":[],"memo_status":{"done":0},"plan":{"timeline":[]},
        "recommendations":[{"text":"同名","reason":"甲"},{"text":"同名","reason":"乙"}]}"""
    private val slice = BriefSliceEntity(id = 11, bizDate = "2026-12-16", seq = 1, trigger = "MORNING",
        fromTs = 1, toTs = 2, payloadJson = payload, state = "OK", createdAt = 3)

    private fun scenario(block: suspend (InfoAgentDatabase) -> Unit) = runBlocking<Unit> {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "suggestion-links.db"
        context.deleteDatabase(name)
        val db = InfoAgentDatabase.build(context, name)
        try {
            db.briefSliceDao().insert(slice)
            block(db)
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }

    @Test fun independentDraftsRestartEditingAndDuplicateTitles() = scenario { db ->
        val service = BriefSuggestionMemo(db)
        val memos = MemoRepository(db)
        val unrelated = memos.add("TEMP", "同名")
        suspend fun draft() = requireNotNull(service.prepare(slice.id, payload, 0))
        val competing = draft()
        val drafts = List(5) { draft() }
        val results = kotlinx.coroutines.coroutineScope { drafts.map { async { service.save(it, "已编辑") } }.awaitAll() }
        val id = requireNotNull(results.distinct().single())
        assertNotEquals(unrelated, id)
        assertNull(service.save(competing, "不能覆盖"))
        assertNull(service.prepare(slice.id, payload, 0))
        val id2 = requireNotNull(service.save(requireNotNull(service.prepare(slice.id, payload, 1)), "已编辑"))
        assertNotEquals(id, id2)
        assertEquals(3, memos.temp().size)
        memos.updateText(id, "改名", null)
        memos.toggleDone(id, true)
        db.close()
        val reopened = InfoAgentDatabase.build(ApplicationProvider.getApplicationContext(), "suggestion-links.db")
        try {
            val links = BriefSuggestionMemo(reopened).observe(slice).first().getOrThrow()
            assertEquals(setOf(0, 1), links.keys)
            val target = reopened.briefMemoLinkDao().observeTarget(links.getValue(0)).first().single()
            assertEquals(id, target.id)
            assertEquals("改名", target.text)
            assertEquals(1L, target.done)
            assertEquals(id2, reopened.briefMemoLinkDao().observeTarget(links.getValue(1)).first().single().id)
            assertTrue(reopened.memoDao().sourcesOfMemo(id).isEmpty())
        } finally { reopened.close() }
    }

    @Test fun undoIsLocalAndPreviousRouteNeverRebindsEvenWithIdReuse() = scenario { db ->
        val service = BriefSuggestionMemo(db)
        val memos = MemoRepository(db)
        val draft = requireNotNull(service.prepare(slice.id, payload, 0))
        val id = requireNotNull(service.save(draft, "收件"))
        val oldRoute = service.observe(slice).first().getOrThrow().getValue(0)
        val original = requireNotNull(db.memoDao().byId(id))
        assertTrue(memos.delete(id))
        assertNull(service.save(draft, "过期点击"))
        db.memoDao().insert(original.copy(text = "外来的记录"))
        assertTrue(db.briefMemoLinkDao().observeTarget(oldRoute).first().isEmpty())
        assertTrue(service.observe(slice).first().getOrThrow().isEmpty())
        db.memoDao().delete(id)
        val recycle = db.memoryDao().recycleList(System.currentTimeMillis(), 10).single()
        assertTrue(RecycleController(db).restore(recycle.id))
        val reopened = service.observe(slice).first().getOrThrow().getValue(0)
        assertNotEquals(oldRoute, reopened)
        assertEquals(id, db.briefMemoLinkDao().observeTarget(reopened).first().single().id)
        assertTrue(db.briefMemoLinkDao().observeTarget(oldRoute).first().isEmpty())
    }

    @Test fun undoAfterRecreatingDoesNotStealNewTargetAndRegenerationDropsLink() = scenario { db ->
        val service = BriefSuggestionMemo(db)
        val memos = MemoRepository(db)
        suspend fun convert() = requireNotNull(service.save(requireNotNull(service.prepare(slice.id, payload, 0)), "待办"))
        val before = convert()
        assertTrue(memos.delete(before))
        val after = convert()
        assertTrue(RecycleController(db).restore(db.memoryDao().recycleList(System.currentTimeMillis(), 10).single().id))
        assertEquals(after, db.briefMemoLinkDao().at(slice.id, 0)?.memoId)
        val stale = requireNotNull(service.prepare(slice.id, payload, 1))
        db.openHelper.writableDatabase.execSQL("UPDATE brief_slice SET created_at=4 WHERE id=11")
        assertNull(db.briefMemoLinkDao().at(slice.id, 0))
        assertNull(service.save(stale, "stale"))
        assertEquals(setOf(before, after), memos.temp().map { it.id }.toSet())
    }

    @Test fun backupNoImplicitBindingAndClearRevokeDraft() = scenario { db ->
        val service = BriefSuggestionMemo(db)
        val memo = requireNotNull(service.save(requireNotNull(service.prepare(slice.id, payload, 0)), "待办"))
        val pending = requireNotNull(service.prepare(slice.id, payload, 1))
        val backup = ExportService(db).export()
        assertFalse(backup.contains("brief_memo_link"))
        StoredContentClear.run(db)
        ImportService(db).restore(backup)
        assertNotNull(db.memoDao().byId(memo))
        assertNull(db.briefMemoLinkDao().at(slice.id, 0))
        assertNull(service.save(pending, "过时"))
    }

    @Test fun linkFailureRollsBackCreation() = scenario { db ->
        val service = BriefSuggestionMemo(db)
        val draft = requireNotNull(service.prepare(slice.id, payload, 0))
        val sql = db.openHelper.writableDatabase
        sql.execSQL("CREATE TRIGGER fail_link BEFORE INSERT ON brief_memo_link BEGIN SELECT RAISE(ABORT,'fixture'); END")
        assertTrue(runCatching { service.save(draft, "不能孤立") }.isFailure)
        assertTrue(MemoRepository(db).temp().isEmpty())
        sql.execSQL("DROP TRIGGER fail_link")
        assertNotNull(service.save(draft, "可以重试"))
        assertEquals(1, MemoRepository(db).temp().size)
    }
}
