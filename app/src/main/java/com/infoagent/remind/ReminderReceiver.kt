package com.infoagent.remind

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
internal suspend fun deliverReminder(app: Context, id: Long) {
    if (id <= 0) return
    val manager = NotificationManagerCompat.from(app)
    if (!manager.areNotificationsEnabled()) return
    if (android.os.Build.VERSION.SDK_INT >= 33 && androidx.core.content.ContextCompat.checkSelfPermission(
            app, android.Manifest.permission.POST_NOTIFICATIONS,
        ) != android.content.pm.PackageManager.PERMISSION_GRANTED
    ) return
    NotificationChannels.ensure(app)
    val dao = InfoAgentDatabase.get(app).scheduleDao()
    val now = System.currentTimeMillis()
    if (dao.claimReminder(id, now) == 0) return
    try {
        val reminder = dao.reminder(id) ?: return
        val title = reminder.title?.ifBlank { "提醒" } ?: "提醒"
        val time = java.time.Instant.ofEpochMilli(reminder.fireAt)
            .atZone(java.time.ZoneId.systemDefault()).toLocalTime().toString().take(5)
        val (notificationId, builder) = NotificationFactory(app, dao).buildReminder(id, title, time)
        com.infoagent.island.IslandRouter.decorate(
            app, builder,
            com.infoagent.island.IslandPayload(
                key = "reminder-$id", title = "提醒", content = title,
                deepLink = com.infoagent.island.IslandIntents.openApp(app, "memo"),
            ),
        )
        manager.notify(notificationId, builder.build())
    } catch (e: Exception) {
        dao.releaseReminder(id, now)
        throw e
    }
}
