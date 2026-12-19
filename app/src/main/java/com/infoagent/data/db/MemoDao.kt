package com.infoagent.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.infoagent.data.util.DayBoundary
import kotlinx.coroutines.flow.Flow

@Dao
interface MemoDao {

    @Insert
    suspend fun insert(memo: MemoItemEntity): Long

    @Update
    suspend fun update(memo: MemoItemEntity)

    @Query("DELETE FROM memo_item WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("UPDATE memo_item SET done = :done, updated_at = :now WHERE id = :id")
    suspend fun setDone(id: Long, done: Long, now: Long)

    @Query("UPDATE memo_item SET sort_order = :order, updated_at = :now WHERE id = :id")
    suspend fun setSortOrder(id: Long, order: Long, now: Long)

    @Query("SELECT * FROM memo_item WHERE id = :id LIMIT 1")
    suspend fun byId(id: Long): MemoItemEntity?

    @Query("SELECT * FROM memo_item WHERE id = :id")
    fun observeExactMemo(id: Long): Flow<List<MemoItemEntity>>

    @Query(ORDINARY_MEMO_REMINDER_SQL)
    fun observeMemoForReminder(reminderId: Long): Flow<List<MemoItemEntity>>

    @Query(ORDINARY_MEMO_REMINDER_SQL)
    suspend fun memoForLegacyReminder(reminderId: Long): MemoItemEntity?

    @Query("UPDATE memo_item SET text = :text, assigned_time = :time, reminder_lead_minutes = COALESCE(:lead, reminder_lead_minutes), updated_at = :now " +
        "WHERE id = :id AND updated_at = :expectedUpdatedAt")
    suspend fun editExactMemo(id: Long, expectedUpdatedAt: Long, text: String, time: Long?, now: Long, lead: Int? = null): Int

    @Query("UPDATE memo_item SET done = :done, updated_at = :now WHERE id = :id AND updated_at = :expectedUpdatedAt")
    suspend fun finishExactMemo(id: Long, expectedUpdatedAt: Long, done: Long, now: Long): Int

    @Query("UPDATE memo_item SET text = :text, assigned_time = :time, reminder_lead_minutes = COALESCE(:lead, reminder_lead_minutes), updated_at = :now WHERE id = :id")
    suspend fun updateTextAndTime(id: Long, text: String, time: Long?, now: Long, lead: Int? = null)

    @Query("UPDATE memo_item SET kind = :kind, sort_order = :order, cycle_date = :cycleDate, updated_at = :now WHERE id = :id")
    suspend fun updateKindOrder(id: Long, kind: String, order: Long, cycleDate: String, now: Long)

    /** 只归档保留期外已完成的临时事件。 */
    @Query(
        "SELECT * FROM memo_item WHERE kind = 'TEMP' AND cycle_date < :cutoff " +
            "AND done != 0 ORDER BY cycle_date ASC",
    )
    suspend fun completedTempBefore(cutoff: String): List<MemoItemEntity>

    @Query(
        "SELECT * FROM memo_item WHERE kind = 'TEMP' AND cycle_date < :today AND done = 0 " +
            "ORDER BY assigned_time IS NULL, assigned_time, cycle_date, sort_order, id",
    )
    fun observeCrossDayOpenTemp(today: String): Flow<List<MemoItemEntity>>

    @Query("SELECT * FROM memo_item WHERE kind = 'TEMP' AND cycle_date > :today " +
        "ORDER BY cycle_date, sort_order, id")
    fun observeUpcomingTemp(today: String): Flow<List<MemoItemEntity>>

    @Query(
        "UPDATE memo_item SET cycle_date = :today, sort_order = :position, updated_at = :now " +
            "WHERE id = :id AND kind = 'TEMP' AND done = 0 AND assigned_time IS NULL AND cycle_date < :nearStart",
    )
    suspend fun moveOlderUndatedToToday(id: Long, today: String, nearStart: String, position: Long, now: Long): Int

    @Query("SELECT * FROM memo_item WHERE cycle_date = :date AND kind = :kind ORDER BY sort_order ASC, id ASC")
    fun observe(date: String, kind: String): Flow<List<MemoItemEntity>>

    @Query("SELECT * FROM memo_item WHERE cycle_date = :date AND kind = :kind ORDER BY sort_order ASC, id ASC")
    suspend fun list(date: String, kind: String): List<MemoItemEntity>

    /** 阶段事件：跟随每日必做展示但不参与日清（按 kind 查全部，不看 cycle_date） */
    @Query("SELECT * FROM memo_item WHERE kind = :kind ORDER BY sort_order ASC, id ASC")
    fun observeKind(kind: String): Flow<List<MemoItemEntity>>

    @Query("SELECT * FROM memo_item WHERE kind = :kind ORDER BY sort_order ASC, id ASC")
    suspend fun listKind(kind: String): List<MemoItemEntity>

    @Query("SELECT * FROM memo_item WHERE kind = 'DAILY' AND cycle_date < :today ORDER BY cycle_date ASC")
    suspend fun dailyBefore(today: String): List<MemoItemEntity>

    /** 顺延：把昨天的每日必做移到今天并重置勾选（不是删除） */
    @Query("UPDATE memo_item SET cycle_date = :cycleDate, done = 0, assigned_time = :assignedTime, updated_at = :now WHERE id = :id")
    suspend fun rolloverDaily(id: Long, cycleDate: String, assignedTime: Long?, now: Long)

    @Query(
        "SELECT id FROM memo_item m WHERE done = 0 AND reminder_lead_minutes IN (0,15) AND assigned_time - reminder_lead_minutes * 60000 > :now " +
            "AND m.origin != 'AI' AND NOT EXISTS (SELECT 1 FROM reminder r WHERE r.memo_id = m.id " +
            "AND (r.kind <> 'MEMO_TRACKED' OR r.fired <> $RETIRED_TRACKED_REMINDER) " +
            "AND r.fire_at = m.assigned_time - m.reminder_lead_minutes * 60000)",
    )
    suspend fun missingReminders(now: Long): List<Long>

    @Query("UPDATE memo_item SET origin = 'AI_CONFIRMED', reminder_lead_minutes = 0, updated_at = :now " +
        "WHERE id = :id AND origin = 'AI' AND done = 0 AND assigned_time = :fireAt AND assigned_time > :now")
    suspend fun confirmAiReminder(id: Long, fireAt: Long, now: Long): Int



    @Query(
        "SELECT * FROM memo_item WHERE (kind = 'DAILY' " +
            "OR (kind = 'TEMP' AND assigned_time IS NULL AND (cycle_date = :today OR (cycle_date = :nearStart AND done = 0))) " +
            "OR (assigned_time IS NOT NULL AND assigned_time < :tomorrow)) ORDER BY sort_order, id",
    )
    fun agenda(today: String, tomorrow: Long, nearStart: String = DayBoundary.shift(today, -1)): Flow<List<MemoItemEntity>>

    @Query("SELECT * FROM memo_item WHERE kind = 'DAILY' AND cycle_date < :today AND done = 0")
    suspend fun unarchivedDailyBefore(today: String): List<MemoItemEntity>

    @Query(
        "SELECT * FROM memo_item WHERE origin IN ('AI', 'AI_CONFIRMED') AND done = 0 " +
            "AND EXISTS (SELECT 1 FROM memo_source WHERE memo_id = memo_item.id) " +
            "ORDER BY created_at DESC, id DESC LIMIT :limit",
    )
    fun observeOpenAiMessageMemos(limit: Int): Flow<List<MemoItemEntity>>

    @Query("SELECT * FROM memo_item WHERE id IN (:ids) AND origin = 'AI' AND done = 0 ORDER BY id")
    suspend fun pendingAutoMemoReview(ids: List<Long>): List<MemoItemEntity>

    @Query("""
        SELECT m.id AS memoId, m.created_at AS memoCreatedAt, s.msg_id AS messageId, w.app_source AS appSource,
               w.peer_id AS peerId, w.dedup_key AS dedupKey, w.source AS captureSource,
               w.ts AS sentAt, w.recalled AS recalled
        FROM memo_item m JOIN memo_source s ON s.memo_id = m.id
        LEFT JOIN wechat_message w ON w.id = s.msg_id
        WHERE m.id IN (:ids) AND m.origin = 'AI' AND m.done = 0 ORDER BY m.id, s.msg_id
    """)
    suspend fun autoMemoReviewSources(ids: List<Long>): List<AutoMemoReviewSource>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSource(source: MemoSourceEntity)

    @Query("SELECT * FROM memo_source WHERE memo_id = :memoId ORDER BY msg_id ASC")
    suspend fun sourcesOfMemo(memoId: Long): List<MemoSourceEntity>

    @Query("DELETE FROM memo_source WHERE memo_id = :memoId AND msg_id = :msgId")
    suspend fun deleteSource(memoId: Long, msgId: Long)

    @Query(
        "SELECT m.id FROM memo_item m JOIN memo_source s ON s.memo_id = m.id " +
            "WHERE s.msg_id = :messageId AND m.done = 0 " +
            "AND (m.kind IN ('TEMP', 'STAGE') OR m.cycle_date = :today) ORDER BY m.id LIMIT 1",
    )
    suspend fun openMemoForMessage(messageId: Long, today: String): Long?

    @Query(
        "SELECT m.id FROM memo_item m WHERE m.done = 0 AND (m.source_msg_id = :messageId " +
            "OR EXISTS (SELECT 1 FROM memo_source s WHERE s.memo_id = m.id AND s.msg_id = :messageId)) " +
            "ORDER BY m.id LIMIT 1",
    )
    suspend fun anyOpenMemoForMessage(messageId: Long): Long?

    @Query("SELECT IFNULL(MAX(sort_order), 0) + 1 FROM memo_item WHERE cycle_date = :today AND kind = 'TEMP'")
    suspend fun nextTempOrder(today: String): Long

    @Insert
    suspend fun insertArchive(archive: MemoArchiveEntity)

    @Query("SELECT DISTINCT archived_date FROM memo_archive ORDER BY archived_date DESC")
    fun observeArchiveDates(): Flow<List<String>>

    @Query("SELECT * FROM memo_archive WHERE archived_date = :date ORDER BY id ASC")
    fun observeArchive(date: String): Flow<List<MemoArchiveEntity>>

    @Query("SELECT * FROM memo_archive WHERE archived_date = :date ORDER BY id ASC")
    suspend fun archiveOf(date: String): List<MemoArchiveEntity>

    @Insert
    suspend fun insertRepeatRule(rule: RepeatRuleEntity): Long

    @Query("SELECT * FROM repeat_rule WHERE active = 1")
    fun observeRepeatRules(): Flow<List<RepeatRuleEntity>>
}


data class AutoMemoReviewSource(
    val memoId: Long,
    val memoCreatedAt: Long,
    val messageId: Long,
    val appSource: String?,
    val peerId: String?,
    val dedupKey: String?,
    val captureSource: String?,
    val sentAt: Long?,
    val recalled: Long?,
)

// The legacy numeric route is used only by ordinary MEMO cards, never a tracked receipt.
private const val ORDINARY_MEMO_REMINDER_SQL =
    "SELECT m.* FROM memo_item m JOIN reminder r ON r.memo_id = m.id WHERE r.id = :reminderId AND r.kind = 'MEMO'"
