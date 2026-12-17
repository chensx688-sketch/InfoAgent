package com.infoagent.data.repo
import com.infoagent.data.db.MemoItemEntity
import com.infoagent.data.util.DayBoundary
import kotlinx.coroutines.flow.first

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.infoagent.data.db.InfoAgentDatabase
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

/**
 * 用户反馈（2026-11-05）：每日必做隔天被清空 → 改为「顺延 + 重置勾选」；
 * 新增阶段事件：跨天保留，不参与日清。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class MemoRolloverTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var db: InfoAgentDatabase

    private val day1 = "2026-11-04"
    private val day2 = "2026-11-05"

    @After
    fun close() {
        if (::db.isInitialized) db.close()
    }

    private fun moveToDay(id: Long, day: String) {
        db.openHelper.writableDatabase.execSQL("UPDATE memo_item SET cycle_date = '$day' WHERE id = $id")
    }

    @Test
    fun archiveBrowserListsDistinctStoredDaysAndDoesNotMixLiveMemoState() = runBlocking {
        val name = "memo-history-browser.db"
        db = InfoAgentDatabase.build(context, name)
        val repo = MemoRepository(db)
        suspend fun add(day: String, text: String, done: Long) = db.memoDao().insert(MemoItemEntity(
            kind = "DAILY", text = text, cycleDate = day, done = done, sortOrder = 0L,
            createdAt = 1L, updatedAt = 1L,
        ))
        assertTrue(db.memoDao().observeArchiveDates().first().isEmpty())
        val archivedDone = add(day1, "完成历史", 1L)
        add(day1, "未完成历史", 0L)
        add(day2, "另一天", 1L)
        val today = "2026-11-06"
        val notArchived = add(today, "今日仍在", 1L)
        assertEquals(3, repo.archiveBefore(today))
        db.close()
        db = InfoAgentDatabase.build(context, name)
        val dao = db.memoDao()
        assertEquals(listOf(day2, day1), dao.observeArchiveDates().first())
        val snapshot = dao.observeArchive(day1).first()
        assertEquals(mapOf("完成历史" to 1L, "未完成历史" to 0L), snapshot.associate { it.text to it.done })
        assertEquals(listOf("另一天"), dao.observeArchive(day2).first().map { it.text })
        assertTrue(dao.observeArchive(today).first().isEmpty())
        assertEquals(0L, dao.byId(archivedDone)?.done)
        assertEquals(1L, dao.byId(notArchived)?.done)
    }

    @Test
    fun reorderUsesVisibleCohortAndPersistsWithoutCrossingCategoryOrDay() = runBlocking {
        val name = "memo-reorder-cohort.db"
        db = InfoAgentDatabase.build(context, name)
        val repo = MemoRepository(db)
        suspend fun seed(kind: String, day: String, text: String, ordinal: Long, done: Long = 0) =
            db.memoDao().insert(com.infoagent.data.db.MemoItemEntity(
                kind = kind, text = text, sortOrder = ordinal, done = done, cycleDate = day,
                createdAt = 1L, updatedAt = 1L,
            ))

        val dailyA = seed("DAILY", day1, "A", 7)
        val dailyDone = seed("DAILY", day1, "完成", 7, done = 1)
        val dailyB = seed("DAILY", day1, "B", 7)
        val dailyC = seed("DAILY", day1, "C", 8)
        val otherDay = seed("DAILY", day2, "隔日", 1)
        val tempA = seed("TEMP", day1, "临时 A", 1)
        val tempDone = seed("TEMP", day1, "临时已做", 2, done = 1)
        val tempB = seed("TEMP", day1, "临时 B", 3)
        val stageA = seed("STAGE", day1, "阶段 A", 1)
        val stageDone = seed("STAGE", day1, "阶段已做", 2, done = 1)
        val stageB = seed("STAGE", day2, "阶段 B", 3)

        assertEquals(listOf(dailyA, dailyDone, dailyB, dailyC), db.memoDao().list(day1, "DAILY").map { it.id })
        repo.move(dailyA, 1, dailyB)
        repo.move(dailyA, 1, dailyB) // stale/double-trigger must not additionally swap C
        repo.move(tempB, -1, tempA)
        repo.move(stageA, 1, stageB)
        repo.move(dailyA, 1, tempA) // reject a cross-category target
        repo.move(otherDay, -1, dailyB) // reject a cross-day target for DAILY

        db.close()
        db = InfoAgentDatabase.build(context, name)
        assertEquals(listOf(dailyB, dailyDone, dailyA, dailyC), db.memoDao().list(day1, "DAILY").map { it.id })
        assertEquals(listOf(otherDay), db.memoDao().list(day2, "DAILY").map { it.id })
        assertEquals(listOf(tempB, tempDone, tempA), db.memoDao().list(day1, "TEMP").map { it.id })
        assertEquals(listOf(stageB, stageDone, stageA), db.memoDao().listKind("STAGE").map { it.id })
    }

    @Test
    fun `每日必做隔天顺延并重置勾选，不删除`() = runBlocking {
        db = InfoAgentDatabase.build(context, "memo-rollover.db")
        val repo = MemoRepository(db)
        val id = repo.add("DAILY", "健身 45 分钟")
        repo.toggleDone(id, true)
        moveToDay(id, day1)

        repo.archiveBefore(day2)

        val today = repo.daily(day2)
        assertEquals("条目不应当消失", 1, today.size)
        assertEquals("健身 45 分钟", today.first().text)
        assertEquals("新的一天应重置勾选", 0L, today.first().done)
        assertTrue("应保留昨天的完成记录", repo.archiveOf(day1).any { it.text == "健身 45 分钟" })
    }

    @Test
    fun `阶段事件不参与日清，只能手动删除`() = runBlocking {
        db = InfoAgentDatabase.build(context, "memo-stage.db")
        val repo = MemoRepository(db)
        val id = repo.add("STAGE", "项目上线前准备")
        moveToDay(id, day1)

        repo.archiveBefore(day2)

        val stage = repo.stage()
        assertEquals("阶段事件必须保留", 1, stage.size)
        assertEquals("项目上线前准备", stage.first().text)
        assertTrue("阶段事件不应进入每日必做", repo.daily(day2).isEmpty())
        assertTrue("阶段事件不应被当成过期临时事件归档", repo.archiveOf(day1).none { it.text == "项目上线前准备" })
    }

    @Test
    fun `已完成的临时事件超过30天才归档`() = runBlocking {
        db = InfoAgentDatabase.build(context, "memo-temp.db")
        val repo = MemoRepository(db)
        val fresh = repo.add("TEMP", "明天的快递")
        val old = repo.add("TEMP", "一个月前的杂事")
        moveToDay(fresh, day2)
        moveToDay(old, "2026-09-01")
        repo.toggleDone(old, true)

        repo.archiveBefore(day2)

        val temps = repo.temp(day2).map { it.text }
        assertTrue("近期临时事件要留着", "明天的快递" in temps)
        assertTrue("超期临时事件应被归档", temps.none { it == "一个月前的杂事" })
        assertTrue(repo.archiveOf("2026-09-01").any { it.text == "一个月前的杂事" })
    }

    @Test
    fun dailyAlarmKeepsLocalTimeAndCanBeReconciled() = runBlocking {
        db = InfoAgentDatabase.build(context, "memo-alarm.db")
        val repo = MemoRepository(db)
        fun at(day: String) = java.time.LocalDate.parse(day).atTime(8, 15)
            .atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        val id = repo.add("DAILY", "记录", at(day1))
        moveToDay(id, day1)
        repo.toggleDone(id, true)
        repo.archiveBefore(day2)
        assertEquals(at(day2), db.memoDao().byId(id)?.assignedTime)
        assertEquals(listOf(id), db.memoDao().missingReminders(at(day2) - 1))
        db.scheduleDao().insertReminder(com.infoagent.data.db.ReminderEntity(
            memoId = id, title = "记录", kind = "MEMO", fireAt = at(day2)))
        assertTrue(db.memoDao().missingReminders(at(day2) - 1).isEmpty())
    }

    @Test
    fun messageActionsShareOneMemoAndOpenItsOrigin() = runBlocking {
        db = InfoAgentDatabase.build(context, "memo-ref.db")
        val repo = MemoRepository(db)
        val source = MessageRepository(db).ingest(IncomingMessage(
            "wechat", "group", "小组", "老师", "IN", "text", "周五交报告", 2000,
        )) as IngestResult.Created
        val id = requireNotNull(repo.addFromMessage(source.id))
        assertEquals(id, repo.addFromMessage(source.id))
        assertEquals(1, repo.temp().size)
        assertEquals(null, repo.addFromMessage(999))
        val focus = repo.sourceFocus(repo.temp().single())
        assertEquals(1, focus.focusedCount)
        assertEquals(source.id, focus.rows.single { it.focused }.msg.id)
    }

    @Test
    fun memoryCorrectionAndRestoreKeepOneCurrentValue() = runBlocking {
        db = InfoAgentDatabase.build(context, "memory-edit.db")
        val dao = db.memoryDao()
        val id = dao.insertFact(com.infoagent.data.db.MemoryFactEntity(
            category = "PREFERENCE", subject = "地点", factText = "图书馆", confidence = 60, evidenceCount = 2,
            sourceRefs = "[1]", status = "EDITED", createdAt = 1, updatedAt = 1,
        ))
        assertTrue(dao.editFact(id, " 自习室 ", 2))
        assertTrue(!dao.editFact(id, "旧页面的编辑", 3))
        assertEquals("自习室", dao.topActiveFacts(10).single().factText)
        assertEquals("[1]", dao.activeFacts(10).single().sourceRefs)
        assertEquals("图书馆", dao.expiredFacts(10).single().factText)
        dao.restore(id, 4)
        assertEquals("图书馆", dao.topActiveFacts(10).single().factText)
        assertEquals("自习室", dao.expiredFacts(10).single().factText)
    }

    @Test fun aiDeadlineRequiresExplicitConsentAndLegacyStoredReminderIsPreserved() = runBlocking {
        val name = "memo-ai-confirmation.db"
        db = InfoAgentDatabase.build(context, name)
        val now = 1000L
        val future = 2000L
        val scheduler = com.infoagent.remind.ReminderScheduler
        suspend fun seed(origin: String, time: Long?, done: Long = 0L) =
            db.memoDao().insert(com.infoagent.data.db.MemoItemEntity(
                kind = "TEMP", text = origin, sortOrder = 0, cycleDate = day1,
                assignedTime = time, origin = origin, done = done, createdAt = 1, updatedAt = 1,
            ))
        val pending = seed("AI", future)
        val legacy = seed("AI", future)
        val manual = seed("MANUAL", future)
        val noTime = seed("AI", null)
        val past = seed("AI", now)
        val done = seed("AI", future, 1)
        val existing = db.scheduleDao().insertReminder(
            com.infoagent.data.db.ReminderEntity(kind = "MEMO", memoId = legacy, fireAt = future),
        )
        assertEquals(listOf(manual), db.memoDao().missingReminders(now))
        assertEquals(null, db.scheduleDao().reminderOfMemo(pending))
        assertEquals(existing, db.scheduleDao().pendingReminders(now).single().id)
        for (id in listOf(noTime, past, done, manual)) {
            assertEquals(null, scheduler.persistAiConfirmation(db, id, now))
        }
        val explicitlySet = requireNotNull(scheduler.persistAiConfirmation(db, pending, now)).second
        assertEquals("AI_CONFIRMED", db.memoDao().byId(pending)?.origin)
        assertEquals(explicitlySet.id, scheduler.persistAiConfirmation(db, pending, now)?.second?.id)
        db.close()
        db = InfoAgentDatabase.build(context, name)
        assertEquals(setOf(existing, explicitlySet.id), db.scheduleDao().pendingReminders(now).map { it.id }.toSet())
        db.scheduleDao().deleteReminder(explicitlySet.id)
        assertEquals(setOf(manual, pending), db.memoDao().missingReminders(now).toSet())
        assertEquals("AI", db.memoDao().byId(legacy)?.origin)
    }

    @Test fun allPendingTempSurvivesMidnightRetentionAndDatabaseReopen() = runBlocking {
        val name = "memo-cross-day-dated.db"
        db = InfoAgentDatabase.build(context, name)
        val yesterday = "2026-12-15"
        val today = "2026-12-16"
        val ancient = "2026-10-01"
        val futureDeadline = DayBoundary.dayRange("2027-01-06")[0] + 34_567L
        suspend fun seed(day: String, label: String, time: Long?, origin: String, done: Long = 0): Long =
            db.memoDao().insert(MemoItemEntity(kind = "TEMP", cycleDate = day, text = label, assignedTime = time,
                sortOrder = 17, origin = origin, done = done, createdAt = 123, updatedAt = 456))
        val beforeMidnight = seed(yesterday, "AI deadline", futureDeadline, "AI")
        val oldFuture = seed(ancient, "manual future date", futureDeadline + 2, "MANUAL")
        val oldDone = seed(ancient, "done", futureDeadline, "MANUAL", done = 1)
        val oldUndated = seed(ancient, "undated", null, "AI")
        val recentUndated = seed(yesterday, "still pending", null, "AI")
        val oldElapsed = seed(ancient, "aged deadline", DayBoundary.dayRange("2026-11-01")[0], "AI")
        val sameDay = seed(today, "today's work", futureDeadline, "MANUAL")
        val dao = db.memoDao()
        val repo = MemoRepository(db)
        val original = dao.byId(beforeMidnight)
        val originalUndated = dao.byId(oldUndated)
        assertEquals(listOf(beforeMidnight, recentUndated), repo.tempFlow(yesterday).first().map { it.id })
        repo.archiveBefore(today)
        assertEquals(listOf(sameDay), repo.tempFlow(today).first().map { it.id })
        assertEquals(listOf(oldElapsed, beforeMidnight, oldFuture, oldUndated, recentUndated),
            repo.crossDayOpenTempFlow(today).first().map { it.id })
        assertEquals(original, dao.byId(beforeMidnight))
        assertEquals(null, dao.byId(oldDone))
        assertEquals(originalUndated, dao.byId(oldUndated))
        assertTrue(repo.archiveOf(ancient).none { it.memoId == oldElapsed || it.memoId == oldUndated })
        val tomorrow = DayBoundary.dayRange(today)[1] + 1
        val agendaIds = dao.agenda(today, tomorrow).first().map { it.id }.toSet()
        assertTrue(recentUndated in agendaIds && oldUndated !in agendaIds)
        assertTrue(dao.missingReminders(DayBoundary.dayRange(today)[0]).none { it == oldUndated || it == recentUndated })
        repo.toggleDone(beforeMidnight, true)
        repo.toggleDone(recentUndated, true)
        assertEquals(listOf(oldElapsed, oldFuture, oldUndated),
            repo.crossDayOpenTempFlow(today).first().map { it.id })
        assertTrue(dao.agenda(today, tomorrow).first().none { it.id == recentUndated })
        db.close()
        db = InfoAgentDatabase.build(context, name)
        val restarted = MemoRepository(db)
        assertEquals(listOf(oldElapsed, oldFuture, oldUndated), restarted.crossDayOpenTempFlow(today).first().map { it.id })
        restarted.archiveBefore("2027-02-07")
        assertEquals(listOf(oldElapsed, sameDay, oldFuture, oldUndated),
            restarted.crossDayOpenTempFlow("2027-02-07").first().map { it.id })
        assertTrue(restarted.archiveOf(yesterday).any { it.memoId == beforeMidnight })
        assertTrue(restarted.archiveOf(ancient).none { it.memoId == oldFuture })
    }

}
