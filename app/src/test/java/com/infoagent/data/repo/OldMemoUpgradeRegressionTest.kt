package com.infoagent.data.repo

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.MemoAiOrigin
import com.infoagent.data.db.MemoItemEntity
import com.infoagent.data.db.MemoSourceEntity
import com.infoagent.data.db.ReminderEntity
import com.infoagent.data.util.DayBoundary
import com.infoagent.ui.memos.groupCrossDayOpenMemos
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class OldMemoUpgradeRegressionTest {
    private val today = "2026-12-16"
    private val yesterday = "2026-12-15"
    private val older = "2026-11-16"
    private val tomorrow get() = DayBoundary.dayRange("2026-12-17")[0]
    private val now get() = DayBoundary.dayRange(today)[0] + 3600000L

    @Test fun upgradeWasVisibilityOnlyAndOlderUndatedNoLongerFloodsToday() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "memo-upgrade-preexisting-v14.db"
        val before = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name(name)
                .callback(object : SupportSQLiteOpenHelper.Callback(14) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        val schema = requireNotNull(javaClass.classLoader?.getResourceAsStream("schemas/14.json"))
                            .bufferedReader().use { JSONObject(it.readText()).getJSONObject("database") }
                        val entities = schema.getJSONArray("entities")
                        for (index in 0 until entities.length()) {
                            val entity = entities.getJSONObject(index)
                            val table = entity.getString("tableName")
                            fun sql(value: String) = value.replace("\${TABLE_NAME}", table)
                            db.execSQL(sql(entity.getString("createSql")))
                            val indices = entity.optJSONArray("indices") ?: continue
                            for (i in 0 until indices.length()) {
                                db.execSQL(sql(indices.getJSONObject(i).getString("createSql")))
                            }
                        }
                        db.execSQL("CREATE TABLE room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)")
                        db.execSQL("INSERT INTO room_master_table (id, identity_hash) VALUES(42,?)",
                            arrayOf(schema.getString("identityHash")))
                    }
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) =
                        error("Fixture must be opened as a historical database, not silently upgraded")
                }).build(),
        )
        val items = before.writableDatabase
        assertEquals(14, items.version)
        val records = linkedMapOf<Long, MemoItemEntity>()
        fun add(
            text: String, day: String, origin: String = "MANUAL", time: Long? = null,
            done: Long = 0, kind: String = "TEMP",
        ): Long {
            val id = records.size.toLong() + 1
            val stamp = DayBoundary.dayRange(day)[0]
            items.execSQL("INSERT INTO memo_item(id,kind,text,sort_order,done,cycle_date,assigned_time,origin,created_at,updated_at) " +
                "VALUES(?,?,?,0,?,?,?,?,?,?)", arrayOf(id, kind, text, done, day, time, origin, stamp, stamp))
            records[id] = MemoItemEntity(id = id, kind = kind, text = text, sortOrder = 0, done = done,
                cycleDate = day, assignedTime = time, origin = origin, createdAt = stamp, updatedAt = stamp)
            return id
        }
        val lastNight = add("yesterday, incomplete", yesterday)
        val thisMorning = add("today, incomplete", today)
        val previousMonthManual = add("older manual note", older)
        val previousMonthAi = add("older AI note", older, origin = "AI")
        items.execSQL("INSERT INTO memo_source(memo_id,msg_id) VALUES(?,1073)", arrayOf(previousMonthAi))
        val completed = add("completed", "2026-11-10", done = 1)
        val activeConfirmed = add("confirmed upcoming deadline", older, time = now + 60000L, origin = "AI_CONFIRMED")
        val overdue = add("dated overdue", older, time = DayBoundary.dayRange(older)[0] + 600L)
        val future = add("dated beyond today", older, time = tomorrow + 600L)
        val standing = add("long-running manual project", older, kind = "STAGE")
        val reminderId = 102L
        val datedAlarm = ReminderEntity(id = reminderId, kind = "MEMO", memoId = activeConfirmed, fireAt = now + 60000L)
        items.execSQL("INSERT INTO reminder(id,kind,memo_id,fire_at,fired) VALUES(?,?,?,?,0)",
            arrayOf(reminderId, datedAlarm.kind, datedAlarm.memoId, datedAlarm.fireAt))
        items.execSQL("INSERT INTO memo_archive(memo_id,archived_date,text,done) VALUES(975,?,'already archived',0)",
            arrayOf(older))

        // Exact production agenda conditions from v1.10.9 and v1.10.10. Neither
        // is a write; both read the same v14 file, as an ordinary app upgrade does.
        fun previousAgenda(includeAllOpenUndated: Boolean): Set<Long> {
            val timeScope = if (includeAllOpenUndated) "(cycle_date=? OR (cycle_date < ? AND done=0))"
                else "cycle_date=?"
            val query = "SELECT id FROM memo_item WHERE kind='DAILY' OR " +
                "(kind='TEMP' AND assigned_time IS NULL AND $timeScope) OR " +
                "(assigned_time IS NOT NULL AND assigned_time < ?)"
            val args = if (includeAllOpenUndated) arrayOf(today, today, tomorrow) else arrayOf(today, tomorrow)
            return items.query(query, args).use { rows ->
                buildSet { while (rows.moveToNext()) add(rows.getLong(0)) }
            }
        }
        val old = previousAgenda(false)
        val released = previousAgenda(true)
        assertEquals(setOf(thisMorning, activeConfirmed, overdue), old)
        assertEquals(setOf(lastNight, previousMonthManual, previousMonthAi), released - old)
        val oldAi = records[previousMonthAi]
        val oldManual = records[previousMonthManual]
        val rowCount = items.query("SELECT COUNT(*) FROM memo_item").use { it.moveToFirst(); it.getInt(0) }
        before.close()

        val after = InfoAgentDatabase.build(context, name)
        try {
            val repo = MemoRepository(after)
            val current = after.memoDao()
            assertEquals(rowCount, after.openHelper.writableDatabase.query("SELECT COUNT(*) FROM memo_item").use {
                it.moveToFirst(); it.getInt(0)
            })
            repo.archiveBefore(today)
            assertEquals(setOf(thisMorning, lastNight, activeConfirmed, overdue),
                current.agenda(today, tomorrow).first().map { it.id }.toSet())
            val sections = groupCrossDayOpenMemos(repo.crossDayOpenTempFlow(today).first(), today)
            assertEquals(setOf(previousMonthManual, previousMonthAi), sections.olderUndated.map { it.id }.toSet())
            assertEquals(setOf(lastNight, activeConfirmed, overdue, future), sections.nearby.map { it.id }.toSet())
            val retainedAi = requireNotNull(current.byId(previousMonthAi))
            val retainedManual = requireNotNull(current.byId(previousMonthManual))
            // Keep every historical field; this upgrade only adds unproven AI provenance.
            assertEquals(requireNotNull(oldAi).copy(aiOriginProof = MemoAiOrigin.UNKNOWN), retainedAi)
            assertEquals(requireNotNull(oldManual).copy(aiOriginProof = MemoAiOrigin.UNKNOWN), retainedManual)
            assertEquals(MemoAiOrigin.UNKNOWN, retainedAi.aiOriginProof)
            assertEquals(MemoAiOrigin.UNKNOWN, retainedManual.aiOriginProof)
            assertEquals(1073L, current.sourcesOfMemo(previousMonthAi).single().msgId)
            assertEquals(datedAlarm, after.scheduleDao().reminder(reminderId))
            assertNotNull(current.byId(standing))
            assertNull(current.byId(completed))
            assertNull(current.byId(975))
            assertTrue(repo.archiveOf(older).any { it.memoId == 975L })
        } finally { after.close() }
    }

    @Test fun explicitMoveKeepsIdentityAndDoesNotAddADeadlineOrReminder() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = InfoAgentDatabase.build(context, "memo-explicit-move-old-v14.db")
        try {
            val repo = MemoRepository(db)
            val dao = db.memoDao()
            val memo = MemoItemEntity(kind = "TEMP", text = "saved synthetic task", cycleDate = older,
                sortOrder = 20, createdAt = 7, updatedAt = 8, origin = "AI")
            val id = dao.insert(memo)
            dao.insertSource(MemoSourceEntity(id, 2273))
            val dated = dao.insert(memo.copy(text = "dated", assignedTime = tomorrow))
            val done = dao.insert(memo.copy(text = "done", done = 1))
            assertFalse(repo.moveOlderUndatedToToday(dated, today, now))
            assertFalse(repo.moveOlderUndatedToToday(done, today, now))
            assertTrue(repo.moveOlderUndatedToToday(id, today, now))
            assertFalse(repo.moveOlderUndatedToToday(id, today, now + 1))
            val moved = requireNotNull(dao.byId(id))
            assertEquals(memo.copy(id = id, cycleDate = today, sortOrder = 1, updatedAt = now), moved)
            assertEquals(2273L, dao.sourcesOfMemo(id).single().msgId)
            assertEquals(listOf(id), dao.agenda(today, tomorrow).first().map { it.id })
            assertTrue(dao.missingReminders(now - 1).none { it == id })
            assertTrue(db.openHelper.writableDatabase.query("SELECT 1 FROM reminder WHERE memo_id=?", arrayOf(id)).use {
                !it.moveToFirst()
            })
        } finally { db.close() }
    }
}
