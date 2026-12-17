package com.infoagent.cloud

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.infoagent.BuildConfig
import com.infoagent.MainActivity
import com.infoagent.data.settings.CloudSettings
import com.infoagent.remind.NotificationChannels
import java.util.concurrent.TimeUnit

/**
 * 每日云端任务：检查更新（有新版本发通知）+ 上报健康快照。
 * 只在用户开启“云端检查”后执行；失败不重试（下次定时再说），避免无网时反复唤醒。
 */
class CloudWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val settings = CloudSettings(applicationContext)
        // 更新检查与状态上报分开：即使用户关掉上报，也应该能每天收一次新版本通知
        if (settings.autoUpdate()) {
            val (urls, token) = settings.savedUpdateRequest()
            val check = UpdateChecker(applicationContext, token = token).checkAny(urls, BuildConfig.VERSION_CODE)
            settings.setLastCheck(check, describe(check))
            if (check is UpdateCheck.Available) {
                recordOnlyDeliveredUpdate(check.info.versionCode, settings.lastNotifiedVersion(),
                    deliver = { notifyUpdate(check.info) }, record = settings::setLastNotifiedVersion)
            }
        }

        try {
            val config = settings.activeReportConfig() ?: return Result.success()
            val snapshot = HealthCollector.collect(applicationContext)
            if (settings.activeReportConfig() != config) return Result.success()
            val result = HealthReporter().report(config, snapshot)
            settings.setLastReport(result.getOrElse { "上报失败，请检查连接" })
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            settings.setLastReport("上报失败，请检查本机设置和连接")
        }
        return Result.success()
    }

    private fun describe(check: UpdateCheck): String = when (check) {
        is UpdateCheck.Available -> "发现新版本 ${check.info.versionName}（${check.info.versionCode}）"
        UpdateCheck.Latest -> "已是最新版本"
        is UpdateCheck.Unsupported -> "新版本 ${check.info.versionName} 需要 Android ${check.info.minSdk}+，当前装不了"
        is UpdateCheck.Failed -> check.reason
    }

    private fun notifyUpdate(info: UpdateInfo): Boolean {
        NotificationChannels.ensure(applicationContext)
        val intent = Intent(applicationContext, MainActivity::class.java)
            // 直达设置页的「更新」段落，不用用户自己去翻
            .putExtra("open", "settings")
            .putExtra("section", "cloud")
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val pending = PendingIntent.getActivity(
            applicationContext,
            7301,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(applicationContext, NotificationChannels.CLOUD)
            .setSmallIcon(com.infoagent.R.drawable.ic_launcher)
            .setContentTitle(applicationContext.getString(com.infoagent.R.string.app_update_title,
                applicationContext.getString(com.infoagent.R.string.app_name), info.versionName))
            .setContentText(info.notes.ifBlank { "点开设置页下载并安装" })
            .setStyle(NotificationCompat.BigTextStyle().bigText(info.notes.ifBlank { "点开设置页下载并安装" }))
            .setContentIntent(pending)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .build()
        // Android 13+ 用户可以在系统里关掉通知权限；没权限时 notify() 会抛 SecurityException，
        // 被 runCatching 吞掉后表现为「每天检查但从不提示新版本」——所以先判断再发。
        val canNotify = Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(
                applicationContext,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        if (!canNotify) return false
        val manager = NotificationManagerCompat.from(applicationContext)
        if (!manager.areNotificationsEnabled()) return false
        if (Build.VERSION.SDK_INT >= 26) {
            val system = applicationContext.getSystemService(android.app.NotificationManager::class.java)
                ?: return false
            val channel = system.getNotificationChannel(NotificationChannels.CLOUD) ?: return false
            if (channel.importance == android.app.NotificationManager.IMPORTANCE_NONE) return false
            if (Build.VERSION.SDK_INT >= 28 && channel.group != null &&
                system.getNotificationChannelGroup(channel.group)?.isBlocked == true) return false
        }
        manager.notify(7301, notification)
        return true
    }

    companion object {
        private const val UNIQUE = "cloud_daily"

        fun schedule(context: Context) {
            runCatching {
                val request = PeriodicWorkRequestBuilder<CloudWorker>(1, TimeUnit.DAYS).build()
                WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                    UNIQUE,
                    ExistingPeriodicWorkPolicy.KEEP,
                    request,
                )
            }
        }
    }
}
/** The dedup cursor is a record of accepted dispatch, not an attempted notification. */
internal fun recordOnlyDeliveredUpdate(version: Int, lastVersion: Int, deliver: () -> Boolean, record: (Int) -> Unit) {
    if (version <= lastVersion) return
    if (runCatching(deliver).getOrDefault(false)) record(version)
}
