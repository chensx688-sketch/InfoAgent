package com.infoagent.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

private const val AMBIGUOUS_NOTIFICATION_PEERS =
    "SELECT peer_id FROM wechat_message WHERE source IN ('notification','backup_notification') GROUP BY peer_id " +
        "HAVING COUNT(DISTINCT app_source) > 1"

// Match the complete persisted entity; only content is masked on withdrawn originals.
private const val LINKED_SOURCE_COLUMNS = "id, peer_id, peer_name, sender, direction, msg_type, " +
    "CASE WHEN recalled <> 0 THEN '' ELSE content END AS content, " +
    "ts, first_ts, last_ts, source, app_source, dedup_key, recalled, archived, flagged, " +
    "conversation_token, reported_message_time"

@Dao
interface MessageDao {

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(message: WechatMessageEntity): Long

    @Query("DELETE FROM wechat_message WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM wechat_message WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<Long>)

    @Query("SELECT EXISTS(SELECT 1 FROM wechat_message WHERE dedup_key = :key)")
    suspend fun existsByDedupKey(key: String): Boolean

    @Query("SELECT COUNT(*) FROM wechat_message")
    suspend fun countAll(): Long

    @Query("SELECT COUNT(*) FROM wechat_message WHERE ts >= :from")
    suspend fun countSince(from: Long): Long

    /** 最新一条消息的时间（0=没有消息）：用来判断「监听还活着吗、数据新不新」 */
    @Query("SELECT MAX(ts) FROM wechat_message")
    suspend fun maxTs(): Long?

    @Query("SELECT * FROM wechat_message WHERE dedup_key = :key LIMIT 1")
    suspend fun findByDedupKey(key: String): WechatMessageEntity?

    @Query("SELECT * FROM wechat_message WHERE id = :id LIMIT 1")
    suspend fun findById(id: Long): WechatMessageEntity?

    // 重复通知：只推进 last_ts（D06，不新增）；乱序重放不能回拨。
    @Query("UPDATE wechat_message SET last_ts = MAX(last_ts, :ts) WHERE dedup_key = :key")
    suspend fun touchLastTs(key: String, ts: Long)

    @Query("UPDATE wechat_message SET recalled = :recalled WHERE id = :id")
    suspend fun updateRecalled(id: Long, recalled: Long)

    @Query("UPDATE wechat_message SET flagged = :flag WHERE id = :id")
    suspend fun updateFlagged(id: Long, flag: Long)

    @Query("SELECT * FROM wechat_message WHERE :flag IN (1, 2) AND flagged IN (:flag, 3) AND recalled = 0 ORDER BY ts DESC, id DESC LIMIT :limit")
    fun observeMarked(flag: Long, limit: Int): Flow<List<WechatMessageEntity>>

    @Query("UPDATE wechat_message SET flagged = CASE WHEN (flagged & :flag) != 0 THEN (flagged & ~:flag) ELSE (flagged | :flag) END " +
        "WHERE id = :id AND recalled = 0 AND :flag IN (1, 2)")
    suspend fun toggleMark(id: Long, flag: Long): Int

    @Query("UPDATE wechat_message SET flagged = (flagged & ~:expected) WHERE id = :id AND :expected IN (1, 2) AND (flagged & :expected) != 0 AND recalled = 0")
    suspend fun clearMark(id: Long, expected: Long): Int

    @Query("UPDATE wechat_message SET archived = 1 WHERE id = :id")
    suspend fun markArchived(id: Long)

    @Query("UPDATE wechat_message SET archived = 0 WHERE id = :id")
    suspend fun undoArchive(id: Long)

    @Query(
        "SELECT m.* FROM wechat_message m WHERE m.ts >= :since AND m.ts < :until " +
            "AND NOT EXISTS (SELECT 1 FROM conversation c WHERE c.peer_id = m.peer_id AND c.muted = 1) " +
            "ORDER BY m.ts DESC, m.id DESC",
    )
    fun observeInbox(since: Long, until: Long): Flow<List<WechatMessageEntity>>

    /**
     * 会话消息分页：**取最新 N 条**（limit 从 300 递增到 3000），再按时间升序返回。
     * 旧实现是 `ORDER BY ts ASC LIMIT :limit`——拿到的是最旧的 N 条，
     * 于是群聊永远显示早期消息、点“加载更早”也加不进今天的内容。
     */
    @Query(
        "SELECT * FROM (" +
            "SELECT * FROM wechat_message WHERE peer_id = :peerId AND ts >= :since " +
            "ORDER BY ts DESC, id DESC LIMIT :limit" +
            ") ORDER BY ts ASC, id ASC",
    )
    fun observeMessages(peerId: String, since: Long, limit: Int = 200): Flow<List<WechatMessageEntity>>

    @Query("""
        SELECT * FROM (
            SELECT * FROM wechat_message WHERE peer_id = :peerId AND app_source = :appSource AND source = :origin
            ORDER BY ts DESC, id DESC LIMIT :limit
        ) ORDER BY ts ASC, id ASC
    """)
    fun observeScopedMessages(peerId: String, appSource: String, origin: String, limit: Int): Flow<List<WechatMessageEntity>>

    @Query("SELECT COUNT(*) FROM wechat_message WHERE peer_id = :peerId AND app_source = :appSource " +
        "AND source = 'notification' AND recalled = 0 AND ts >= :fromTime AND ts < :toTime")
    suspend fun countTranscriptDay(peerId: String, appSource: String, fromTime: Long, toTime: Long): Int

    @Query("SELECT * FROM wechat_message WHERE peer_id = :peerId AND app_source = :appSource " +
        "AND source = 'notification' AND recalled = 0 AND ts >= :fromTime AND ts < :toTime ORDER BY ts, id LIMIT :limit")
    suspend fun transcriptDay(peerId: String, appSource: String, fromTime: Long, toTime: Long, limit: Int): List<WechatMessageEntity>

    @Query("SELECT * FROM wechat_message WHERE id = :id")
    fun observeExactMessage(id: Long): Flow<List<WechatMessageEntity>>

    @Query("""
        WITH anchor AS (
            SELECT id, ts, peer_id, app_source, source FROM wechat_message
            WHERE id = :anchorId AND peer_id = :peer AND app_source = :appSource AND source = :origin
        ), older AS (
            SELECT m.id FROM anchor a JOIN wechat_message m
            ON m.peer_id = a.peer_id AND m.app_source = a.app_source AND m.source = a.source
            WHERE a.source = 'notification' AND a.app_source IN ('qq', 'wechat')
              AND m.ts <= a.ts AND (m.ts < a.ts OR m.id < a.id)
            ORDER BY m.ts DESC, m.id DESC LIMIT 24
        ), newer AS (
            SELECT m.id FROM anchor a JOIN wechat_message m
            ON m.peer_id = a.peer_id AND m.app_source = a.app_source AND m.source = a.source
            WHERE a.source = 'notification' AND a.app_source IN ('qq', 'wechat')
              AND m.ts >= a.ts AND (m.ts > a.ts OR m.id > a.id)
            ORDER BY m.ts ASC, m.id ASC LIMIT 24
        )
        SELECT * FROM wechat_message WHERE id IN (
            SELECT id FROM anchor UNION ALL SELECT id FROM older UNION ALL SELECT id FROM newer
        ) ORDER BY ts ASC, id ASC
    """)
    fun observeAnchorWindow(anchorId: Long, peer: String, appSource: String, origin: String): Flow<List<WechatMessageEntity>>

    data class HistoryPreview(
        val peerId: String, val peerName: String, val appSource: String, val origin: String,
        val content: String, val sender: String, val msgType: String, val direction: String,
        val ts: Long, val latestId: Long, val count: Int,
    )

    @Query("""
        SELECT m.peer_id AS peerId, m.peer_name AS peerName, m.app_source AS appSource,
               m.source AS origin, CASE WHEN m.recalled <> 0 THEN '' ELSE m.content END AS content,
               m.sender, CASE WHEN m.recalled <> 0 THEN 'recall' ELSE m.msg_type END AS msgType, m.direction,
               m.ts, m.id AS latestId, grouped.cnt AS count
        FROM wechat_message m
        JOIN (
           SELECT MAX(id) AS selectedId, COUNT(*) AS cnt
           FROM wechat_message GROUP BY peer_id, app_source, source
        ) grouped ON m.id = grouped.selectedId
    """)
    fun observeHistoryPreviews(): Flow<List<HistoryPreview>>

    @Query("SELECT * FROM wechat_message ORDER BY ts DESC LIMIT :limit")
    fun observeRecent(limit: Int = 200): Flow<List<WechatMessageEntity>>

    @Query("SELECT * FROM wechat_message WHERE ts BETWEEN :from AND :to ORDER BY ts ASC")
    suspend fun messagesBetween(from: Long, to: Long): List<WechatMessageEntity>

    @Query("SELECT * FROM wechat_message WHERE ts >= :since ORDER BY ts ASC LIMIT :limit")
    suspend fun messagesSince(since: Long, limit: Int): List<WechatMessageEntity>

    /** 自动整理的水位查询：按**消息 id** 推进（A3），不要与按时间的 messagesSince 混用 */
    @Query("SELECT * FROM wechat_message WHERE id > :afterId ORDER BY id ASC LIMIT :limit")
    suspend fun messagesAfterId(afterId: Long, limit: Int): List<WechatMessageEntity>

    // Do not advance the watermark across a deferred row, even if a later ID has an older timestamp.
    @Query("""
        SELECT * FROM wechat_message
        WHERE id > :afterId AND ts <= :upperTs
          AND id <= COALESCE(
            (SELECT MIN(id) - 1 FROM wechat_message WHERE id > :afterId AND ts > :upperTs),
            9223372036854775807
          )
        ORDER BY id ASC LIMIT :limit
    """)
    suspend fun messagesAfterIdThroughHistoricalWindow(afterId: Long, upperTs: Long, limit: Int): List<WechatMessageEntity>

    @Query("SELECT MAX(id) FROM wechat_message")
    suspend fun maxMessageId(): Long?

    /**
     * 按主键分页，先排除静音、忽略、撤回和系统消息；实际外发还须通过本地相关性规则。
     *
     * [sinceTs] 是时间下限：升级/首次运行游标为 0 时，不能把两个月前的历史消息送进模型——
     * 模型会按旧消息里的「明天」生成早已过期的待办。超出窗口的消息只跳过，游标照常推进。
     */
    @Query(
        """
        SELECT m.* FROM wechat_message m
        WHERE m.id > :afterId AND m.id <= :throughId
          AND m.ts >= :sinceTs
          AND m.recalled = 0 AND m.msg_type NOT IN ('folded', 'system')
          AND NOT EXISTS (SELECT 1 FROM conversation c WHERE c.peer_id = m.peer_id AND c.muted = 1)
          AND NOT EXISTS (SELECT 1 FROM watch_rule r WHERE r.rule_type = 'PEER' AND r.action = 'IGNORE' AND r.value = m.peer_id)
        ORDER BY m.id LIMIT :limit
        """,
    )
    suspend fun autoMemoCandidates(
        afterId: Long,
        throughId: Long,
        sinceTs: Long,
        limit: Int,
    ): List<WechatMessageEntity>
    /** 当前窗口内的消息条数（切换简报栏目时显示差异） */
    @Query("SELECT COUNT(*) FROM wechat_message WHERE ts >= :from AND ts < :to")
    suspend fun countBetween(from: Long, to: Long): Int

    /** C10：中文单字/跨词命中不了 FTS(bigram) 时的 LIKE 兜底 */
    @Query("SELECT * FROM wechat_message WHERE recalled = 0 AND content LIKE '%' || :q || '%' ORDER BY ts DESC LIMIT :limit")
    suspend fun searchLike(q: String, limit: Int): List<WechatMessageEntity>

    @Query(
        "SELECT * FROM wechat_message WHERE app_source = :appSource AND recalled = 0 AND content LIKE '%' || :q || '%' " +
            "ORDER BY ts DESC LIMIT :limit",
    )
    suspend fun searchLikeByApp(q: String, appSource: String, limit: Int): List<WechatMessageEntity>

    data class PeerCount(
        @androidx.room.ColumnInfo(name = "peerId") val peerId: String,
        @androidx.room.ColumnInfo(name = "cnt") val cnt: Long,
    )

    /** C11：每个会话的总条数（SQL 聚合，不再只统计最近 400 条） */
    @Query("SELECT peer_id AS peerId, COUNT(*) AS cnt FROM wechat_message GROUP BY peer_id")
    suspend fun countsByPeer(): List<PeerCount>

    @Query("SELECT peer_id AS peerId, COUNT(*) AS cnt FROM wechat_message GROUP BY peer_id")
    fun observeCountsByPeer(): kotlinx.coroutines.flow.Flow<List<PeerCount>>

    /** 每个会话最新一条消息（会话列表第二行用） */
    data class LastPeerMessage(
        @androidx.room.ColumnInfo(name = "peerId") val peerId: String,
        @androidx.room.ColumnInfo(name = "content") val content: String?,
        @androidx.room.ColumnInfo(name = "sender") val sender: String?,
        @androidx.room.ColumnInfo(name = "msgType") val msgType: String?,
        @androidx.room.ColumnInfo(name = "direction") val direction: String?,
        @androidx.room.ColumnInfo(name = "ts") val ts: Long?,
    )

    /**
     * 每个会话的最后一条消息。
     *
     * 用 **MAX(id)** 而不是 MAX(ts)：同一分钟的连发时间戳会并列，
     * 按 ts 取会把第二行显示成更早那句（用户以为消息丢了）。
     */
    @Query(
        """
        SELECT m.peer_id AS peerId, CASE WHEN m.recalled <> 0 THEN '' ELSE m.content END AS content,
               m.sender AS sender, CASE WHEN m.recalled <> 0 THEN 'recall' ELSE m.msg_type END AS msgType,
               m.direction AS direction, m.ts AS ts
        FROM wechat_message m
        JOIN (SELECT peer_id, MAX(id) AS maxId FROM wechat_message GROUP BY peer_id) latest
          ON m.id = latest.maxId
        """,
    )
    fun observeLastMessages(): kotlinx.coroutines.flow.Flow<List<LastPeerMessage>>
    /** 简报可视化：某天 0–23 点每小时的入站消息量（按本机时区取小时） */
    data class HourCount(
        @androidx.room.ColumnInfo(name = "hr") val hour: Int,
        @androidx.room.ColumnInfo(name = "cnt") val cnt: Long,
    )

    @Query(
        "SELECT CAST(strftime('%H', ts / 1000, 'unixepoch', 'localtime') AS INTEGER) AS hr, " +
            "COUNT(*) AS cnt FROM wechat_message " +
            "WHERE ts >= :from AND ts < :to GROUP BY hr ORDER BY hr ASC",
    )
    suspend fun hourlyCounts(from: Long, to: Long): List<HourCount>

    /** 简报可视化：某天各会话的消息量（Top N，用于会话热度条） */
    @Query(
        "SELECT peer_id AS peerId, COUNT(*) AS cnt FROM wechat_message " +
            "WHERE ts >= :from AND ts < :to GROUP BY peer_id ORDER BY cnt DESC LIMIT :limit",
    )
    suspend fun countsByPeerBetween(from: Long, to: Long, limit: Int): List<PeerCount>

    @Query("SELECT * FROM wechat_message WHERE id IN (:ids) ORDER BY ts ASC")
    suspend fun byIds(ids: List<Long>): List<WechatMessageEntity>

    @Query("SELECT " + LINKED_SOURCE_COLUMNS + " FROM wechat_message WHERE id IN (:ids)")
    suspend fun linkedSourcesByIds(ids: List<Long>): List<WechatMessageEntity>

    @Query("SELECT " + LINKED_SOURCE_COLUMNS + " FROM wechat_message WHERE id IN (:ids)")
    fun observeLinkedSourceRows(ids: List<Long>): Flow<List<WechatMessageEntity>>

    @Query("SELECT * FROM wechat_message WHERE id IN (:ids) AND recalled = 0 ORDER BY ts ASC")
    suspend fun visibleSearchHits(ids: List<Long>): List<WechatMessageEntity>

    @Query("SELECT id FROM wechat_message WHERE id IN (:ids) AND recalled = 0")
    fun observeSearchVisibleIds(ids: List<Long>): Flow<List<Long>>

    /**
     * 简报要点跳回原话时，给目标消息补上下文（前后各一段时间内的同会话消息）。
     * 只取这一段时间窗，避免把整段长会话读进内存。
     */
    @Query(
        "SELECT " + LINKED_SOURCE_COLUMNS + " FROM wechat_message WHERE peer_id = :peerId AND app_source = :appSource AND source = :origin " +
            "AND :appSource IN ('wechat','qq') AND :origin IN ('notification','paste') " +
            "AND ts BETWEEN :from AND :to ORDER BY ts ASC, id ASC LIMIT 80",
    )
    suspend fun aroundPeer(peerId: String, appSource: String, origin: String, from: Long, to: Long): List<WechatMessageEntity>

    // 撤回匹配候选（§8.8：先限定应用和会话，再按发送者、时间窗取最近候选）
    @Query(
        "SELECT * FROM wechat_message WHERE app_source = :appSource AND peer_id = :peerId AND sender = :sender AND direction = 'IN' " +
            "AND ts BETWEEN :from AND :to AND recalled = 0 ORDER BY ts DESC LIMIT 3"
    )
    suspend fun withdrawCandidates(appSource: String, peerId: String, sender: String, from: Long, to: Long): List<WechatMessageEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertConversation(conversation: ConversationEntity)

    /** B5：插入沿用 IGNORE，避免每条消息 REPLACE 掉 priority/muted */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertConversationIgnore(conversation: ConversationEntity): Long

    // 接受晚到的历史记录，但名称与排序时间以最新收到的消息为准。
    @Query(
        "UPDATE conversation SET name = CASE WHEN last_ts IS NULL OR :lastTs >= last_ts THEN :name ELSE name END, " +
            "is_group = :isGroup, last_ts = CASE WHEN last_ts IS NULL OR :lastTs > last_ts THEN :lastTs ELSE last_ts END " +
            "WHERE peer_id = :peerId"
    )
    suspend fun updateConversationFromMessage(peerId: String, name: String, isGroup: Long, lastTs: Long)

    /** B2：历史发送者（sender 列，过滤掉等于会话名的） */
    @Query("SELECT DISTINCT sender FROM wechat_message WHERE peer_id = :peer AND sender != :peer AND sender != '' LIMIT 30")
    suspend fun senderNames(peer: String): List<String>

    @Query(AMBIGUOUS_NOTIFICATION_PEERS)
    suspend fun ambiguousNotificationPeers(): List<String>

    @Query(AMBIGUOUS_NOTIFICATION_PEERS)
    fun observeAmbiguousNotificationPeers(): Flow<List<String>>


    @Query("UPDATE conversation SET is_group = :isGroup WHERE peer_id = :peerId")
    suspend fun setConversationGroup(peerId: String, isGroup: Long)

    /** B2 纠正为单聊后：把历史 sender 归并回会话名，避免前缀继续把它判成群 */
    @Query("UPDATE wechat_message SET sender = :peerName WHERE peer_id = :peerId")
    suspend fun resetSenders(peerId: String, peerName: String)

    @Query("UPDATE conversation SET last_ts = CASE WHEN last_ts IS NULL OR :ts > last_ts THEN :ts ELSE last_ts END WHERE peer_id = :peerId")
    suspend fun touchConversation(peerId: String, ts: Long)

    @Query("UPDATE conversation SET priority = :priority WHERE peer_id = :peerId")
    suspend fun setConversationPriority(peerId: String, priority: Long)

    /** 置顶优先，其次按最后时间倒序（会话列表与「置顶」分组都按这个顺序） */
    @Query("SELECT * FROM conversation ORDER BY pinned DESC, COALESCE(last_ts,0) DESC")
    fun observeConversations(): Flow<List<ConversationEntity>>

    /** 采集范围开关：muted=1 表示这个会话不收（NotificationListenerService 直接丢） */
    @Query("UPDATE conversation SET muted = :muted WHERE peer_id = :peerId")
    suspend fun setConversationMuted(peerId: String, muted: Long)

    /** 不采集的会话：生成简报时也要把这些会话的历史消息滤掉 */
    @Query("SELECT peer_id FROM conversation WHERE muted = 1")
    suspend fun mutedPeers(): List<String>

    @Query("SELECT * FROM conversation WHERE peer_id = :peerId LIMIT 1")
    suspend fun conversation(peerId: String): ConversationEntity?

    @Query("SELECT * FROM watch_rule")
    fun observeWatchRules(): Flow<List<WatchRuleEntity>>

    @Query("SELECT value FROM watch_rule WHERE rule_type = 'PEER' AND action = 'FOCUS'")
    suspend fun focusPeers(): List<String>

    @Query("SELECT value FROM watch_rule WHERE rule_type = 'PEER' AND action = 'FOCUS'")
    fun observeFocusPeers(): Flow<List<String>>

    @Query("SELECT peer_id FROM conversation WHERE priority = 1")
    suspend fun priorityPeerIds(): List<String>

    @Query("SELECT value FROM watch_rule WHERE rule_type = 'PEER' AND action = 'IGNORE'")
    suspend fun ignoredPeerIds(): List<String>

    @Query("SELECT value FROM watch_rule WHERE rule_type = 'PEER' AND action = 'IGNORE'")
    fun observeIgnoredPeers(): Flow<List<String>>

    @Query("SELECT peer_id FROM conversation WHERE is_group = 1")
    suspend fun groupPeerIds(): List<String>

    /** R5：关注会话真正落库（此前 watch_rule 只有读没有写） */
    @Insert
    suspend fun insertWatchRule(rule: WatchRuleEntity): Long

    @Query("DELETE FROM watch_rule WHERE rule_type = 'PEER' AND action = 'FOCUS' AND value = :peerId")
    suspend fun clearFocus(peerId: String)

    @Query("SELECT * FROM attach_item WHERE msg_id = :msgId")
    suspend fun attachesOf(msgId: Long): List<AttachItemEntity>

    /** 置顶：列表顶部单独一段，排序时优先（见 [observeConversations]） */
    @Query("UPDATE conversation SET pinned = :pinned WHERE peer_id = :peerId")
    suspend fun setConversationPinned(peerId: String, pinned: Long)

    /** 置顶会话（v13） */
    @Query("SELECT peer_id FROM conversation WHERE pinned = 1")
    suspend fun pinnedPeers(): List<String>

    // 搜索命中的前后文须有同样的来源；旧 peer_id 不能单独认定是同一会话。
    @Query(
        "SELECT * FROM wechat_message WHERE peer_id = :peerId AND app_source = :appSource AND source = :origin " +
            "AND :appSource IN ('wechat','qq') AND :origin IN ('notification','paste') " +
            "AND recalled = 0 AND (ts < :ts OR (ts = :ts AND id < :id)) ORDER BY ts DESC, id DESC LIMIT 1",
    )
    suspend fun messageBefore(peerId: String, appSource: String, origin: String, ts: Long, id: Long): WechatMessageEntity?

    @Query(
        "SELECT * FROM wechat_message WHERE peer_id = :peerId AND app_source = :appSource AND source = :origin " +
            "AND :appSource IN ('wechat','qq') AND :origin IN ('notification','paste') " +
            "AND recalled = 0 AND (ts > :ts OR (ts = :ts AND id > :id)) ORDER BY ts ASC, id ASC LIMIT 1",
    )
    suspend fun messageAfter(peerId: String, appSource: String, origin: String, ts: Long, id: Long): WechatMessageEntity?
}
