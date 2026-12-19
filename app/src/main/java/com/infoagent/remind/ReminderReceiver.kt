package com.infoagent.remind

import com.infoagent.data.db.StoredContentEpoch
import com.infoagent.data.db.ContentDispatchBoundary
import android.app.Notification
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.island.NotificationFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** 精确闹钟到点回调：领取计划并尝试发送标准系统通知 */
class ReminderReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != "com.infoagent.action.REMINDER") return
        val app = context.applicationContext
        val reminderId = intent.getLongExtra("reminder_id", 0L)
        val key = ReminderScheduler.KEY_EPOCH
        val generation = if (intent.hasExtra(key)) intent.getLongExtra(key, -1L) else null
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                deliverReminderForGeneration(app, reminderId, generation)
            } catch (e: Exception) {
                Log.e("InfoAgentReminder", "Reminder delivery failed", e)
            } finally {
                pending.finish()
            }
        }
    }
}

/** 闹钟和后台任务都用数据库中的最新标题；已取消或重复的广播不再弹出。 */
internal suspend fun deliverReminder(app: Context, id: Long) = deliverReminder(app, id, null)

internal suspend fun deliverReminder(app: Context, id: Long, testSend: ((Int, Notification) -> Unit)?) =
    deliverReminderForGeneration(app, id, null, testSend)

internal suspend fun deliverReminderForGeneration(
    app: Context, id: Long, generation: Long?, testSend: ((Int, Notification) -> Unit)? = null,
) = ContentDispatchBoundary.dispatch { deliverReminderLocked(app, id, generation, testSend) }

private suspend fun deliverReminderLocked(app: Context, id: Long, generation: Long?, testSend: ((Int, Notification) -> Unit)?) {
    if (id <= 0) return
    val db = InfoAgentDatabase.get(app)
    if (!ReminderScheduler.acceptsGeneration(generation, StoredContentEpoch.current(db))) return
    val manager = NotificationManagerCompat.from(app)
    NotificationChannels.ensure(app)
    if (keyTimeChannel(app) != ReminderChannel.PERMITTED) return
    val dao = db.scheduleDao()
    val now = System.currentTimeMillis()
    val initial = dao.reminder(id) ?: return
    if (initial.kind == "MEMO_TRACKED" && !ReminderAttention.isDeliveryFresh(initial.fireAt, now)) return
    if (dao.claimReminder(id, now) == 0) return
    try {
        val reminder = dao.reminder(id) ?: return
        val title = (reminder.memoId?.let { db.memoDao().byId(it)?.text } ?: reminder.title)?.ifBlank { "提醒" } ?: "提醒"
        val time = java.time.Instant.ofEpochMilli(reminder.fireAt)
            .atZone(java.time.ZoneId.systemDefault()).toLocalTime().toString().take(5)
        val (notificationId, builder) = NotificationFactory(app, db).buildReminder(id, title, time)
        if (keyTimeChannel(app) != ReminderChannel.PERMITTED) {
            dao.releaseReminder(id, now)
            return
        }
        val tracked = reminder.kind == "MEMO_TRACKED"
        if (tracked) {
            val ticket = TrackedTap.issue(db, id, now) ?: run {
                dao.releaseReminder(id, now)
                return
            }
            builder.setContentTitle("待办到点")
                .setContentText("点开查看这条待办")
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setAutoCancel(false)
                .setContentIntent(ticket.open(app))
        }
        val notification = builder.build()
        if (!dao.stillOwnsReminderClaim(id, now)) return
        if (tracked && !ReminderAttention.isDeliveryFresh(reminder.fireAt, System.currentTimeMillis())) {
            dao.releaseReminder(id, now)
            return
        }
        if (testSend == null) {
            if (tracked) manager.notify(ReminderAttention.SYSTEM_TAG, notificationId, notification)
            else manager.notify(notificationId, notification)
        }
        else testSend(notificationId, notification)
    } catch (_: SecurityException) {
        // Permission can be revoked after both channel checks and before the system call.
        // Leave consent intact and release only this attempt; don't mark it delivered.
        dao.releaseReminder(id, now)
    } catch (e: Exception) {
        dao.releaseReminder(id, now)
        throw e
    }
}
