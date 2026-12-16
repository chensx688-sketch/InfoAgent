package com.infoagent.data.repo

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.MemoItemEntity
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
class BriefMemoActionTest {
    @Test fun duplicateTitlesStaleOrDeletedRowsCannotCompleteAnotherMemo() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = "brief-memo-action.db"
        context.deleteDatabase(file)
        val db = InfoAgentDatabase.build(context, file)
        try {
            val dao = db.memoDao()
            val repo = MemoRepository(db)
            val day = "2026-12-16"
            val first = dao.insert(MemoItemEntity(kind = "TEMP", text = "同名待办", sortOrder = 1,
                cycleDate = day, createdAt = 100, updatedAt = 100))
            val second = dao.insert(MemoItemEntity(kind = "DAILY", text = "同名待办", sortOrder = 2,
                cycleDate = day, createdAt = 200, updatedAt = 200))
            assertFalse(repo.completeFromBrief(first, "2026-12-15", 100))
            assertFalse(repo.completeFromBrief(first, day, 999))
            assertFalse(repo.completeFromBrief(999, day, 100))
            assertTrue(repo.completeFromBrief(second, day, 200))
            assertFalse(repo.completeFromBrief(second, day, 200))
            assertEquals(0L, dao.byId(first)?.done)
            assertEquals(1L, dao.byId(second)?.done)
            assertNull(db.scheduleDao().reminderOfMemo(second))
            assertTrue(repo.delete(first))
            assertFalse(repo.completeFromBrief(first, day, 100))
        } finally {
            db.close()
            context.deleteDatabase(file)
        }
    }
}
