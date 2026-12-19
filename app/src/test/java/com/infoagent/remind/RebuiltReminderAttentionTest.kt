package com.infoagent.remind

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.ReminderEntity
import com.infoagent.data.db.StoredContentClear
import com.infoagent.data.repo.MemoRepository
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode
import org.robolectric.shadows.ShadowAlarmManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class RebuiltReminderAttentionTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private fun fresh(): InfoAgentDatabase {
        InfoAgentDatabase.resetSingletonForTest()
        app.deleteDatabase("info_agent.db")
        return InfoAgentDatabase.get(app)
    }

    @Test fun humanScheduledAlarmIsOrdinaryAndClosingVisibilityDoesNotFinishTheTask() = runBlocking<Unit> {
        val db = fresh()
        // This synthetic Android test enters from the real persisted alarm and uses the real receiver.
        assertTrue(db.scheduleDao().pendingReminders(System.currentTimeMillis()).isEmpty())
        val manager = app.getSystemService(NotificationManager::class.java)
        val clock = app.getSystemService(AlarmManager::class.java)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        shadowOf(manager).setNotificationsEnabled(true)
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        NotificationChannels.ensure(app)
        val deadline = System.currentTimeMillis() + 4_500L
        val manual = MemoRepository(db).add("TEMP", "合成待办，用于本机提醒", deadline, reminderLeadMinutes = 0)
        val id = requireNotNull(ReminderScheduler.sync(app, manual))
        val row = requireNotNull(db.scheduleDao().trackedMemoAttention(id))
        assertFalse(row.isDueAt(deadline - 1))
        assertEquals("MEMO_TRACKED", db.scheduleDao().reminder(id)?.kind)
        val scheduled: PendingIntent = requireNotNull(shadowOf(clock).peekNextScheduledAlarm()?.operation)
        withTimeout(8_000L) { while (System.currentTimeMillis() < deadline) delay(15) }
        scheduled.send()
        withTimeout(8_000L) {
            while (manager.activeNotifications.none { it.tag == ReminderAttention.SYSTEM_TAG }) {
                shadowOf(Looper.getMainLooper()).idle()
                delay(15L)
            }
        }
        val card = manager.activeNotifications.single { it.tag == ReminderAttention.SYSTEM_TAG }
        assertFalse(card.notification.flags and Notification.FLAG_ONGOING_EVENT != 0)
        assertFalse(card.notification.extras.getBoolean("android.requestPromotedOngoing"))
        assertEquals("点开查看这条待办", card.notification.extras.getString(Notification.EXTRA_TEXT))
        val target = requireNotNull(TrackedTap.from(shadowOf(card.notification.contentIntent).savedIntent))
        assertEquals(id, target.id)
        assertEquals(row.epoch, target.epoch)
        assertEquals(manual, db.scheduleDao().trackedTap(id, target.token, target.epoch, target.revision)?.memoId)
        assertFalse(card.notification.extras.toString().contains("合成待办，用于本机提醒"))
        // Dismissal is not completion. An owned tag cannot cancel another same-number notice.
        manager.notify("synthetic-neighbor", card.id, card.notification)
        manager.cancel(ReminderAttention.SYSTEM_TAG, card.id)
        assertEquals(0L, db.memoDao().byId(manual)?.done)
        val bound = db.scheduleDao().observeTrackedMemoAttention().first().single()
        assertTrue(bound.isDueAt(deadline - 1)) // a prior claim survives wall-clock rollback
        assertTrue(ReminderScheduler.completeAttention(app, bound, now = { deadline - 1 }))
        assertEquals(1L, db.memoDao().byId(manual)?.done)
        assertTrue(db.scheduleDao().observeTrackedMemoAttention().first().isEmpty())
        assertEquals(listOf("synthetic-neighbor"), manager.activeNotifications.map { it.tag })
        scheduled.send() // duplicate system callback cannot alert again after exact completion
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun pastTrackedOwnerRemainsLocalButDoesNotReplayAndClearRejectsAReusedNumber() = runBlocking<Unit> {
        val db = fresh()
        val past = System.currentTimeMillis() - 120_000L
        val memoDao = db.memoDao()
        val schedules = db.scheduleDao()
        val firstId = MemoRepository(db).add("TEMP", "合成待办旧轮", past, reminderLeadMinutes = 0)
        val row = requireNotNull(memoDao.byId(firstId))
        val oldId = schedules.insertReminder(ReminderEntity(kind = "MEMO_TRACKED", memoId = firstId,
            title = row.text, fireAt = past))
        val old = requireNotNull(schedules.trackedMemoAttention(oldId))
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        NotificationChannels.ensure(app)
        var attempts = 0
        deliverReminderForGeneration(app, oldId, 0L) { _, _ -> attempts++ }
        ReminderScheduler.rescheduleAll(app)
        assertEquals(0, attempts)
        assertEquals(0L, schedules.reminder(oldId)?.fired)
        assertTrue(schedules.trackedMemoAttention(oldId)?.isDueAt(System.currentTimeMillis()) == true)
        StoredContentClear.run(db)
        // Explicit row IDs and clocks are reused to test the authorization boundary, not a normal import.
        memoDao.insert(row)
        schedules.insertReminder(ReminderEntity(id = oldId, kind = "MEMO_TRACKED", memoId = firstId,
            title = row.text, fireAt = past))
        assertFalse(ReminderScheduler.completeAttention(app, old))
        assertEquals(0L, memoDao.byId(firstId)?.done)
        val replacement = requireNotNull(schedules.trackedMemoAttention(oldId))
        assertTrue(replacement.epoch > old.epoch)
        assertTrue(ReminderScheduler.completeAttention(app, replacement))
        assertEquals(1L, memoDao.byId(firstId)?.done)
    }
}
