package com.infoagent.remind

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.infoagent.capture.CaptureRecovery
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** 开机重建：通知渠道 + 三段简报定时 + 未触发提醒（§10）；C2：不阻塞主线程 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val clockChanged = intent.action == Intent.ACTION_TIME_CHANGED || intent.action == Intent.ACTION_TIMEZONE_CHANGED
        val exactGranted = intent.action == android.app.AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED
        if (!clockChanged && !exactGranted && intent.action != Intent.ACTION_BOOT_COMPLETED &&
            intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val app = context.applicationContext
        val pending = goAsync()
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            try {
                kotlinx.coroutines.supervisorScope {
                    // Persist handoffs independently. A slow OEM rebind or notification subsystem
                    // cannot hold up reminder, briefing, or listener enqueue decisions.
                    launch { handoff { withTimeoutOrNull(2_000L) { ReminderRecoveryWorker.handOffSystem(app) } } }
                    if (!exactGranted) launch { handoff { withTimeoutOrNull(5_000L) { BriefingScheduler.wakeAndWait(app, ensurePeriodic = true) } } }
                    if (!clockChanged && !exactGranted) {
                        launch { handoff { withTimeoutOrNull(1_500L) { CaptureRecovery.handOff(app) } } }
                        launch {
                            runCatching { NotificationChannels.ensure(app) }
                            runCatching { com.infoagent.agent.MemoryWorker.schedule(app) }
                        }
                    }
                }
            } catch (e: Exception) {
                android.util.Log.w("InfoAgentBoot", "reschedule failed", e)
            } finally {
                pending.finish()
            }
        }
    }
    private suspend fun handoff(run: suspend () -> Unit) {
        try { run() }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { android.util.Log.w("InfoAgentBoot", "scheduling handoff failed", e) }
    }
}
