package com.infoagent.capture

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.os.Build

/** 通知使用权状态与引导（§5 权限横幅 / 阶段 3 验收） */
object NotificationAccess {

    fun isGranted(context: Context): Boolean = runCatching {
        val component = ComponentName(context, NotifyCaptureService::class.java)
        @Suppress("DEPRECATION")
        val service = context.packageManager.getServiceInfo(component, 0)
        if (!service.enabled || !service.applicationInfo.enabled ||
            service.permission != "android.permission.BIND_NOTIFICATION_LISTENER_SERVICE") return@runCatching false
        if (Build.VERSION.SDK_INT >= 27) {
            context.getSystemService(NotificationManager::class.java)
                ?.isNotificationListenerAccessGranted(component) == true
        } else {
            // API 26 lacks the public component-specific query. Read, never modify, the exact list.
            Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners").orEmpty()
                .split(':').any { ComponentName.unflattenFromString(it) == component }
        }
    }.getOrDefault(false)

    fun openSettings(context: Context) {
        val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
            .onFailure {
                runCatching {
                    context.startActivity(
                        Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                }
            }
    }
}