package com.infoagent.remind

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

/** 精确闹钟到点回调：发高优先级通知 + 岛上提示 + 标记已触发 */
class ReminderReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != "com.infoagent.action.REMINDER") return
        val app = context.applicationContext
        val reminderId = intent.getLongExtra("reminder_id", 0L)
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                deliverReminder(app, reminderId)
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

internal suspend fun deliverReminder(app: Context, id: Long, testSend: ((Int, Notification) -> Unit)?) {
    if (id <= 0) return
    val manager = NotificationManagerCompat.from(app)
    NotificationChannels.ensure(app)
    if (keyTimeChannel(app) != ReminderChannel.PERMITTED) return
    val dao = InfoAgentDatabase.get(app).scheduleDao()
    val now = System.currentTimeMillis()
    if (dao.claimReminder(id, now) == 0) return
    try {
        val reminder = dao.reminder(id) ?: return
        val title = reminder.title?.ifBlank { "提醒" } ?: "提醒"
        val time = java.time.Instant.ofEpochMilli(reminder.fireAt)
            .atZone(java.time.ZoneId.systemDefault()).toLocalTime().toString().take(5)
        val (notificationId, builder) = NotificationFactory(app, dao).buildReminder(id, title, time)
        if (keyTimeChannel(app) != ReminderChannel.PERMITTED) {
            dao.releaseReminder(id, now)
            return
        }
        val notification = builder.build()
        if (testSend == null) manager.notify(notificationId, notification)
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
