package com.infoagent.data.repo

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
    fun `临时事件超过30天才归档`() = runBlocking {
        db = InfoAgentDatabase.build(context, "memo-temp.db")
        val repo = MemoRepository(db)
        val fresh = repo.add("TEMP", "明天的快递")
        val old = repo.add("TEMP", "一个月前的杂事")
        moveToDay(fresh, day2)
        moveToDay(old, "2026-09-01")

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
}
