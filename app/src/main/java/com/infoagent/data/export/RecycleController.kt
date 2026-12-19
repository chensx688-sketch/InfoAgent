package com.infoagent.data.export

import androidx.room.withTransaction
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.BriefFollowupHistory
import com.infoagent.data.db.BriefMemoLink
import com.infoagent.data.db.RecycleEntity
import com.infoagent.data.db.WechatMessageEntity
import com.infoagent.data.util.DedupKeys
import org.json.JSONObject

/**
 * 回收站（D40）：payload={"table","row_json","schema_version"}；默认 30 天自动清（§12）；
 * 恢复不覆盖已有记录；消息恢复同步补 FTS。
 */
class RecycleController(private val db: InfoAgentDatabase) {

    companion object {
        const val RETENTION_DAYS = 30L
    }

    suspend fun softDelete(table: String, row: JSONObject) {
        // Recycle snapshots are local only. Undo can restore the same relationship,
        // but an imported backup or a recycled memo ID cannot reclaim an old route.
        if (table == "memo_item") {
            db.briefMemoLinkDao().forMemo(row.optLong("id"))?.let { link ->
                row.put("brief_link", JSONObject().put("slice", link.sliceId)
                    .put("revision", link.revision).put("slot", link.slot))
            }
        }
        val payload = JSONObject()
            .put("table", table)
            .put("row_json", row)
            .put("schema_version", ExportService.CURRENT_SCHEMA)
            .toString()
        val now = System.currentTimeMillis()
        db.memoryDao().insertRecycle(
            RecycleEntity(kind = table, payload = payload, deletedAt = now, expireAt = now + RETENTION_DAYS * 86_400_000L),
        )
    }

    sealed interface RestoreResult {
        data class Restored(val memoId: Long? = null, val reminderSyncFailed: Boolean = false) : RestoreResult
        data object Unavailable : RestoreResult
        data object Conflict : RestoreResult
        data object Failed : RestoreResult
    }

    suspend fun restore(recycleId: Long): Boolean = restoreResult(recycleId) is RestoreResult.Restored

    suspend fun restoreResult(recycleId: Long, now: Long = System.currentTimeMillis()): RestoreResult = try {
        restoreTransaction(recycleId, now)
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (_: Exception) {
        RestoreResult.Failed
    }

    /** Reminder synchronization runs only after the memo restore has committed. */
    suspend fun restoreAndSync(recycleId: Long, syncMemo: suspend (Long) -> Unit): RestoreResult {
        val result = restoreResult(recycleId)
        if (result !is RestoreResult.Restored || result.memoId == null) return result
        return try {
            syncMemo(result.memoId)
            result
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            result.copy(reminderSyncFailed = true)
        }
    }

    private suspend fun restoreTransaction(recycleId: Long, now: Long): RestoreResult = db.withTransaction {
        val rec = db.memoryDao().recycle(recycleId)?.takeIf { it.expireAt > now } ?: return@withTransaction RestoreResult.Unavailable
        val root = JSONObject(rec.payload)
        val table = root.optString("table")
        val row = root.optJSONObject("row_json") ?: return@withTransaction RestoreResult.Failed
        val sqldb = db.openHelper.writableDatabase

        suspend fun restoreMessage(): RestoreResult {
            val dedup = row.optString("dedup_key")
            // Legacy snapshots can recover text only: they did not store original IDs or links.
            val originalId = if (row.has("id")) row.getLong("id").also { require(it > 0L) } else 0L
            if (originalId != 0L && db.messageDao().findById(originalId) != null) return RestoreResult.Conflict
            val entity = WechatMessageEntity(
                id = originalId,
                peerId = row.optString("peer_id"),
                peerName = row.optString("peer_name"),
                sender = row.optString("sender"),
                direction = row.optString("direction").ifEmpty { "IN" },
                msgType = row.optString("msg_type").ifEmpty { "text" },
                content = row.optString("content"),
                ts = row.optLong("ts"),
                firstTs = row.optLong("first_ts").takeIf { it > 0 } ?: row.optLong("ts"),
                lastTs = row.optLong("last_ts").takeIf { it > 0 } ?: row.optLong("ts"),
                source = row.optString("source").ifEmpty { "notification" },
                appSource = row.optString("app_source").ifEmpty { "wechat" },
                dedupKey = dedup.ifEmpty {
                    DedupKeys.messageDedupKey(
                        row.optString("app_source").ifEmpty { "wechat" },
                        row.optString("peer_id"),
                        row.optString("sender"),
                        row.optString("content"),
                        "",
                        row.optLong("ts"),
                    )
                },
                recalled = row.optLong("recalled"),
                archived = row.optLong("archived"),
                flagged = row.optLong("flagged"),
            )
            if (db.messageDao().existsByDedupKey(entity.dedupKey)) return RestoreResult.Conflict
            val records = row.optJSONArray("attachments")
            if (originalId != 0L && records == null) return RestoreResult.Failed
            val attachments = (0 until (records?.length() ?: 0)).map { records!!.getJSONObject(it) }
            val ids = attachments.map { it.getLong("id") }
            if (ids.any { it <= 0L } || ids.distinct().size != ids.size) return RestoreResult.Failed
            for (attachmentId in ids) {
                if (sqldb.query("SELECT 1 FROM attach_item WHERE id=?", arrayOf(attachmentId)).use { it.moveToFirst() }) return RestoreResult.Conflict
            }
            val id = db.messageDao().insert(entity)
            for (item in attachments) {
                sqldb.execSQL(
                    "INSERT INTO attach_item(id,msg_id,type,content,ts) VALUES(?,?,?,?,?)",
                    arrayOf(item.getLong("id"), id, item.getString("type"),
                        if (item.isNull("content")) null else item.getString("content"), item.getLong("ts")),
                )
            }
            db.ftsStore.writeRow(sqldb, id, entity.content, entity.sender, entity.peerName)
            com.infoagent.data.repo.ExactAutoMemoReview(db).retireRestored(sourceIds = setOf(id))
            if (entity.recalled == 0L) com.infoagent.data.db.BackupPrivacyRevision.advance(sqldb)
            return RestoreResult.Restored()
        }

        val result = when (table) {
            "memo_item" -> {
                val memoId = row.getLong("id").also { require(it > 0L) }
                if (db.memoDao().byId(memoId) != null) return@withTransaction RestoreResult.Conflict
                sqldb.execSQL(
                    "INSERT INTO memo_item(id,kind,text,sort_order,done,cycle_date,assigned_time,reminder_lead_minutes,origin,source_app,source_conv,source_msg_id,repeat_rule_id,calendar_event_id,created_at,updated_at,ai_origin_proof) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    arrayOf(
                        row.optLong("id"), row.optString("kind").ifEmpty { "TEMP" }, row.optString("text"), row.optLong("sort_order"),
                        row.optLong("done"), row.optString("cycle_date"),
                        if (row.isNull("assigned_time")) null else row.optLong("assigned_time"),
                        com.infoagent.data.db.MemoScheduleTime.decode(row.optInt("reminder_lead_minutes", 0)),
                        row.optString("origin").ifEmpty { "MANUAL" },
                        if (row.isNull("source_app")) null else row.optString("source_app"),
                        if (row.isNull("source_conv")) null else row.optString("source_conv"),
                        if (row.isNull("source_msg_id")) null else row.optLong("source_msg_id"),
                        if (row.isNull("repeat_rule_id")) null else row.optLong("repeat_rule_id"),
                        if (row.isNull("calendar_event_id")) null else row.optLong("calendar_event_id"),
                        row.optLong("created_at"), row.optLong("updated_at"),
                        com.infoagent.data.db.MemoAiOrigin.fromLocalRecycle(row.optInt("ai_origin_proof")),
                    ),
                )
                row.optJSONObject("brief_link")?.let { saved ->
                    val slice = db.briefSliceDao().byId(saved.optLong("slice"))
                    val slot = saved.optInt("slot", -1)
                    if (slice?.state == "OK" && slot >= 0 &&
                        BriefFollowupHistory.revision(slice) == saved.optString("revision") &&
                        db.briefMemoLinkDao().at(slice.id, slot) == null) {
                        db.briefMemoLinkDao().insert(BriefMemoLink(sliceId = slice.id,
                            revision = saved.getString("revision"), slot = slot, memoId = memoId))
                    }
                }
                com.infoagent.data.repo.ExactAutoMemoReview(db).retireRestored(memoIds = setOf(memoId))
                RestoreResult.Restored(memoId)
            }
            "wechat_message" -> restoreMessage()
            "conversation" -> {
                if (db.messageDao().conversation(row.getString("peer_id")) != null) return@withTransaction RestoreResult.Conflict
                sqldb.execSQL(
                    "INSERT INTO conversation(peer_id,name,is_group,last_ts,priority,muted,pinned) VALUES(?,?,?,?,?,?,?)",
                    arrayOf(
                        row.optString("peer_id"), row.optString("name"), row.optLong("is_group"), row.optLong("last_ts"),
                        row.optLong("priority"), row.optLong("muted"), row.optLong("pinned"),
                    ),
                )
                RestoreResult.Restored()
            }
            "watch_rule" -> {
                if (sqldb.query("SELECT 1 FROM watch_rule WHERE id=?", arrayOf(row.getLong("id"))).use { it.moveToFirst() }) {
                    return@withTransaction RestoreResult.Conflict
                }
                sqldb.execSQL(
                    "INSERT INTO watch_rule(id,rule_type,value,action,created_at) VALUES(?,?,?,?,?)",
                    arrayOf(row.optLong("id"), row.optString("rule_type"), row.optString("value"), row.optString("action"), row.optLong("created_at")),
                )
                RestoreResult.Restored()
            }
            else -> RestoreResult.Failed
        }
        if (result is RestoreResult.Restored) db.memoryDao().deleteRecycle(recycleId)
        result
    }

    suspend fun purgeExpired(now: Long = System.currentTimeMillis()) = db.memoryDao().purgeExpiredRecycle(now)
}