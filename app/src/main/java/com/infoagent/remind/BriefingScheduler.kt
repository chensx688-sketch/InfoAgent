package com.infoagent.remind

import android.content.Context
import android.util.Log
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import androidx.work.await
import com.infoagent.data.db.InfoAgentDatabase
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Periodic work wakes the registry. Only an exact, persisted ticket can run a brief. */
object BriefingScheduler {
    data class Slot(val window: String, val hour: Int, val minute: Int, val label: String)

    val SLOTS = listOf(
        Slot("MORNING", 10, 0, "上午"),
        Slot("AFTERNOON", 13, 30, "下午"),
        Slot("EVENING", 22, 0, "晚间"),
    )
    private const val RECOVERY_GRACE_MS = 60_000L
    private val coordinator = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val scheduleLock = Mutex()

    internal fun snapshot(context: Context): BriefDurablePlanStore.Snapshot {
        val prefs = BriefingPrefs.snapshot(context)
        return BriefDurablePlanStore.Snapshot(prefs.revision, ZoneId.systemDefault(), prefs.slots, prefs.enabled)
    }

    /** Next clock occurrence, not 24 hours from now (DST gaps shift by the local transition). */
    fun nextTrigger(now: ZonedDateTime, hour: Int, minute: Int): ZonedDateTime {
        val day = now.toLocalDate()
        val current = day.atTime(hour, minute).atZone(now.zone)
        return if (current.isAfter(now)) current else day.plusDays(1).atTime(hour, minute).atZone(now.zone)
    }

    internal data class Dispatch(
        val id: Long, val window: String, val ticket: String, val delayMs: Long, val recovery: Boolean,
    ) {
        // Recover promptly even if the ordinary request is delayed; Room arbitrates receipt.
        val uniqueName: String
            get() = "brief_" + (if (recovery) "recover" else "slot") + "_" + id + "_" +
                ticket.substringAfterLast(':')
    }

    /** Startup, boot, and periodic ticks use the same persist-before-enqueue path. */
    internal suspend fun dispatchDurable(
        db: InfoAgentDatabase, now: () -> Long, snapshot: () -> BriefDurablePlanStore.Snapshot,
        enqueue: suspend (Dispatch) -> Unit,
    ) {
        for (row in BriefDurablePlanStore.reconcile(db, now, snapshot)) {
            val ticket = row.reason ?: continue
            val window = row.kind?.removePrefix("BRIEF_") ?: continue
            val instant = now()
            val recovery = row.expectedAt <= instant
            val whenToRun = row.expectedAt + if (recovery) RECOVERY_GRACE_MS else 0L
            enqueue(Dispatch(row.id, window, ticket, (whenToRun - instant).coerceAtLeast(0L), recovery))
        }
    }

    fun scheduleAll(context: Context) = wake(context, ensurePeriodic = true)

    internal fun wake(context: Context, ensurePeriodic: Boolean = false) {
        val app = context.applicationContext
        coordinator.launch { wakeAndWait(app, ensurePeriodic) }
    }

    /** Workers and broadcasts must keep their OS-owned execution alive until the handoff is persisted. */
    internal suspend fun wakeAndWait(context: Context, ensurePeriodic: Boolean = false): Boolean {
        val app = context.applicationContext
        return scheduleLock.withLock {
            val manager = try {
                WorkManager.getInstance(app)
            } catch (e: Exception) {
                Log.w("BriefingScheduler", "WorkManager 不可用", e)
                return@withLock false
            }
            var ticksOk = true
            if (ensurePeriodic) try {
                installTicks(app, manager)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ticksOk = false
                Log.w("BriefingScheduler", "恢复简报周期检查失败", e)
            }
            try {
                dispatchDurable(InfoAgentDatabase.get(app), System::currentTimeMillis, { snapshot(app) }) { plan ->
                    val request = OneTimeWorkRequestBuilder<BriefingWorker>()
                        .setInitialDelay(plan.delayMs, TimeUnit.MILLISECONDS)
                        .setInputData(workDataOf(
                            "window" to plan.window, "catchup" to plan.recovery,
                            BriefingWorker.SCHEDULED_ID to plan.id, BriefingWorker.PLAN_TICKET to plan.ticket,
                        )).build()
                    manager.enqueueUniqueWork(plan.uniqueName, ExistingWorkPolicy.KEEP, request).await()
                }
                ticksOk
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Room rows survive a rejected handoff and can be reconciled later.
                Log.w("BriefingScheduler", "恢复简报档期失败", e)
                false
            }
        }
    }

    private suspend fun installTicks(context: Context, manager: WorkManager) {
        val snapshot = snapshot(context)
        val now = Instant.ofEpochMilli(System.currentTimeMillis()).atZone(snapshot.zone)
        val fingerprint = snapshot.slots.joinToString("|") { it.window + ":" + it.hour + ":" + it.minute } +
            "@" + snapshot.zone.id
        val prefs = context.getSharedPreferences("brief_schedule", Context.MODE_PRIVATE)
        val changed = prefs.getString("fingerprint", null) != fingerprint
        val policy = if (changed) ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE else ExistingPeriodicWorkPolicy.UPDATE
        snapshot.slots.forEach { slot ->
            val delay = Duration.between(now, nextTrigger(now, slot.hour, slot.minute)).toMillis()
            val request = PeriodicWorkRequestBuilder<BriefingWorker>(1, TimeUnit.DAYS)
                .setInitialDelay(delay, TimeUnit.MILLISECONDS)
                .setInputData(workDataOf("window" to slot.window))
                .build()
            manager.enqueueUniquePeriodicWork("briefing_" + slot.window, policy, request).await()
        }
        if (changed) prefs.edit().putString("fingerprint", fingerprint).apply()
    }
}
