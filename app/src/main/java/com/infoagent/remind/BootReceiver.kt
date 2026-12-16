package com.infoagent.remind

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.infoagent.capture.CaptureWatchdogWorker
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** 开机重建：通知渠道 + 三段简报定时 + 未触发提醒（§10）；C2：不阻塞主线程 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val clockChanged = intent.action == Intent.ACTION_TIME_CHANGED || intent.action == Intent.ACTION_TIMEZONE_CHANGED
        if (!clockChanged && intent.action != Intent.ACTION_BOOT_COMPLETED &&
            intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val app = context.applicationContext
        val pending = goAsync()
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            try {
                // Keep the broadcast pending for the scheduling handoff, within a compact timeout.
                // A timed-out handoff is safe to reconcile from app startup/periodic work.
                withTimeoutOrNull(5_000L) { BriefingScheduler.wakeAndWait(app, ensurePeriodic = true) }
                if (clockChanged) return@launch
                NotificationChannels.ensure(app)
                ReminderScheduler.rescheduleAll(app)
                CaptureWatchdogWorker.schedulePeriodic(app)
                com.infoagent.agent.MemoryWorker.schedule(app)
                com.infoagent.capture.NotifyCaptureService.requestRebind(app)
            } catch (e: Exception) {
                android.util.Log.w("InfoAgentBoot", "reschedule failed", e)
            } finally {
                pending.finish()
            }
        }
    }
}
