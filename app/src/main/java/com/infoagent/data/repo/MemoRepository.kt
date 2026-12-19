package com.infoagent.data.repo

import androidx.room.withTransaction
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.MemoArchiveEntity
import com.infoagent.data.db.MemoItemEntity
import com.infoagent.data.util.DayBoundary
import com.infoagent.data.db.MemoSourceEntity
import com.infoagent.data.db.WechatMessageEntity
import kotlinx.coroutines.flow.Flow

/**
 * 备忘仓库（§5 备忘页 / FR-04/05）：每日必做(DAILY) + 阶段事件(STAGE) + 临时事件(TEMP)，
 * 单列 sort_order 事务内整体重写。
 * 日界处理（用户 2026-11-05 反馈修正）：
 * - DAILY 不再「隔天删除」：留档一份到 memo_archive，原条**顺延到今天并重置勾选**；
 * - STAGE 是阶段任务，不参与日清，只能由用户编辑/删除；
 * - TEMP 只归档超过 30 天且已完成的事项。
 */
class MemoRepository(private val db: InfoAgentDatabase) {

    private val dao = db.memoDao()

    fun dailyFlow(date: String = DayBoundary.today()): Flow<List<MemoItemEntity>> = dao.observe(date, "DAILY")

    fun crossDayOpenTempFlow(date: String): Flow<List<MemoItemEntity>> = dao.observeCrossDayOpenTemp(date)

    /** User action only. Keep the same memo, provenance and deadline (no reminder is created). */
    internal suspend fun moveOlderUndatedToToday(
        id: Long, today: String = DayBoundary.today(), now: Long = System.currentTimeMillis(),
    ): Boolean = db.withTransaction {
        dao.moveOlderUndatedToToday(
            id, today, DayBoundary.shift(today, -1), dao.nextTempOrder(today), now,
        ) == 1
    }

    fun tempFlow(date: String = DayBoundary.today()): Flow<List<MemoItemEntity>> = dao.observe(date, "TEMP")

    fun stageFlow(): Flow<List<MemoItemEntity>> = dao.observeKind("STAGE")

    suspend fun daily(date: String = DayBoundary.today()): List<MemoItemEntity> = dao.list(date, "DAILY")

    suspend fun temp(date: String = DayBoundary.today()): List<MemoItemEntity> = dao.list(date, "TEMP")

    suspend fun stage(): List<MemoItemEntity> = dao.listKind("STAGE")

    suspend fun add(kind: String, text: String, assignedTime: Long? = null, cycleDate: String = DayBoundary.today(),
        reminderLeadMinutes: Int = 0, aiOriginProof: Int = com.infoagent.data.db.MemoAiOrigin.USER): Long {
        require(DayBoundary.isValid(cycleDate))
        require(kind == "TEMP" || cycleDate == DayBoundary.today())
        val now = System.currentTimeMillis()
        val order = (if (kind == "STAGE") dao.listKind(kind) else dao.list(cycleDate, kind))
            .maxOfOrNull { it.sortOrder }?.plus(1L) ?: 1L
        return dao.insert(
            MemoItemEntity(
                kind = kind,
                text = text.trim(),
                sortOrder = order,
                cycleDate = cycleDate,
                assignedTime = assignedTime, reminderLeadMinutes = reminderLeadMinutes,
                aiOriginProof = aiOriginProof,
                createdAt = now,
                updatedAt = now,
            ),
        )
    }

    /** 两个消息操作共用一个事务，长按和快捷按钮连点也只产生一条待办。 */
    suspend fun addFromMessage(messageId: Long, today: String = DayBoundary.today()): Long? = db.withTransaction {
        val message = db.messageDao().findById(messageId) ?: return@withTransaction null
        if (message.recalled == 1L || message.content.isBlank()) return@withTransaction null
        dao.openMemoForMessage(message.id, today)?.let { return@withTransaction it }
        val now = System.currentTimeMillis()
        val id = dao.insert(
            MemoItemEntity(
                kind = "TEMP", text = message.content.take(200), sortOrder = dao.nextTempOrder(today),
                cycleDate = today, sourceApp = message.appSource, sourceConv = message.peerName,
                sourceMsgId = message.id, createdAt = now, updatedAt = now,
            ),
        )
        dao.insertSource(MemoSourceEntity(id, message.id))
        id
    }

    internal suspend fun prepareMessageMemo(messageId: Long): MessageMemoDraftResult = db.withTransaction {
        val message = db.messageDao().findById(messageId)
            ?.takeIf { it.recalled == 0L && it.content.isNotBlank() }
            ?: return@withTransaction MessageMemoDraftResult.Unavailable
        dao.anyOpenMemoForMessage(message.id)?.let { return@withTransaction MessageMemoDraftResult.Existing(it) }
        MessageMemoDraftResult.Ready(
            sourceId = message.id, text = message.content.take(200), peerId = message.peerId,
            appSource = message.appSource, origin = message.source, ts = message.ts, dedupKey = message.dedupKey,
        )
    }

    /** Revalidate the exact live source and deduplicate in the same transaction as the write. */
    internal suspend fun saveMessageMemo(
        source: MessageMemoDraftResult.Ready, draftText: String?, today: String = DayBoundary.today(),
    ): MessageMemoSaveResult = db.withTransaction {
        val message = db.messageDao().findById(source.sourceId)
            ?.takeIf(source::matches)
            ?: return@withTransaction MessageMemoSaveResult.Unavailable
        dao.anyOpenMemoForMessage(message.id)?.let { return@withTransaction MessageMemoSaveResult.Existing(it) }
        // Null means use the freshly verified local source, never editor prefill.
        val text = (draftText ?: message.content.take(200)).trim().takeIf { it.isNotBlank() }
            ?: return@withTransaction MessageMemoSaveResult.Blank
        val now = System.currentTimeMillis()
        val id = dao.insert(
            MemoItemEntity(
                kind = "TEMP", text = text, sortOrder = dao.nextTempOrder(today), cycleDate = today,
                sourceApp = message.appSource, sourceConv = message.peerName, sourceMsgId = message.id,
                createdAt = now, updatedAt = now, assignedTime = null,
            ),
        )
        dao.insertSource(MemoSourceEntity(id, message.id))
        MessageMemoSaveResult.Created(id)
    }

    suspend fun sourceFocus(item: MemoItemEntity): RefFocus {
        val ids = dao.sourcesOfMemo(item.id).map { it.msgId }.ifEmpty { listOfNotNull(item.sourceMsgId) }
        return RefFocusBuilder.load(db.messageDao(), ids)
    }

    suspend fun updateText(id: Long, text: String, assignedTime: Long?, lead: Int? = null) =
        dao.updateTextAndTime(id, text.trim(), assignedTime, System.currentTimeMillis(), lead)

    suspend fun toggleDone(id: Long, done: Boolean) =
        dao.setDone(id, if (done) 1 else 0, System.currentTimeMillis())

    /** A live brief can complete only the exact currently open memo in its displayed day. */
    internal suspend fun completeFromBrief(id: Long, date: String, createdAt: Long): Boolean = db.withTransaction {
        val row = dao.byId(id) ?: return@withTransaction false
        if (row.createdAt != createdAt || row.cycleDate != date || row.kind !in setOf("DAILY", "TEMP") || row.done != 0L) {
            return@withTransaction false
        }
        dao.setDone(id, 1L, System.currentTimeMillis())
        true
    }

    /** 删除备忘：先入回收站（B1），再物理删除 */
    suspend fun delete(id: Long): Boolean = db.withTransaction {
        val item = dao.byId(id) ?: return@withTransaction false
        com.infoagent.data.export.RecycleController(db).softDelete(
            "memo_item",
            org.json.JSONObject()
                .put("id", item.id)
                .put("kind", item.kind)
                .put("text", item.text)
                .put("sort_order", item.sortOrder)
                .put("done", item.done)
                .put("cycle_date", item.cycleDate)
                .put("assigned_time", item.assignedTime)
                .put("reminder_lead_minutes", item.reminderLeadMinutes)
                .put("origin", item.origin)
                .put("ai_origin_proof", item.aiOriginProof)
                .put("source_app", item.sourceApp)
                .put("source_conv", item.sourceConv)
                .put("source_msg_id", item.sourceMsgId)
                .put("repeat_rule_id", item.repeatRuleId)
                .put("calendar_event_id", item.calendarEventId)
                .put("created_at", item.createdAt)
                .put("updated_at", item.updatedAt),
        )
        // This must commit with removal, not wait for the UI's later AlarmManager cleanup.
        db.scheduleDao().retireTrackedOccurrence(id)
        dao.delete(id)
        true
    }

    /** Match the visible completion cohort. A gesture can only swap the neighbor it observed. */
    suspend fun move(id: Long, delta: Int, expectedNeighborId: Long) = db.withTransaction {
        if (delta != -1 && delta != 1) return@withTransaction
        val item = dao.byId(id) ?: return@withTransaction
        val siblings = (if (item.kind == "STAGE") dao.listKind(item.kind) else dao.list(item.cycleDate, item.kind))
            .toMutableList()
        val visibleSlots = siblings.indices.filter { (siblings[it].done == 1L) == (item.done == 1L) }
        val visibleIndex = visibleSlots.indexOfFirst { siblings[it].id == id }
        if (visibleIndex < 0) return@withTransaction
        val from = visibleSlots[visibleIndex]
        val to = visibleSlots.getOrNull(visibleIndex + delta) ?: return@withTransaction
        if (siblings[to].id != expectedNeighborId) return@withTransaction
        siblings[from] = siblings[to]
        siblings[to] = item
        val now = System.currentTimeMillis()
        siblings.forEachIndexed { i, row ->
            val order = i + 1L
            if (row.sortOrder != order) dao.setSortOrder(row.id, order, now)
        }
    }

    /** 临时事件升级为每日必做（追加到当日 DAILY 末尾） */
    suspend fun upgradeToDaily(id: Long) = changeKind(id, "DAILY")

    /** 升级为阶段事件（跨天保留，不参与日清） */
    suspend fun upgradeToStage(id: Long) = changeKind(id, "STAGE")

    suspend fun changeKind(id: Long, kind: String) = db.withTransaction {
        val item = dao.byId(id) ?: return@withTransaction
        if (item.kind == kind) return@withTransaction
        val today = DayBoundary.today()
        val siblings = if (kind == "STAGE") dao.listKind(kind) else dao.list(today, kind)
        val order = (siblings.maxOfOrNull { it.sortOrder } ?: 0L) + 1L
        // B9：同步迁移 cycle_date，否则昨天建的条目升级后当天不显示
        dao.updateKindOrder(item.id, kind, order, today, System.currentTimeMillis())
    }

    /** 日界：DAILY 顺延（留档 + 重置勾选），已完成 TEMP 超 30 天归档；STAGE 永不清 */
    suspend fun archiveBefore(today: String = DayBoundary.today()): Int = db.withTransaction {
        WeeklyMemoRepository(db).emitToday(java.time.LocalDate.parse(today))
        var archived = 0
        val now = System.currentTimeMillis()

        dao.dailyBefore(today).forEach { m ->
            // 历史留档（按原 cycle_date 记一天完成情况）
            dao.insertArchive(
                MemoArchiveEntity(
                    memoId = m.id,
                    archivedDate = m.cycleDate,
                    text = m.text,
                    done = m.done,
                    origin = m.origin,
                    sourceConv = m.sourceConv,
                ),
            )
            // 关键：不删除，顺延到今天并重置勾选
            val nextTime = m.assignedTime?.let { millis ->
                val localTime = java.time.Instant.ofEpochMilli(millis).atZone(DayBoundary.zone).toLocalTime()
                java.time.LocalDate.parse(today).atTime(localTime).atZone(DayBoundary.zone).toInstant().toEpochMilli()
            }
            db.scheduleDao().retireTrackedOccurrence(m.id)
            dao.rolloverDaily(m.id, today, nextTime, now)
            archived++
        }

        // Keep open tasks until the user completes or deletes them, even without a date.
        val cutoff = java.time.LocalDate.parse(today).minusDays(30).toString()
        dao.completedTempBefore(cutoff).forEach { m ->
            dao.insertArchive(
                MemoArchiveEntity(
                    memoId = m.id,
                    archivedDate = m.cycleDate,
                    text = m.text,
                    done = m.done,
                    origin = m.origin,
                    sourceConv = m.sourceConv,
                ),
            )
            db.scheduleDao().retireTrackedOccurrence(m.id)
            dao.delete(m.id)
            archived++
        }
        archived
    }

    suspend fun archiveOf(date: String): List<MemoArchiveEntity> = dao.archiveOf(date)

    suspend fun doneStats(date: String = DayBoundary.today()): Pair<Int, Int> {
        val daily = dao.list(date, "DAILY")
        return daily.count { it.done == 1L } to daily.size
    }
}
internal sealed interface MessageMemoDraftResult {
    data class Ready(
        val sourceId: Long, val text: String, val peerId: String, val appSource: String,
        val origin: String, val ts: Long, val dedupKey: String,
    ) : MessageMemoDraftResult {
        fun matches(message: WechatMessageEntity): Boolean =
            message.recalled == 0L && message.id == sourceId && message.peerId == peerId &&
                message.appSource == appSource && message.source == origin && message.ts == ts &&
                message.dedupKey == dedupKey && message.content.take(200) == text
    }
    data class Existing(val memoId: Long) : MessageMemoDraftResult
    data object Unavailable : MessageMemoDraftResult
}

internal sealed interface MessageMemoSaveResult {
    data class Created(val memoId: Long) : MessageMemoSaveResult
    data class Existing(val memoId: Long) : MessageMemoSaveResult
    data object Unavailable : MessageMemoSaveResult
    data object Blank : MessageMemoSaveResult
}
