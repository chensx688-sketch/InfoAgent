package com.infoagent.data.export

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.MemoItemEntity
import com.infoagent.data.db.RecycleEntity
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class RecycleSettingsFlowTest {
    @Test
    fun sameNumericIdConflictPreservesExistingAndTrashedRowsAndDoesNotSync() = runBlocking<Unit> {
        val db = InfoAgentDatabase.build(ApplicationProvider.getApplicationContext<Context>(), "recycle-settings-conflict.db")
        try {
            val controller = RecycleController(db)
            val id = 8L
            db.memoDao().insert(MemoItemEntity(id = id, kind = "TEMP", text = "Existing", sortOrder = 1,
                cycleDate = "2026-01-01", createdAt = 10, updatedAt = 10))
            controller.softDelete("memo_item", JSONObject().put("id", id).put("kind", "TEMP")
                .put("text", "Trashed").put("cycle_date", "2026-01-01"))
            val recycle = db.memoryDao().recycleList(0, 50).single()
            val synced = mutableListOf<Long>()
            assertEquals(RecycleController.RestoreResult.Conflict, controller.restoreAndSync(recycle.id) { synced += it })
            assertEquals("Existing", db.memoDao().byId(id)?.text)
            assertEquals(recycle, db.memoryDao().recycle(recycle.id))
            assertTrue(synced.isEmpty())

            db.openHelper.writableDatabase.execSQL("DELETE FROM memo_item WHERE id = ?", arrayOf(id))
            val restored = controller.restoreAndSync(recycle.id) { memoId ->
                assertEquals("Trashed", db.memoDao().byId(memoId)?.text)
                synced += memoId
                error("Fixture scheduler failure")
            }
            assertEquals(RecycleController.RestoreResult.Restored(id, reminderSyncFailed = true), restored)
            assertEquals(listOf(id), synced)
            assertNull(db.memoryDao().recycle(recycle.id))
            assertEquals("Trashed", db.memoDao().byId(id)?.text)
        } finally {
            db.close()
        }
    }

    @Test
    fun equalDeletedTimesDoNotHideTheFiftyFirstLiveRow() = runBlocking<Unit> {
        val db = InfoAgentDatabase.build(ApplicationProvider.getApplicationContext<Context>(), "recycle-settings-paging.db")
        try {
            val dao = db.memoryDao()
            repeat(51) { dao.insertRecycle(RecycleEntity(kind = "memo_item", payload = "{}", deletedAt = 10, expireAt = 100)) }
            dao.insertRecycle(RecycleEntity(kind = "memo_item", payload = "{}", deletedAt = 11, expireAt = 20))
            val first = dao.recycleList(20, 51).take(50)
            assertEquals((51L downTo 2L).toList(), first.map { it.id })
            val cursor = first.last()
            assertEquals(listOf(1L), dao.recycleListBefore(20, cursor.deletedAt, cursor.id, 51).map { it.id })
            assertEquals(52L, dao.recycle(52L)?.id)
        } finally {
            db.close()
        }
    }
}
