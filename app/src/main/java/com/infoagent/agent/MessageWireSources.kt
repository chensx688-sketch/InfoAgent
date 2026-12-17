package com.infoagent.agent

import android.database.Cursor
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.WechatMessageEntity
import com.infoagent.data.util.DedupKeys
import java.io.IOException

/** Exact local evidence embodied in this request, not a global message/backup revision. */
internal class MessageWireSources(private val db: InfoAgentDatabase, messages: Collection<WechatMessageEntity>) {
    private data class Proof(
        val id: Long,
        val app: String,
        val origin: String,
        val peer: String,
        val peerName: String,
        val sender: String,
        val direction: String,
        val type: String,
        val dedup: String,
        val timestamp: Long,
        val token: String?,
        val reportedTime: Long,
        val contentHash: String,
    ) {
        constructor(row: WechatMessageEntity) : this(
            row.id, row.appSource, row.source, row.peerId, row.peerName, row.sender,
            row.direction, row.msgType, row.dedupKey, row.ts, row.conversationToken,
            row.reportedMessageTime, DedupKeys.contentHash(row.content),
        )
        constructor(row: Cursor) : this(
            row.getLong(0), row.getString(1), row.getString(2), row.getString(3),
            row.getString(4), row.getString(5), row.getString(6), row.getString(7),
            row.getString(8), row.getLong(9), row.getString(10), row.getLong(11),
            DedupKeys.contentHash(row.getString(12)),
        )
    }

    private val proofs = messages.map(::Proof).distinct()
    private val byId = proofs.associateBy(Proof::id)
    // These are locally generated Longs, not prompt text or SQL identifiers. One SELECT
    // gives all selected sources a single DB snapshot even beyond SQLite's bind limit.
    private val ids = byId.keys.joinToString(",")

    class Changed : IOException("部分原消息已撤回、删除或变更，本次未继续整理")

    /** Called before enqueue and by the guarded real transport, including at first body write. */
    fun ensure() {
        if (proofs.isEmpty()) return
        if (proofs.size != byId.size || byId.keys.any { it <= 0L }) throw Changed()
        val valid = try {
            db.openHelper.readableDatabase.query(
                "SELECT id,app_source,source,peer_id,peer_name,sender,direction,msg_type," +
                    "dedup_key,ts,conversation_token,reported_message_time,content " +
                    "FROM wechat_message WHERE recalled=0 AND archived=0 AND id IN ($ids)",
            ).use { rows ->
                rows.count == proofs.size && generateSequence { if (rows.moveToNext()) Proof(rows) else null }
                    .all { it == byId[it.id] }
            }
        } catch (_: RuntimeException) {
            // Failure to verify the source is not permission to send the old prompt.
            false
        }
        if (!valid) throw Changed()
    }
}
