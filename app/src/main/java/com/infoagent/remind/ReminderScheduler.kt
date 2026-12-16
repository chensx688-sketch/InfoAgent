package com.infoagent.remind

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.room.withTransaction
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import androidx.work.await
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.ReminderEntity
import java.util.concurrent.TimeUnit

/**
 * 关键时间提醒（FR-09）：**AlarmManager 精确闹钟**（国内 ROM 上 WorkManager 不可靠），
 * 无精确闹钟权限时退化 setAndAllowWhileIdle，再不行落 WorkManager 兜底。
 */
object ReminderScheduler {

    private const val ACTION = "com.infoagent.action.REMINDER"
    private const val KEY_ID = "reminder_id"
    private val mutation = Mutex()

    suspend fun schedule(context: Context, memoId: Long, title: String, fireAt: Long): Long? =
        mutation.withLock { replace(context, memoId, title, fireAt) }

    suspend fun cancel(context: Context, memoId: Long) {
        mutation.withLock { replace(context, memoId, "", null) }
    }

    /** 修改时间、勾选、撤销完成共用这个入口，按最新落库状态决定是否需要提醒。 */
    suspend fun sync(context: Context, memoId: Long) = mutation.withLock {
        val memo = InfoAgentDatabase.get(context).memoDao().byId(memoId)
        replace(context, memoId, memo?.text.orEmpty(), memo?.assignedTime?.takeIf { memo.done == 0L })
    }

    /** Explicit UI action. These are scheduling receipts, never delivery guarantees. */
    suspend fun confirmAiReminder(context: Context, memoId: Long): ReminderReceipt = mutation.withLock {
        val db = InfoAgentDatabase.get(context)
        val (prior, next) = persistAiConfirmation(db, memoId, System.currentTimeMillis())
            ?: return@withLock ReminderReceipt(saved = false)
        if (prior != null && prior.id != next.id) disarm(context, prior)
        try { NotificationChannels.ensure(context) } catch (_: RuntimeException) { /* report actual unknown/missing */ }
        val channel = runCatching { keyTimeChannel(context) }.getOrDefault(ReminderChannel.UNKNOWN)
        val disposition = if (channel == ReminderChannel.APP_BLOCKED || channel == ReminderChannel.CHANNEL_BLOCKED)
            ReminderSchedule.NOT_ACCEPTED else arm(context, next.id, next.fireAt)
        val stillCurrent = db.scheduleDao().reminderOfMemo(memoId)?.let {
            it.id == next.id && it.fireAt == next.fireAt && it.fired == 0L &&
                db.memoDao().byId(memoId)?.let { memo ->
                    memo.origin == "AI_CONFIRMED" && memo.assignedTime == next.fireAt && memo.done == 0L
                } == true
        } == true
        ReminderReceipt(stillCurrent, disposition, channel)
    }

    internal suspend fun persistAiConfirmation(
        db: InfoAgentDatabase, memoId: Long, now: Long,
    ): Pair<ReminderEntity?, ReminderEntity>? = db.withTransaction {
        val memos = db.memoDao()
        val memo = memos.byId(memoId) ?: return@withTransaction null
        val fireAt = memo.assignedTime?.takeIf { it > now } ?: return@withTransaction null
        if (memo.done != 0L || memo.origin !in setOf("AI", "AI_CONFIRMED")) return@withTransaction null
        if (memo.origin == "AI" && memos.confirmAiReminder(memoId, fireAt, now) != 1) {
            return@withTransaction null
        }
        val dao = db.scheduleDao()
        val old = dao.reminderOfMemo(memoId)
        if (old?.fireAt == fireAt) {
            // A previous delivery can appear to be in the future after a device clock rollback.
            return@withTransaction if (old.fired == 0L) old to old else null
        }
        dao.deleteRemindersOfMemo(memoId)
        val next = ReminderEntity(kind = "MEMO", memoId = memoId, title = memo.text, fireAt = fireAt)
        old to next.copy(id = dao.insertReminder(next))
    }

    private fun disarm(context: Context, reminder: ReminderEntity) {
        runCatching { context.getSystemService(AlarmManager::class.java)?.cancel(alarmIntent(context, reminder.id)) }
        runCatching { WorkManager.getInstance(context).cancelUniqueWork("reminder_" + reminder.id) }
    }

    private suspend fun replace(context: Context, memoId: Long, title: String, fireAt: Long?): Long? {
        val db = InfoAgentDatabase.get(context)
        val dao = db.scheduleDao()
        val (prior, next) = db.withTransaction {
            val old = dao.reminderOfMemo(memoId)
            val memo = db.memoDao().byId(memoId)
            if (fireAt != null && memo?.origin == "AI") {
                // Existing matching legacy alarm may survive; a deadline is not new consent.
                if (memo.done == 0L && memo.assignedTime == fireAt && old?.fireAt == fireAt && old.fired == 0L) {
                    return@withTransaction null to old.id
                }
                dao.deleteRemindersOfMemo(memoId)
                return@withTransaction old to null
            }
            dao.deleteRemindersOfMemo(memoId)
            val id = fireAt?.takeIf { it > System.currentTimeMillis() }?.let {
                dao.insertReminder(ReminderEntity(kind = "MEMO", memoId = memoId, title = title, fireAt = it))
            }
            old to id
        }
        prior?.let { disarm(context, it) }
        if (next != null && fireAt != null) arm(context, next, fireAt)
        return next
    }

    /** 日界顺延、恢复备份和回收站还原后，补齐未来的提醒。 */
    suspend fun syncMissing(context: Context) {
        val db = InfoAgentDatabase.get(context)
        db.memoDao().missingReminders(System.currentTimeMillis()).forEach { sync(context, it) }
    }

    suspend fun rescheduleAll(context: Context) {
        syncMissing(context)
        val db = InfoAgentDatabase.get(context)
        val dao = db.scheduleDao()
        val now = System.currentTimeMillis()
        dao.pendingReminders(now).forEach {
            val memo = it.memoId?.let { id -> db.memoDao().byId(id) }
            if (memo?.origin != "AI" || (memo.done == 0L && memo.assignedTime == it.fireAt)) {
                arm(context, it.id, it.fireAt)
            }
        }
        dao.dueReminders(now).forEach {
            // 重启只补发最近错过的提醒，不在开机时轰炸用户。
            if (now - it.fireAt <= TimeUnit.MINUTES.toMillis(30)) {
                queue(context, it.id, 0)
            } else {
                dao.deleteReminder(it.id)
            }
        }
    }

    /** 精确闹钟权限是否可用（用户可随时撤销） */
    fun hasExactAlarmPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 31) return true
        val am = context.getSystemService(AlarmManager::class.java) ?: return false
        return am.canScheduleExactAlarms()
    }

    private suspend fun arm(context: Context, reminderId: Long, fireAt: Long): ReminderSchedule {
        val am = context.getSystemService(AlarmManager::class.java)
        val pending = if (am != null && fireAt > System.currentTimeMillis()) alarmIntent(context, reminderId) else null
        return attemptReminderSchedule(
            exact = {
                am != null && pending != null && runCatching {
                    if (!hasExactAlarmPermission(context)) return@runCatching false
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, fireAt, pending)
                    true
                }.getOrDefault(false)
            },
            inexact = {
                am != null && pending != null && runCatching {
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, fireAt, pending)
                }.isSuccess
            },
            work = { queue(context, reminderId, (fireAt - System.currentTimeMillis()).coerceAtLeast(0)) },
        )
    }

    private suspend fun queue(context: Context, id: Long, delay: Long): Boolean {
        val request = OneTimeWorkRequestBuilder<ReminderWorker>()
            .setInputData(workDataOf(KEY_ID to id))
            .setInitialDelay(delay, TimeUnit.MILLISECONDS)
            .build()
        return try {
            WorkManager.getInstance(context).enqueueUniqueWork("reminder_$id", ExistingWorkPolicy.KEEP, request).await()
            true
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    private fun alarmIntent(context: Context, reminderId: Long): PendingIntent {
        val intent = Intent(context, ReminderReceiver::class.java).apply {
            action = ACTION
            putExtra(KEY_ID, reminderId)
            setPackage(context.packageName)
        }
        return PendingIntent.getBroadcast(
            context, reminderId.toInt(), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}

class ReminderWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        deliverReminder(applicationContext, inputData.getLong("reminder_id", 0L))
        Result.success()
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (_: Exception) {
        if (runAttemptCount < 3) Result.retry() else Result.failure()
    }
}
