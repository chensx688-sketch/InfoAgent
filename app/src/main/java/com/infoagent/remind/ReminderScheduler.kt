package com.infoagent.remind

import com.infoagent.data.db.ContentDispatchBoundary
import com.infoagent.data.db.StoredContentEpoch
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.room.withTransaction
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import com.infoagent.data.db.MemoAiOrigin
import com.infoagent.data.db.MemoAttentionRow
import kotlinx.coroutines.sync.withLock
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.ReminderEntity
import com.infoagent.data.db.RETIRED_TRACKED_REMINDER
import com.infoagent.data.db.MemoScheduleTime
import java.util.concurrent.TimeUnit

/**
 * 关键时间提醒（FR-09）：**AlarmManager 精确闹钟**（国内 ROM 上 WorkManager 不可靠），
 * 无精确闹钟权限时退化 setAndAllowWhileIdle，再不行落 WorkManager 兜底。
 */
object ReminderScheduler {

    private const val ACTION = "com.infoagent.action.REMINDER"
    internal const val KEY_ID = "reminder_id"
    internal const val KEY_EPOCH = "content_epoch"
    internal fun workName(id: Long, generation: Long) =
        if (generation == 0L) "reminder_$id" else "reminder_v1:$generation:$id"
    internal fun acceptsGeneration(sent: Long?, current: Long) =
        if (sent == null) current == 0L else sent >= 0L && sent == current
    private val mutation = Mutex()
    private suspend fun <T> mutate(run: suspend () -> T): T =
        ContentDispatchBoundary.dispatch { mutation.withLock { run() } }

    /** Compatibility: use persisted memo state, not a possibly stale passed title/time. */
    @Suppress("UNUSED_PARAMETER")
    suspend fun schedule(context: Context, memoId: Long, title: String, fireAt: Long): Long? =
        sync(context, memoId)

    suspend fun cancel(context: Context, memoId: Long) {
        mutate { replace(context, memoId, cancel = true) }
    }

    suspend fun sync(context: Context, memoId: Long): Long? = mutate { replace(context, memoId) }

    /** Mark only the precise current reminder row complete, then retract its owned Android card. */
    internal suspend fun completeAttention(context: Context, expected: MemoAttentionRow,
        tapToken: String? = null, now: () -> Long = System::currentTimeMillis): Boolean = mutate {
        val db = InfoAgentDatabase.get(context)
        val dao = db.scheduleDao()
        val caller = currentCoroutineContext()[Job]
        withContext(NonCancellable) {
            val cleaned = db.withTransaction {
                val actual = dao.trackedMemoAttention(expected.reminderId)
                    ?.takeIf { it.copy(claimedAt = expected.claimedAt) == expected } ?: return@withTransaction null
                if (tapToken != null && dao.trackedTap(expected.reminderId, tapToken, expected.epoch, expected.updatedAt) != actual)
                    return@withTransaction null
                val clock = now()
                if (!actual.isDueAt(clock) || caller?.isActive == false) return@withTransaction null
                val prior = dao.reminder(actual.reminderId) ?: return@withTransaction null
                val card = dao.notificationId("reminder:${actual.reminderId}")?.toInt()
                if (db.memoDao().finishExactMemo(actual.memoId, actual.updatedAt, 1L, clock.coerceAtLeast(actual.updatedAt)) != 1)
                    return@withTransaction null
                dao.deleteReminder(prior.id)
                Triple(prior, actual.epoch, card)
            } ?: return@withContext false
            ReminderAttention.cancel(context, listOfNotNull(cleaned.third))
            disarmPlatform(context, cleaned.first, cleaned.second)
            true
        }
    }

    /** Explicit UI action. These are scheduling receipts, never delivery guarantees. */
    suspend fun confirmAiReminder(context: Context, memoId: Long): ReminderReceipt = mutate {
        val db = InfoAgentDatabase.get(context)
        val (prior, next) = persistAiConfirmation(db, memoId, System.currentTimeMillis())
            ?: return@mutate ReminderReceipt(saved = false)
        val generation = StoredContentEpoch.current(db)
        if (prior != null && prior.id != next.id) disarm(context, prior, generation)
        try { NotificationChannels.ensure(context) } catch (_: RuntimeException) { /* report actual unknown/missing */ }
        val channel = runCatching { keyTimeChannel(context) }.getOrDefault(ReminderChannel.UNKNOWN)
        val disposition = if (channel == ReminderChannel.APP_BLOCKED || channel == ReminderChannel.CHANNEL_BLOCKED)
            ReminderSchedule.NOT_ACCEPTED else arm(context, next.id, next.fireAt, generation)
        val stillCurrent = db.scheduleDao().reminderOfMemo(memoId)?.let {
            it.id == next.id && it.fireAt == next.fireAt && it.fired == 0L &&
                db.memoDao().byId(memoId)?.let { memo ->
                    memo.origin == "AI_CONFIRMED" && MemoScheduleTime.at(memo) == next.fireAt && memo.done == 0L
                } == true
        } == true
        ReminderReceipt(stillCurrent, disposition, channel)
    }

    internal suspend fun persistAiConfirmation(
        db: InfoAgentDatabase, memoId: Long, now: Long,
    ): Pair<ReminderEntity?, ReminderEntity>? = db.withTransaction {
        val memos = db.memoDao()
        val memo = memos.byId(memoId) ?: return@withTransaction null
        val fireAt = (if (memo.origin == "AI") memo.assignedTime else MemoScheduleTime.at(memo))?.takeIf { it > now } ?: return@withTransaction null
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

    private suspend fun disarm(context: Context, reminder: ReminderEntity, generation: Long) {
        if (reminder.kind == "MEMO_TRACKED") {
            val n = InfoAgentDatabase.get(context).scheduleDao().notificationId("reminder:${reminder.id}")
            ReminderAttention.cancel(context, listOfNotNull(n?.toInt()))
        }
        disarmPlatform(context, reminder, generation)
    }

    private fun disarmPlatform(context: Context, reminder: ReminderEntity, generation: Long) {
        runCatching { alarmIntent(context, reminder.id, generation, existingOnly = true)?.let { context.getSystemService(AlarmManager::class.java)?.cancel(it) } }
        runCatching { WorkManager.getInstance(context).cancelUniqueWork(workName(reminder.id, generation)) }
    }

    private suspend fun replace(context: Context, memoId: Long, cancel: Boolean = false): Long? {
        val db = InfoAgentDatabase.get(context)
        val dao = db.scheduleDao()
        val (prior, next) = db.withTransaction {
            val old = dao.reminderOfMemo(memoId)
            val memo = db.memoDao().byId(memoId)
            val fireAt = if (cancel) null else memo?.let(MemoScheduleTime::at)
            val retired = old != null && old.kind == "MEMO_TRACKED" && old.fired == RETIRED_TRACKED_REMINDER
            if (fireAt != null && old?.fireAt == fireAt && !retired) return@withTransaction null to old
            dao.deleteRemindersOfMemo(memoId)
            val next = fireAt?.takeIf { it > System.currentTimeMillis() && memo?.origin != "AI" }?.let {
                val tracked = memo?.origin == "MANUAL" && memo.aiOriginProof == MemoAiOrigin.USER &&
                    memo.reminderLeadMinutes == 0
                val row = ReminderEntity(kind = if (tracked) "MEMO_TRACKED" else "MEMO",
                    memoId = memoId, title = memo?.text.orEmpty(), fireAt = it)
                row.copy(id = dao.insertReminder(row))
            }
            old to next
        }
        val generation = StoredContentEpoch.current(db)
        prior?.let { disarm(context, it, generation) }
        next?.takeIf { it.fired == 0L }?.let { arm(context, it.id, it.fireAt, generation) }
        return next?.id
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
        val snapshotAt = System.currentTimeMillis()
        val (generation, pending, due) = db.withTransaction {
            Triple(StoredContentEpoch.current(db), dao.pendingReminders(snapshotAt), dao.dueReminders(snapshotAt))
        }
        // Release both gates between rows. A slow WorkManager cannot multiply its ack
        // deadline by the size of a boot/restore backlog while blocking capture or clear.
        for (item in pending) {
            mutate {
                if (StoredContentEpoch.current(db) != generation || dao.reminder(item.id) != item) return@mutate
                val memo = item.memoId?.let { db.memoDao().byId(it) }
                if (item.memoId == null || memo?.let(MemoScheduleTime::at) == item.fireAt) {
                    arm(context, item.id, item.fireAt, generation)
                }
            }
        }
        for (item in due) {
            mutate {
                if (StoredContentEpoch.current(db) != generation || dao.reminder(item.id) != item) return@mutate
                val now = System.currentTimeMillis()
                if (item.kind == "MEMO_TRACKED") {
                    // A genuine overdue task can stay visible today, but never arrive hours later as a new alert.
                    if (ReminderAttention.isDeliveryFresh(item.fireAt, now)) queue(context, item.id, 0, generation)
                } else if (now - item.fireAt <= TimeUnit.MINUTES.toMillis(30)) {
                    queue(context, item.id, 0, generation)
                } else {
                    dao.deleteReminder(item.id)
                }
            }
        }
    }

    /** 精确闹钟权限是否可用（用户可随时撤销） */
    fun hasExactAlarmPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 31) return true
        val am = context.getSystemService(AlarmManager::class.java) ?: return false
        return am.canScheduleExactAlarms()
    }

    private suspend fun arm(context: Context, reminderId: Long, fireAt: Long, generation: Long): ReminderSchedule {
        val am = context.getSystemService(AlarmManager::class.java)
        val pending = if (am != null && fireAt > System.currentTimeMillis()) alarmIntent(context, reminderId, generation) else null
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
            work = { queue(context, reminderId, (fireAt - System.currentTimeMillis()).coerceAtLeast(0), generation) },
        )
    }

    private suspend fun queue(context: Context, id: Long, delay: Long, generation: Long): Boolean {
        val request = OneTimeWorkRequestBuilder<ReminderWorker>()
            .setInputData(workDataOf(KEY_ID to id, KEY_EPOCH to generation))
            .setInitialDelay(delay, TimeUnit.MILLISECONDS)
            .build()
        return awaitReminderWorkAcknowledgement {
            val operation = WorkManager.getInstance(context).enqueueUniqueWork(workName(id, generation), ExistingWorkPolicy.KEEP, request)
            awaitOwnedWorkResult(operation.result)
        }
    }

    internal fun alarmIntent(context: Context, reminderId: Long, generation: Long, existingOnly: Boolean = false): PendingIntent? {
        val intent = Intent(context, ReminderReceiver::class.java).apply {
            action = ACTION
            putExtra(KEY_ID, reminderId)
            putExtra(KEY_EPOCH, generation)
            if (generation > 0L) data = android.net.Uri.Builder().scheme("infoagent-reminder")
                .authority(context.packageName).appendPath(generation.toString()).appendPath(reminderId.toString()).build()
            setPackage(context.packageName)
        }
        return PendingIntent.getBroadcast(
            context, if (generation == 0L) reminderId.toInt() else 0, intent,
            (if (existingOnly) PendingIntent.FLAG_NO_CREATE else PendingIntent.FLAG_UPDATE_CURRENT) or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}

class ReminderWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        val key = ReminderScheduler.KEY_EPOCH
        val generation = if (inputData.keyValueMap.containsKey(key)) inputData.getLong(key, -1L) else null
        deliverReminderForGeneration(applicationContext, inputData.getLong(ReminderScheduler.KEY_ID, 0L), generation)
        Result.success()
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (_: Exception) {
        if (runAttemptCount < 3) Result.retry() else Result.failure()
    }
}
