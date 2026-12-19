package com.infoagent.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface ScheduleDao {

    @Insert
    suspend fun insertScheduledRun(run: ScheduledRunEntity): Long

    @Query("SELECT * FROM scheduled_run WHERE kind = :kind AND state = 'PENDING' AND expected_at <= :now ORDER BY expected_at DESC LIMIT 1")
    suspend fun latestUnfired(kind: String, now: Long = System.currentTimeMillis()): ScheduledRunEntity?

    @Query("SELECT * FROM scheduled_run WHERE id = :id LIMIT 1")
    suspend fun scheduledRun(id: Long): ScheduledRunEntity?

    @Query("SELECT * FROM scheduled_run WHERE kind = :kind AND expected_at = :expectedAt ORDER BY id DESC LIMIT 1")
    suspend fun scheduledAt(kind: String, expectedAt: Long): ScheduledRunEntity?

    @Query("SELECT * FROM scheduled_run WHERE kind = :kind AND state = 'PENDING' AND reason = :marker ORDER BY id DESC LIMIT 1")
    suspend fun scheduledRetry(kind: String, marker: String): ScheduledRunEntity?

    @Query("SELECT * FROM scheduled_run WHERE state = 'PENDING' AND expected_at <= :now")
    suspend fun pendingOverdue(now: Long): List<ScheduledRunEntity>

    @Query("UPDATE scheduled_run SET state = :state, fired_at = :firedAt, reason = :reason, run_id = :runId, updated_at = :now WHERE id = :id")
    suspend fun updateRun(id: Long, state: String, firedAt: Long?, reason: String?, runId: Long?, now: Long)

    @Query("SELECT * FROM scheduled_run WHERE kind = :kind AND expected_at = :expectedAt ORDER BY id")
    suspend fun exactBriefSlotRows(kind: String, expectedAt: Long): List<ScheduledRunEntity>

    @Query("SELECT * FROM scheduled_run WHERE state = 'PLANNED_BRIEF' AND kind IN ('BRIEF_MORNING','BRIEF_AFTERNOON','BRIEF_EVENING') ORDER BY expected_at, id")
    suspend fun durableBriefPlans(): List<ScheduledRunEntity>

    @Query(
        "SELECT r.* FROM scheduled_run r WHERE r.state = 'EXPIRED_BRIEF_PLAN' " +
            "AND r.kind IN ('BRIEF_MORNING','BRIEF_AFTERNOON','BRIEF_EVENING') " +
            "AND r.expected_at < :before AND substr(r.reason, 1, length(:prefix)) = :prefix " +
            "AND NOT EXISTS (SELECT 1 FROM scheduled_run d WHERE d.kind = r.kind " +
            "AND d.expected_at = r.expected_at AND d.id != r.id) " +
            "ORDER BY r.expected_at DESC, r.id DESC LIMIT 1",
    )
    suspend fun latestExpiredBriefPlan(prefix: String, before: Long): ScheduledRunEntity?

    @Query("UPDATE scheduled_run SET state = :state, reason = :reason, fired_at = :firedAt, run_id = :runId, updated_at = :now WHERE id = :id AND state = :previousState AND reason = :previousReason")
    suspend fun transitionBriefPlan(
        id: Long, previousState: String, previousReason: String,
        state: String, reason: String?, firedAt: Long?, runId: Long?, now: Long,
    ): Int

    // ---- reminder ----
    @Insert
    suspend fun insertReminder(reminder: ReminderEntity): Long

    @Query("SELECT * FROM reminder WHERE fired = 0 AND fire_at > :now ORDER BY fire_at ASC")
    suspend fun pendingReminders(now: Long): List<ReminderEntity>

    @Query("SELECT * FROM reminder WHERE memo_id = :memoId LIMIT 1")
    suspend fun reminderOfMemo(memoId: Long): ReminderEntity?

    @Query("DELETE FROM reminder WHERE memo_id = :memoId")
    suspend fun deleteRemindersOfMemo(memoId: Long)

    @Query("SELECT * FROM reminder WHERE fired = 0 AND fire_at <= :now ORDER BY fire_at ASC")
    suspend fun dueReminders(now: Long): List<ReminderEntity>

    @Query("SELECT * FROM reminder WHERE fired = 0 AND fire_at > :now ORDER BY fire_at ASC LIMIT 1")
    suspend fun nextReminder(now: Long): ReminderEntity?

    /** 仅仍有效、未触发的提醒能被一个投递入口领取。 */
    @Query(
        "UPDATE reminder SET fired = 1, fired_at = :now WHERE id = :id AND fired = 0 AND fire_at <= :now " +
            "AND (memo_id IS NULL OR EXISTS (SELECT 1 FROM memo_item m WHERE m.id = reminder.memo_id " +
            "AND m.done = 0 AND (m.reminder_lead_minutes IN (0,15) AND m.assigned_time - m.reminder_lead_minutes * 60000 = reminder.fire_at)))",
    )
    suspend fun claimReminder(id: Long, now: Long): Int

    @Query(
        "SELECT EXISTS(SELECT 1 FROM reminder r WHERE r.id = :id AND r.fired = 1 AND r.fired_at = :claimedAt " +
            "AND (r.memo_id IS NULL OR EXISTS (SELECT 1 FROM memo_item m WHERE m.id = r.memo_id AND m.done = 0 " +
            "AND m.reminder_lead_minutes IN (0,15) AND m.assigned_time - m.reminder_lead_minutes * 60000 = r.fire_at)))",
    )
    suspend fun stillOwnsReminderClaim(id: Long, claimedAt: Long): Boolean

    @Query("UPDATE reminder SET fired = 0, fired_at = NULL, tap_token = NULL WHERE id = :id AND fired_at = :now")
    suspend fun releaseReminder(id: Long, now: Long)

    @Query("DELETE FROM reminder WHERE id = :id")
    suspend fun deleteReminder(id: Long)

    @Query("SELECT * FROM reminder WHERE id = :id LIMIT 1")
    suspend fun reminder(id: Long): ReminderEntity?

    /** Must share the transaction that removes or rolls over the memo. Platform cleanup can follow. */
    @Query("UPDATE reminder SET fired = $RETIRED_TRACKED_REMINDER, fired_at = NULL, tap_token = NULL " +
        "WHERE memo_id = :memoId AND kind = 'MEMO_TRACKED'")
    suspend fun retireTrackedOccurrence(memoId: Long)

    @Query("UPDATE reminder SET tap_token = :token, title = (SELECT m.text FROM memo_item m WHERE m.id = reminder.memo_id) " +
        "WHERE id = :id AND fired = 1 AND fired_at = :claim AND kind = 'MEMO_TRACKED'")
    suspend fun bindTrackedTap(id: Long, claim: Long, token: String): Int

    @Query(TRACKED_MEMO_SQL + TRACKED_TAP_FILTER)
    fun observeTrackedTap(id: Long, token: String, epoch: Long, revision: Long): kotlinx.coroutines.flow.Flow<MemoAttentionRow?>

    @Query(TRACKED_MEMO_SQL + TRACKED_TAP_FILTER)
    suspend fun trackedTap(id: Long, token: String, epoch: Long, revision: Long): MemoAttentionRow?

    @Query(TRACKED_MEMO_SQL + " ORDER BY r.fire_at ASC")
    fun observeTrackedMemoAttention(): kotlinx.coroutines.flow.Flow<List<MemoAttentionRow>>

    @Query(TRACKED_MEMO_SQL + " AND r.id = :reminderId LIMIT 1")
    suspend fun trackedMemoAttention(reminderId: Long): MemoAttentionRow?

    @Query("SELECT n.id FROM reminder r JOIN notification_id_map n ON n.entity_key = 'reminder:' || r.id " +
        "WHERE r.kind = 'MEMO_TRACKED'")
    suspend fun trackedReminderNotificationIds(): List<Long>

    // ---- agent_lock（§10.4：执行中每 2 分钟续租；看门狗只清租约过期且心跳停的）----
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertLock(lock: AgentLockEntity)

    @Query("SELECT * FROM agent_lock WHERE name = :name LIMIT 1")
    suspend fun lock(name: String): AgentLockEntity?

    @Query("UPDATE agent_lock SET heartbeat_at = :now, lease_until = :lease WHERE name = :name AND owner = :owner")
    suspend fun heartbeatLock(name: String, owner: String, now: Long, lease: Long)

    /** B2：只有「无人持有」或「租约已过期」才能拿到锁；返回受影响行数 */
    @Query(
        "UPDATE agent_lock SET owner = :owner, heartbeat_at = :now, lease_until = :lease " +
            "WHERE name = :name AND (owner IS NULL OR lease_until IS NULL OR lease_until < :now)",
    )
    suspend fun acquireLock(name: String, owner: String, now: Long, lease: Long): Int

    @Query("INSERT OR IGNORE INTO agent_lock(name) VALUES(:name)")
    suspend fun ensureLockRow(name: String)

    @Query("UPDATE agent_lock SET owner = NULL, heartbeat_at = NULL, lease_until = NULL WHERE name = :name AND owner = :owner")
    suspend fun releaseLock(name: String, owner: String)

    @Query("SELECT * FROM agent_lock WHERE lease_until < :now AND owner IS NOT NULL")
    suspend fun expiredLocks(now: Long): List<AgentLockEntity>

    // ---- notification_id_map（§9 D08 持久 ID 分配）----
    @Query("INSERT OR REPLACE INTO notification_id_map(entity_key, id) VALUES(:entityKey, :id)")
    suspend fun putNotificationId(entityKey: String, id: Long)

    @Query("SELECT id FROM notification_id_map WHERE entity_key = :key LIMIT 1")
    suspend fun notificationId(key: String): Long?

    @Query("SELECT IFNULL(MAX(id), 0) FROM notification_id_map")
    suspend fun maxNotificationId(): Long
}

private const val TRACKED_MEMO_SQL =
    "SELECT r.id AS reminderId, m.id AS memoId, m.text AS title, m.created_at AS createdAt, m.updated_at AS updatedAt, " +
        "r.fire_at AS fireAt, r.fired_at AS claimedAt, COALESCE((SELECT generation FROM stored_content_epoch WHERE id=1),0) AS epoch " +
        "FROM reminder r INNER JOIN memo_item m ON m.id = r.memo_id " +
        "WHERE r.kind = 'MEMO_TRACKED' AND r.fired <> $RETIRED_TRACKED_REMINDER AND m.done = 0 AND m.origin = 'MANUAL' AND m.ai_origin_proof = 1 " +
        "AND m.reminder_lead_minutes = 0 AND m.assigned_time = r.fire_at"

private const val TRACKED_TAP_FILTER =
    " AND r.id = :id AND r.tap_token = :token AND r.fired = 1 AND r.fired_at >= r.fire_at " +
        "AND r.title = m.text AND m.updated_at = :revision " +
        "AND COALESCE((SELECT generation FROM stored_content_epoch WHERE id=1),0) = :epoch LIMIT 1"
