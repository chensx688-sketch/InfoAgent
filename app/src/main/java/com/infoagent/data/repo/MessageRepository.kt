package com.infoagent.data.repo

import androidx.room.withTransaction
import com.infoagent.data.db.ConversationEntity
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.WechatMessageEntity
import com.infoagent.data.util.DedupKeys

/** 采集层通知解析后的标准化入站消息 */
data class IncomingMessage(
    val appSource: String, // wechat/qq/...
    val peerId: String,
    val peerName: String,
    val sender: String,
    val direction: String, // IN/OUT/OTHER
    val msgType: String,
    val content: String,
    val ts: Long,
    val notificationKey: String = "", // tag:category，空按 none
    val isGroup: Boolean = false,
    /** 结构化消息的去重盐（如 #0/#1），让同分钟同内容的多条消息各自保留 */
    val dedupSalt: String = "",
    val source: String = "notification",
    val conversationToken: String? = null,
    val reportedMessageTime: Long = 0,
)

sealed interface IngestResult {
    data class Created(val id: Long) : IngestResult
    data class Duplicate(val id: Long) : IngestResult
    /** 会话被用户设成「不采集」（conversation.muted=1）：直接丢弃，不入库 */
    data object Muted : IngestResult
}

/**
 * 消息写入链路（§7 D06 / §8.8 / P0-1）：
 * - 去重：dedup_key 命中 → 只刷新 last_ts 与会话时间，不新增；
 * - 新建：主表 + FTS（同连接事务内） + 会话 upsert，三者原子；
 * - 删除：主表 + FTS 同步删。
 */
class MessageRepository(private val db: InfoAgentDatabase) {

    private val dao = db.messageDao()

    suspend fun ingest(msg: IncomingMessage): IngestResult = db.withTransaction {
        ingestInTransaction(msg)
    }

    /** Keep an explicit paste all-or-nothing, including conversation and FTS mutations. */
    internal suspend fun ingestPasteBatch(messages: List<IncomingMessage>): Int = db.withTransaction {
        var added = 0
        for (message in messages) {
            if (ingestInTransaction(message) is IngestResult.Created) added++
        }
        added
    }

    private suspend fun ingestInTransaction(msg: IncomingMessage): IngestResult {
        // 采集范围：用户点名「不收这个会话」时最先拦掉，省得先入库再清理
        if (dao.conversation(msg.peerId)?.muted == 1L) return IngestResult.Muted

        val dedupKey = DedupKeys.messageDedupKey(
            appSource = msg.appSource,
            peerId = msg.peerId,
            sender = msg.sender,
            content = msg.content,
            notificationKey = msg.notificationKey,
            tsMillis = msg.ts,
            salt = msg.dedupSalt,
        )
        val existing = dao.findByDedupKey(dedupKey)
        if (existing != null) {
            // D06：重复通知只刷新 last_ts，不新增
            dao.touchLastTs(dedupKey, msg.ts)
            dao.touchConversation(msg.peerId, msg.ts)
            return IngestResult.Duplicate(existing.id)
        }
        val id = dao.insert(
            WechatMessageEntity(
                peerId = msg.peerId,
                peerName = msg.peerName,
                sender = msg.sender,
                direction = msg.direction,
                msgType = msg.msgType,
                content = msg.content,
                ts = msg.ts,
                firstTs = msg.ts,
                lastTs = msg.ts,
                source = msg.source,
                appSource = msg.appSource,
                dedupKey = dedupKey,
                conversationToken = msg.conversationToken.takeIf { msg.source == "notification" },
                reportedMessageTime = msg.reportedMessageTime.takeIf { msg.source == "notification" } ?: 0,
            ),
        )
        // 同事务同连接写 FTS（P0-1 应用层写入点）
        db.ftsStore.writeRow(db.openHelper.writableDatabase, id, msg.content, msg.sender, msg.peerName)
        // B5：不整行 REPLACE（否则每条消息都会重置 priority/muted）
        val alreadyGroup = dao.conversation(msg.peerId)?.isGroup == 1L
        val groupFlag = if (msg.isGroup || alreadyGroup) 1L else 0L
        dao.insertConversationIgnore(
            ConversationEntity(
                peerId = msg.peerId,
                name = msg.peerName,
                isGroup = groupFlag,
                lastTs = msg.ts,
            ),
        )
        dao.updateConversationFromMessage(msg.peerId, msg.peerName, groupFlag, msg.ts)
        return IngestResult.Created(id)
    }

    /** 删除消息：先入回收站（B1 接线），再物理删除主表与 FTS */
    suspend fun deleteMessage(message: WechatMessageEntity) = deleteMessage(message.id)

    suspend fun deleteMessage(id: Long): Boolean = db.withTransaction {
        val message = dao.findById(id) ?: return@withTransaction false
        val attachments = org.json.JSONArray()
        dao.attachesOf(id).forEach { a ->
            attachments.put(org.json.JSONObject().put("id", a.id).put("type", a.type)
                .put("content", a.content ?: org.json.JSONObject.NULL).put("ts", a.ts))
        }
        com.infoagent.data.export.RecycleController(db).softDelete(
            "wechat_message",
            org.json.JSONObject()
                .put("id", message.id)
                .put("attachments", attachments)
                .put("peer_id", message.peerId)
                .put("peer_name", message.peerName)
                .put("sender", message.sender)
                .put("direction", message.direction)
                .put("msg_type", message.msgType)
                .put("content", message.content)
                .put("ts", message.ts)
                .put("first_ts", message.firstTs)
                .put("last_ts", message.lastTs)
                .put("source", message.source)
                .put("app_source", message.appSource)
                .put("dedup_key", message.dedupKey)
                .put("recalled", message.recalled)
                .put("archived", message.archived)
                .put("flagged", message.flagged),
        )
        dao.deleteById(id)
        db.ftsStore.deleteRow(db.openHelper.writableDatabase, id)
        true
    }

    suspend fun markRecalled(id: Long, recalled: Long = 1) = dao.updateRecalled(id, recalled)

    suspend fun search(query: String, limit: Int = 100, appSource: String? = null): List<WechatMessageEntity> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        // C10：FTS（bigram）与 LIKE 合并，单字查询/跨词查询也能命中
        val ids = runCatching { db.ftsStore.search(q, limit, appSource) }.getOrDefault(emptyList())
        val ftsRows = if (ids.isEmpty()) emptyList() else dao.visibleSearchHits(ids)
        if (ftsRows.size >= limit) return ftsRows
        val fallback = if (appSource == null) dao.searchLike(q, limit) else dao.searchLikeByApp(q, appSource, limit)
        val likeRows = fallback.filterNot { row -> ftsRows.any { it.id == row.id } }
        return (ftsRows + likeRows).take(limit)
    }
}