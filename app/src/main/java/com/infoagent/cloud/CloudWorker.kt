package com.infoagent.cloud

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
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
        if (!settings.enabled()) return Result.success()

        val check = UpdateChecker().check(settings.manifestUrl(), BuildConfig.VERSION_CODE)
        settings.setLastCheck(describe(check))
        if (check is UpdateCheck.Available) {
            runCatching { notifyUpdate(check.info) }
        }

        val config = settings.reportConfig()
        if (config.mode != ReportMode.NONE) {
            runCatching {
                val snapshot = HealthCollector.collect(applicationContext)
                HealthReporter().report(config, snapshot)
            }.onSuccess { result ->
                settings.setLastReport(result.getOrElse { "上报失败：${it.message?.take(60)}" })
            }.onFailure { e ->
                settings.setLastReport("上报失败：${e.message?.take(60)}")
            }
        }
        return Result.success()
    }

    private fun describe(check: UpdateCheck): String = when (check) {
        is UpdateCheck.Available -> "发现新版本 ${check.info.versionName}（${check.info.versionCode}）"
        UpdateCheck.Latest -> "已是最新版本"
        is UpdateCheck.Failed -> check.reason
    }

    private fun notifyUpdate(info: UpdateInfo) {
        NotificationChannels.ensure(applicationContext)
        val intent = Intent(applicationContext, MainActivity::class.java)
            .putExtra("open", "settings")
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val pending = PendingIntent.getActivity(
            applicationContext,
            7301,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(applicationContext, NotificationChannels.CLOUD)
            .setSmallIcon(com.infoagent.R.drawable.ic_launcher)
            .setContentTitle("InfoAgent 有新版本 ${info.versionName}")
            .setContentText(info.notes.ifBlank { "点开设置页下载并安装" })
            .setStyle(NotificationCompat.BigTextStyle().bigText(info.notes.ifBlank { "点开设置页下载并安装" }))
            .setContentIntent(pending)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .build()
        runCatching { NotificationManagerCompat.from(applicationContext).notify(7301, notification) }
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