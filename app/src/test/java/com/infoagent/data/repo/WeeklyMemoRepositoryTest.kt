package com.infoagent.data.repo

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.util.DayBoundary
import java.time.LocalDate
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class WeeklyMemoRepositoryTest {
    @Test fun movedRuleKeepsPastMemoAndStartsOnlyAtFutureWeekday() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val db = InfoAgentDatabase.build(app, "weekly-edit-r05.db")
        try {
            val repo = WeeklyMemoRepository(db)
            val monday = LocalDate.parse("2026-12-14")
            val id = repo.add("原计划", 1, monday.minusDays(1))
            assertEquals(id, repo.add(" 原计划 ", 1, monday.minusDays(1)))
            assertEquals(1, repo.emitToday(monday) { monday.toString() })
            val old = repo.observeEnabled().first().single()
            val duplicate = repo.add("新计划", 2, monday)
            assertEquals(WeeklyMemoRepository.Edit.DUPLICATE, repo.edit(old, "新计划", 2, monday))
            repo.disable(duplicate)
            val tuesday = monday.plusDays(1)
            assertEquals(WeeklyMemoRepository.Edit.SAVED, repo.edit(old, "新计划", 2, tuesday))
            assertEquals(WeeklyMemoRepository.Edit.UNAVAILABLE, repo.edit(old, "过时编辑", 3, tuesday))
            assertEquals(0, repo.emitToday(tuesday) { tuesday.toString() })
            assertEquals(0, repo.emitToday(monday) { monday.toString() })
            assertEquals(listOf("原计划"), db.memoDao().list(monday.toString(), "TEMP").map { it.text })
            val next = tuesday.plusWeeks(1)
            assertEquals(1, repo.emitToday(next) { next.toString() })
            assertEquals(listOf("新计划"), db.memoDao().list(next.toString(), "TEMP").map { it.text })
            assertEquals(0, repo.emitToday(next) { next.toString() })
            assertEquals(id, repo.observeEnabled().first().single().id)
        } finally { db.close() }
    }

    @Test fun ordinaryForegroundRefreshEmitsOnce() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val db = InfoAgentDatabase.build(app, "weekly-native-entry.db")
        try {
            val day = LocalDate.parse(DayBoundary.today())
            WeeklyMemoRepository(db).add("合成入口", day.dayOfWeek.value, day.minusDays(1))
            val entry = MemoRepository(db)
            entry.archiveBefore(day.toString())
            entry.archiveBefore(day.toString())
            assertEquals(listOf("合成入口"), db.memoDao().list(day.toString(), "TEMP").map { it.text })
        } finally { db.close() }
    }

    @Test fun archivedMissedAndDeletedOccurrencesNeverReplay() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        var db = InfoAgentDatabase.build(app, "weekly-native.db")
        val monday = LocalDate.parse("2026-12-14")
        var today = monday
        try {
            var repo = WeeklyMemoRepository(db)
            val rule = repo.add("合成每周事项", 1, monday)
            suspend fun issue(date: LocalDate = today) = repo.emitToday(date) { today.toString() }
            assertEquals(0, issue())
            today = monday.plusWeeks(2)
            assertEquals(0, issue(monday.plusWeeks(1)))
            assertEquals(1, List(2) { async { issue() } }.awaitAll().sum())
            assertTrue(db.memoDao().list(monday.plusWeeks(1).toString(), "TEMP").isEmpty())
            val memo = db.memoDao().list(today.toString(), "TEMP").single()
            assertNull(memo.assignedTime)
            assertNull(memo.sourceApp)
            assertNull(memo.sourceConv)
            assertNull(memo.sourceMsgId)
            db.memoDao().delete(memo.id)
            db.close()
            db = InfoAgentDatabase.build(app, "weekly-native.db")
            repo = WeeklyMemoRepository(db)
            assertEquals(0, issue())
            today = monday.plusWeeks(1)
            assertEquals(0, issue())
            today = monday.plusWeeks(3)
            assertEquals(1, issue())
            repo.disable(rule)
            today = monday.plusWeeks(4)
            assertEquals(0, issue())
        } finally { db.close() }
    }
}
