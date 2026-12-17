package com.infoagent.data.db

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.infoagent.data.export.ExportService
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
class BriefFollowupHistoryRoomTest {
    @Test fun explicitSaveRemainsLocalAndCannotCrossRevisionOrClear() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val file = "brief-followup-history-test.db"
        ctx.deleteDatabase(file)
        val db = InfoAgentDatabase.build(ctx, file)
        try {
            val first = BriefSliceEntity(id = 99, bizDate = "2026-12-17", seq = 1, trigger = "MANUAL",
                fromTs = 1, toTs = 2, state = "OK", createdAt = 97, payloadJson = """{"summary":"first"}""")
            val second = first.copy(id = 100, seq = 2)
            db.briefSliceDao().insert(first)
            db.briefSliceDao().insert(second)
            val gen = StoredContentEpoch.current(db)
            val one = BriefFollowupReceipt(first.id, BriefFollowupHistory.revision(first), gen,
                "one", "fixture question", "fixture answer never exported")
            val two = BriefFollowupReceipt(second.id, BriefFollowupHistory.revision(second), gen,
                "two", "other question", "other answer")
            val history = BriefFollowupHistory(db)
            assertTrue(history.observe(first).first().isEmpty())
            assertTrue(history.save(one))
            assertTrue(history.save(one))
            assertTrue(history.save(two))
            val stored = history.observe(first).first().single()
            assertEquals("one", stored.turnId)
            assertEquals("two", history.observe(second).first().single().turnId)
            assertFalse(ExportService(db).export().contains(one.answer))
            assertTrue(history.delete(stored))
            assertTrue(history.observe(first).first().isEmpty())
            assertTrue(history.save(one))
            db.openHelper.writableDatabase.execSQL("UPDATE brief_slice SET payload_json = 'changed' WHERE id = 99")
            assertEquals(0, db.briefFollowupHistoryDao().count(first.id))
            assertFalse(history.save(one))
            db.openHelper.writableDatabase.execSQL("DELETE FROM brief_slice WHERE id = 100")
            assertEquals(0, db.briefFollowupHistoryDao().count(second.id))
            StoredContentClear.run(db)
            db.briefSliceDao().insert(first)
            assertFalse(history.save(one))
            assertTrue(history.observe(first).first().isEmpty())
        } finally {
            db.close()
            ctx.deleteDatabase(file)
        }
    }
}
