package com.infoagent.data.export

import android.database.sqlite.SQLiteConstraintException
import androidx.room.withTransaction
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.sqlite.db.SupportSQLiteDatabase
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.WechatMessageEntity
import org.json.JSONArray
import org.json.JSONObject

/**
 * 导入恢复（§7 A04）：校验头 schema_version → 事务内按依赖序写入 → FTS 全量重建。
 * 冲突策略：相同记录跳过，来源按新 id 链接；无法安全合并的冲突整次回滚，不替换本地数据。
 */
class ImportService(private val db: InfoAgentDatabase) {

    class TooLarge : java.io.IOException()

    companion object {
        /** 部分文件提供方不报告长度，按实际读取的字节数执行上限。 */
        fun readBackup(input: java.io.InputStream, maxBytes: Int = MAX_BACKUP_BYTES): String {
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            val out = java.io.ByteArrayOutputStream()
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (count > maxBytes - out.size()) throw TooLarge()
                out.write(buffer, 0, count)
            }
            return out.toString(Charsets.UTF_8.name())
        }
    }

    class UnsupportedSchema(version: Int) :
        Exception("导入包 schema_version=$version 不受支持（当前 ${ExportService.CURRENT_SCHEMA}）")

    class ForgottenMemoryConflict :
        Exception("这份备份可能恢复本机已删除的记忆，已停止导入，本地数据未修改。")

    class RestoreConflict(val table: String) :
        Exception("备份与本地记录冲突，已停止导入，本地数据未修改。")

    data class Report(
        val messagesImported: Int = 0,
        val messagesSkipped: Int = 0,
        val memosImported: Int = 0,
        val tablesImported: Int = 0,
    )

    /** Historical brief UI resolves these three explicit refs as message IDs, unlike memory_refs. */
    private fun remapBriefMessageRefs(raw: String, messageIdMap: Map<Long, Long>): String {
        val json = com.infoagent.agent.SafeParser.extractJson(raw) ?: return raw
        val root = try {
            JSONObject(json)
        } catch (_: org.json.JSONException) {
            // An unparseable historical response remains unparseable in the UI.
            return raw
        }
        var changed = false
        for (field in listOf("wechat_points", "advice", "topics")) {
            val rows = root.optJSONArray(field) ?: continue
            for (index in 0 until rows.length()) {
                val item = rows.optJSONObject(index) ?: continue
                val refs = item.optJSONArray("refs") ?: continue
                val remapped = JSONArray()
                for (refIndex in 0 until refs.length()) {
                    val old = refs.opt(refIndex)?.toString()?.toLongOrNull()
                    val local = old?.takeIf { it > 0 }?.let { messageIdMap[it] }?.takeIf { it > 0 }
                    if (local != null) remapped.put(local)
                    if (local == null || local != old) changed = true
                }
                item.put("refs", remapped)
            }
        }
        return if (changed) root.toString() else raw
    }

    suspend fun restore(jsonText: String): Report = db.withTransaction {
        com.infoagent.data.db.StoredContentEpoch.ensureIfScoped()
        val root = JSONObject(jsonText)
        val version = root.optInt("schema_version", -1)
        if (version > ExportService.CURRENT_SCHEMA || version < 1) throw UnsupportedSchema(version)
        val tables = root.optJSONObject("tables") ?: JSONObject()
        val sqldb = db.openHelper.writableDatabase
        val report = Report()

        fun rows(table: String): List<JSONObject> {
            val arr = tables.optJSONArray(table) ?: return emptyList()
            return (0 until arr.length()).map { arr.getJSONObject(it) }
        }

        val memoryRows = rows("memory_fact")
        val refusedFactIds = memoryRows.map { it.optLong("id") }.filter { it > 0 }
        if (refusedFactIds.chunked(400).any {
                db.memoryForgetDao().blockedIds("fact", it).isNotEmpty()
            }) throw ForgottenMemoryConflict()

        // 1) 设置与规则（无外键约束）
        rows("provider_config").forEach { r ->
            if (!r.has("id")) return@forEach
            sqldb.insertPreserving(
                "provider_config", "id,name,base_url,endpoint,model,tier,capabilities,retry_after_until,is_active",
                arrayOf(r.optLong("id"), r.optString("name"), r.optString("base_url"), r.optString("endpoint"), r.optString("model"), r.optLong("tier"), r.optString("capabilities"), 0L, 0L),
                localOnly = setOf("retry_after_until", "is_active"),
            )
        }
        rows("model_route").forEach { r ->
            sqldb.insertPreserving(
                "model_route", "use_case,provider_id,model,tier,priority",
                arrayOf(r.optString("use_case"), r.optLong("provider_id"), r.optString("model"), r.optLong("tier"), r.optLong("priority")),
            )
        }
        rows("watch_rule").forEach { r ->
            sqldb.insertPreserving(
                "watch_rule", "id,rule_type,value,action,created_at",
                arrayOf(r.optLong("id"), r.optString("rule_type"), r.optString("value"), r.optString("action"), r.optLong("created_at")),
            )
        }
        val privatePeers = db.aiConversationRuleDao().list().mapTo(hashSetOf()) { it.peerId }
        rows("conversation").forEach { r ->
            // Clearing content retains a privacy-bearing conversation and its current
            // preferences. Imported metadata cannot replace that local record.
            val peer = r.optString("peer_id")
            if (peer in privatePeers && db.messageDao().conversation(peer) != null) return@forEach
            // pinned 用 optLong 兜底：老备份里没有这一列，导入后当「未置顶」处理
            sqldb.insertPreserving(
                "conversation", "peer_id,name,is_group,last_ts,priority,muted,pinned",
                arrayOf(
                    r.optString("peer_id"), r.optString("name"), r.optLong("is_group"), r.optLong("last_ts"),
                    r.optLong("priority"), r.optLong("muted"), r.optLong("pinned"),
                ),
            )
        }
        // 2) 消息（dedup_key 冲突跳过；记录 旧id→新id 映射，供子表回填，A4）
        var imported = 0
        var skipped = 0
        val messageIdMap = mutableMapOf<Long, Long>()
        val addedReviewSources = mutableSetOf<Long>()
        val inaccessibleAttachmentOwners = mutableSetOf<Long>()
        rows("wechat_message").forEach { r ->
            val dedup = r.optString("dedup_key")
            val oldId = r.optLong("id")
            val recalled = r.optLong("recalled")
            val existing = dedup.takeIf { it.isNotEmpty() }?.let { db.messageDao().findByDedupKey(it) }
            // A legacy active backup cannot recreate attachments for a local tombstone.
            // A legacy tombstone also cannot add private attachments to an existing active row.
            // In either case existing records are left unchanged, per the non-destructive import.
            if (recalled != 0L || (existing != null && existing.recalled != 0L)) {
                inaccessibleAttachmentOwners += oldId
            }
            if (dedup.isEmpty() || existing != null) {
                // 旧库的 id 可能恰好指向本机另一条消息，跳过重复也必须记录映射。
                if (existing != null) messageIdMap[oldId] = existing.id
                skipped++
            } else {
                val newId = db.messageDao().insert(
                    WechatMessageEntity(
                        id = 0, // 让库自增，避免 id 冲突
                        peerId = r.optString("peer_id"),
                        peerName = r.optString("peer_name"),
                        sender = r.optString("sender"),
                        direction = r.optString("direction"),
                        msgType = r.optString("msg_type"),
                        content = if (recalled == 0L) r.optString("content") else "",
                        ts = r.optLong("ts"),
                        firstTs = r.optLong("first_ts"),
                        lastTs = r.optLong("last_ts"),
                        // A backup cannot recreate the permission attached to a real live
                        // Android notification or make restored historical text model input.
                        source = when (r.optString("source")) {
                            "notification", "backup_notification" -> "backup_notification"
                            else -> "backup"
                        },
                        appSource = r.optString("app_source"),
                        dedupKey = dedup,
                        recalled = recalled,
                        archived = r.optLong("archived"),
                        flagged = if (r.optLong("flagged") == 1L && r.optLong("mark_bits") == 3L) 3L
                        else r.optLong("flagged").takeIf { it in 0L..2L } ?: 0L,
                    ),
                )
                messageIdMap[oldId] = newId
                addedReviewSources.add(newId)
                val peer = r.optString("peer_id")
                if (peer in privatePeers) sqldb.execSQL(
                    "UPDATE conversation SET last_ts=MAX(COALESCE(last_ts,0),?) WHERE peer_id=?",
                    arrayOf(r.optLong("ts"), peer),
                )
                imported++
            }
        }
        if (imported != 0) com.infoagent.data.db.BackupPrivacyRevision.advance(sqldb)
        // v3：时间轴片段，须等消息旧 id → 新 id 映射建立后恢复原话。
        rows("brief_slice").forEach { r ->
            sqldb.insertPreserving(
                "brief_slice", "id,biz_date,seq,trigger,from_ts,to_ts,payload_json,new_count,tokens_in,tokens_out,cost_est,state,error,created_at,read_at,covered_max_id,context_json",
                arrayOf(
                    r.optLong("id"),
                    r.optString("biz_date"),
                    r.optLong("seq"),
                    r.optString("trigger"),
                    r.optLong("from_ts"),
                    r.optLong("to_ts"),
                    if (r.has("payload_json") && !r.isNull("payload_json")) remapBriefMessageRefs(r.getString("payload_json"), messageIdMap) else null,
                    r.optLong("new_count"),
                    r.optLong("tokens_in"),
                    r.optLong("tokens_out"),
                    r.optDouble("cost_est", 0.0),
                    r.optString("state"),
                    if (r.has("error") && !r.isNull("error")) r.getString("error") else null,
                    r.optLong("created_at"),
                    if (r.has("read_at") && !r.isNull("read_at")) r.getLong("read_at") else null,
                    // Older backup formats lack these NOT NULL Room columns. The old device's
                    // numeric coverage watermark is not meaningful in a merged message store.
                    0L,
                    "",
                ),
                localOnly = setOf("covered_max_id", "context_json"),
            )
        }

        rows("attach_item").forEach { r ->
            val oldMsgId = r.optLong("msg_id")
            val newMsgId = messageIdMap[oldMsgId]
            if (newMsgId != null && oldMsgId !in inaccessibleAttachmentOwners) {
                sqldb.insertPreserving(
                    "attach_item", "msg_id,type,content,ts",
                    arrayOf(newMsgId, r.optString("type"), r.optString("content"), r.optLong("ts")),
                )
            }
        }

        // 3) 备忘族
        var memoCount = 0
        val changedReviewMemos = mutableSetOf<Long>()
        rows("repeat_rule").forEach { r ->
            sqldb.insertPreserving(
                "repeat_rule", "id,memo_text,freq,weekdays,active,created_at",
                arrayOf(r.optLong("id"), r.optString("memo_text"), r.optString("freq"), r.optString("weekdays"), r.optLong("active"), r.optLong("created_at")),
            )
        }
        rows("memo_item").forEach { r ->
            val inserted = sqldb.insertPreserving(
                "memo_item", "id,kind,text,sort_order,done,cycle_date,assigned_time,reminder_lead_minutes,origin,source_app,source_conv,source_msg_id,repeat_rule_id,calendar_event_id,created_at,updated_at,ai_origin_proof",
                arrayOf(
                    r.optLong("id"), r.optString("kind"), r.optString("text"), r.optLong("sort_order"),
                    r.optLong("done"), r.optString("cycle_date"), r.optLongOrNull("assigned_time"),
                    com.infoagent.data.db.MemoScheduleTime.decode(r.optInt("reminder_lead_minutes", if (version < 7) 0 else -1)),
                    r.optString("origin"), r.optStringOrNull("source_app"), r.optStringOrNull("source_conv"),
                    r.optLongOrNull("source_msg_id")?.let { messageIdMap[it] }, r.optLongOrNull("repeat_rule_id"),
                    r.optLongOrNull("calendar_event_id"), r.optLong("created_at"), r.optLong("updated_at"),
                    com.infoagent.data.db.MemoAiOrigin.fromBackup(r.optInt("ai_origin_proof")),
                ),
                localOnly = setOf("ai_origin_proof"),
            )
            if (inserted) {
                memoCount++
                changedReviewMemos.add(r.optLong("id"))
            } else if (com.infoagent.data.db.MemoAiOrigin.fromBackup(r.optInt("ai_origin_proof")) ==
                com.infoagent.data.db.MemoAiOrigin.BRIEF) {
                sqldb.execSQL("UPDATE memo_item SET ai_origin_proof=? WHERE id=?",
                    arrayOf(com.infoagent.data.db.MemoAiOrigin.BRIEF, r.optLong("id")))
            }
        }
        rows("memo_source").forEach { r ->
            val oldMsg = r.optLong("msg_id")
            val newMsg = messageIdMap[oldMsg]
            if (newMsg != null) {
                val memoId = r.optLong("memo_id")
                if (sqldb.insertPreserving("memo_source", "memo_id,msg_id", arrayOf(memoId, newMsg))) {
                    changedReviewMemos.add(memoId)
                }
            }
        }
        com.infoagent.data.repo.ExactAutoMemoReview(db).retireRestored(changedReviewMemos, addedReviewSources)
        rows("memo_archive").forEach { r ->
            sqldb.insertPreserving(
                "memo_archive", "id,memo_id,archived_date,text,done,origin,source_conv",
                arrayOf(r.optLong("id"), r.optLongOrNull("memo_id"), r.optString("archived_date"), r.optString("text"), r.optLong("done"), r.optStringOrNull("origin"), r.optStringOrNull("source_conv")),
            )
        }

        // 4) 记忆/提醒/统计/归档
        val forgetStore = com.infoagent.data.repo.MemoryForgetStore(db)
        memoryRows.forEach { r ->
            if (forgetStore.conflictingRestore(r.optLong("id"), r.optStringOrNull("source_refs"))) {
                throw ForgottenMemoryConflict()
            }
            // v6：valid_from/valid_to 缺省时按 created_at / null 兜底，兼容旧导出包
            val createdAt = r.optLong("created_at")
            val validFrom = if (r.has("valid_from")) r.optLong("valid_from", createdAt) else createdAt
            val validTo = if (r.has("valid_to")) r.optLongOrNull("valid_to") else null
            sqldb.insertPreserving(
                "memory_fact", "id,category,subject,fact_text,confidence,evidence_count,feedback_sum,last_seen,source_refs,period_hint,valid_from,valid_to,status,created_at,updated_at",
                arrayOf(
                    r.optLong("id"), r.optString("category"), r.optStringOrNull("subject"), r.optStringOrNull("fact_text"),
                    r.optLong("confidence"), r.optLong("evidence_count"), r.optLong("feedback_sum", 0L),
                    r.optLongOrNull("last_seen"),
                    r.optStringOrNull("source_refs"), r.optStringOrNull("period_hint"),
                    validFrom, validTo, r.optString("status"),
                    createdAt, r.optLong("updated_at"),
                ),
            )
        }
        rows("reminder").forEach { r ->
            // Local pending shelf state is not portable consent. Future entries can
            // be armed afresh from their restored memo; never replay this old occurrence.
            if (r.optString("kind") == "MEMO_TRACKED") return@forEach
            sqldb.insertPreserving(
                "reminder", "id,kind,memo_id,run_id,title,fire_at,fired,fired_at",
                arrayOf(
                    r.optLong("id"), r.optString("kind"), r.optLongOrNull("memo_id"), r.optLongOrNull("run_id"),
                    r.optStringOrNull("title"), r.optLong("fire_at"), r.optLong("fired"), r.optLongOrNull("fired_at"),
                ),
            )
        }
        rows("streak").forEach { r ->
            sqldb.insertPreserving(
                "streak", "date,plan_total,done_total,temp_total,done_rate,updated_at",
                arrayOf(r.optString("date"), r.optLong("plan_total"), r.optLong("done_total"), r.optLong("temp_total"), r.optDouble("done_rate"), r.optLong("updated_at")),
            )
        }
        rows("message_archive").forEach { r ->
            sqldb.insertPreserving(
                "message_archive", "day,conv,data_blob,sha,count",
                arrayOf(
                    r.optString("day"), r.optString("conv"),
                    r.optStringOrNull("data_blob")?.let { b ->
                        try { android.util.Base64.decode(b, android.util.Base64.NO_WRAP) } catch (e: Exception) { null }
                    },
                    r.optStringOrNull("sha"), r.optLong("count"),
                ),
            )
        }

        // 5) FTS 全量重建（P0-1 迁移/导入后）：同事务同连接内清空重写
        sqldb.execSQL("DELETE FROM wechat_message_fts")
        db.messageDao().messagesSince(0, Int.MAX_VALUE).forEach { m ->
            db.ftsStore.writeRow(sqldb, m.id, m.content, m.sender, m.peerName)
        }

        Report(
            messagesImported = imported,
            messagesSkipped = skipped,
            memosImported = memoCount,
            tablesImported = ExportService.TABLES.size,
        )
    }

    // Every table/column here comes from static import code, never from backup JSON.
    // Match normalized values before INSERT so exact repeats are idempotent. A unique
    // key conflict with different values aborts the surrounding Room transaction.
    private fun SupportSQLiteDatabase.insertPreserving(
        table: String,
        columnCsv: String,
        values: Array<out Any?>,
        localOnly: Set<String> = emptySet(),
    ): Boolean {
        val columns = columnCsv.split(',')
        require(columns.size == values.size)
        val comparable = columns.withIndex().filterNot { it.value in localOnly }
        val sql = "SELECT 1 FROM \"$table\" WHERE " + comparable.joinToString(" AND ") { "\"${it.value}\" IS ?" } + " LIMIT 1"
        if (query(SimpleSQLiteQuery(sql, comparable.map { values[it.index] }.toTypedArray())).use { it.moveToFirst() }) return false

        val identifiers = columns.joinToString(",") { "\"$it\"" }
        val slots = columns.joinToString(",") { "?" }
        val statementSql = "INSERT INTO \"$table\" ($identifiers) VALUES ($slots)"
        try {
            compileStatement(statementSql).use { statement ->
                SimpleSQLiteQuery(statementSql, values).bindTo(statement)
                statement.executeInsert()
            }
        } catch (_: SQLiteConstraintException) {
            throw RestoreConflict(table)
        }
        return true
    }

    private fun JSONObject.optLongOrNull(key: String): Long? = if (isNull(key)) null else optLong(key)
    private fun JSONObject.optStringOrNull(key: String): String? = if (isNull(key)) null else optString(key)
}
