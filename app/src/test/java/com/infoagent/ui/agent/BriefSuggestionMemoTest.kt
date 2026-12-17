package com.infoagent.ui.agent

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.infoagent.data.db.BriefSliceEntity
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.repo.MemoRepository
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
class BriefSuggestionMemoTest {
    @Test fun prepareIsReadOnlyAndConfirmedEditsCreateUnlinkedManualMemo() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "brief-suggestion-memo.db"
        context.deleteDatabase(name)
        val db = InfoAgentDatabase.build(context, name)
        val memos = MemoRepository(db)
        try {
            val payload = """
                {"window":"MORNING","generated_at":"2026-12-16T10:00:00+08:00",
                "wechat_points":[],"memo_status":{"done":0,"pending_daily":[],"pending_temp":[]},
                "plan":{"timeline":[]},"recommendations":[
                {"text":"明天 08:00 交原稿","reason":"建议甲","memory_refs":[3],"refs":[9]},
                {"text":"明天 08:00 交原稿","reason":"建议乙","memory_refs":[6],"refs":[12]}]}
            """.trimIndent()
            val slice = BriefSliceEntity(bizDate = "2026-12-16", seq = 1, trigger = "MORNING",
                fromTs = 1, toTs = 2, payloadJson = payload, state = "OK", createdAt = 3)
            val id = db.briefSliceDao().insert(slice)
            val failed = db.briefSliceDao().insert(slice.copy(seq = 2, state = "FAILED"))
            val existing = memos.add("TEMP", "明天 08:00 交原稿")
            val service = BriefSuggestionMemo(db)
            assertNull(service.prepare(failed, payload, 0))
            assertNull(service.prepare(id, payload, 4))
            assertNull(service.prepare(id, payload + " ", 0))
            val draft = requireNotNull(service.prepare(id, payload, 1))
            assertEquals("明天 08:00 交原稿", draft.text)
            assertEquals(listOf(existing), memos.temp().map { it.id })
            assertNull(service.save(draft, " "))
            val saved = (1..4).map { async { service.save(draft, "  核对改稿  ") } }.awaitAll()
            val memo = requireNotNull(db.memoDao().byId(requireNotNull(saved.first())))
            assertEquals(List(4) { memo.id }, saved)
            assertNotEquals(existing, memo.id)
            assertEquals(setOf(existing, memo.id), memos.temp().map { it.id }.toSet())
            assertEquals("核对改稿", memo.text)
            assertEquals("MANUAL", memo.origin)
            assertNull(memo.assignedTime)
            assertNull(memo.sourceMsgId)
            assertNull(memo.sourceApp)
            val stale = requireNotNull(service.prepare(id, payload, 0))
            db.openHelper.writableDatabase.execSQL(
                "UPDATE brief_slice SET payload_json = ? WHERE id = ?", arrayOf(payload + " ", id))
            assertNull(service.save(stale, "旧稿"))
            assertEquals(2, memos.temp().size)
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }
}
