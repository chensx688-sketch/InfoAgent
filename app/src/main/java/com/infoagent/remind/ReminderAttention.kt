package com.infoagent.remind

import android.app.NotificationManager
import android.content.Context

/** Ordinary opt-in alarms can leave an app-owned task, not a pinned OEM island. */
internal object ReminderAttention {
    const val SYSTEM_TAG = "for-you-reminder-attention"
    const val SYSTEM_GRACE_MS = 60_000L

    fun cancel(context: Context, notificationIds: List<Int>) {
        if (notificationIds.isEmpty()) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        notificationIds.toSet().forEach { id -> runCatching { manager.cancel(SYSTEM_TAG, id) } }
    }

    fun isDeliveryFresh(fireAt: Long, now: Long): Boolean =
        fireAt > 0 && fireAt <= now && now - fireAt <= SYSTEM_GRACE_MS
}
