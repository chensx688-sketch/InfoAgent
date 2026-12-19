package com.infoagent.remind

import android.content.Context
import android.os.SystemClock
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException

/** One-shot reconciliation on real events, not an extra periodic watcher or wake lock. */
class ReminderRecoveryWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        ReminderScheduler.rescheduleAll(applicationContext)
        Result.success()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        Result.failure() // the next real foreground, boot or permission event can reconcile
    }

    companion object {
        private const val FOREGROUND = "reminder_recovery_visible"
        private const val SYSTEM = "reminder_recovery_system"
        private var lastForeground: Long? = null

        fun foreground(context: Context) {
            val now = SystemClock.elapsedRealtime()
            synchronized(this) {
                if (lastForeground?.let { now - it in 0L until 15_000L } == true) return
                if (runCatching { schedule(context, FOREGROUND, ExistingWorkPolicy.KEEP) }.isSuccess) lastForeground = now
            }
        }

        internal suspend fun handOffSystem(context: Context) {
            awaitOwnedWorkResult(schedule(context, SYSTEM, ExistingWorkPolicy.APPEND_OR_REPLACE).result)
        }

        private fun schedule(context: Context, name: String, policy: ExistingWorkPolicy) =
            WorkManager.getInstance(context).enqueueUniqueWork(
                name, policy, OneTimeWorkRequestBuilder<ReminderRecoveryWorker>().build(),
            )
    }
}
