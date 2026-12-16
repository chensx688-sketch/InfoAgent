package com.infoagent.remind

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

enum class ReminderSchedule { EXACT_ACCEPTED, INEXACT_ACCEPTED, WORK_ACCEPTED, NOT_ACCEPTED }
enum class ReminderChannel { PERMITTED, APP_BLOCKED, CHANNEL_BLOCKED, UNKNOWN }

data class ReminderReceipt(
    val saved: Boolean,
    val schedule: ReminderSchedule = ReminderSchedule.NOT_ACCEPTED,
    val channel: ReminderChannel = ReminderChannel.UNKNOWN,
) {
    val feedback: String get() = when {
        !saved -> "未能保存提醒，请核对截止时间"
        channel == ReminderChannel.APP_BLOCKED -> "提醒意愿已保存；应用通知权限关闭，开启后可重试"
        channel == ReminderChannel.CHANNEL_BLOCKED -> "提醒意愿已保存；关键时间提醒渠道关闭，开启后可重试"
        schedule == ReminderSchedule.NOT_ACCEPTED -> "提醒意愿已保存；系统未确认安排，可重试"
        channel == ReminderChannel.UNKNOWN -> "系统已接收安排；暂无法确认通知设置"
        schedule == ReminderSchedule.EXACT_ACCEPTED -> "系统已接收精确提醒安排"
        else -> "系统已接收安排，提醒可能延迟"
    }
}

/** Read platform capability without changing it. */
internal fun keyTimeChannel(context: Context): ReminderChannel {
    if (!NotificationManagerCompat.from(context).areNotificationsEnabled() ||
        (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(
            context, Manifest.permission.POST_NOTIFICATIONS,
        ) != PackageManager.PERMISSION_GRANTED)) return ReminderChannel.APP_BLOCKED
    val manager = context.getSystemService(NotificationManager::class.java) ?: return ReminderChannel.UNKNOWN
    val channel = manager.getNotificationChannel(NotificationChannels.KEY_TIME) ?: return ReminderChannel.UNKNOWN
    if (channel.importance == NotificationManager.IMPORTANCE_NONE ||
        (Build.VERSION.SDK_INT >= 28 && channel.group != null &&
            manager.getNotificationChannelGroup(channel.group)?.isBlocked == true)) return ReminderChannel.CHANNEL_BLOCKED
    return ReminderChannel.PERMITTED
}

internal suspend fun attemptReminderSchedule(
    exact: () -> Boolean,
    inexact: () -> Boolean,
    work: suspend () -> Boolean,
): ReminderSchedule = when {
    exact() -> ReminderSchedule.EXACT_ACCEPTED
    inexact() -> ReminderSchedule.INEXACT_ACCEPTED
    work() -> ReminderSchedule.WORK_ACCEPTED
    else -> ReminderSchedule.NOT_ACCEPTED
}
