package com.infoagent.data.db

import androidx.room.ColumnInfo
import androidx.room.invalidationTrackerFlow
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Query
import androidx.room.Upsert
import androidx.room.withTransaction
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

/** Local-only device policy. Keep even a reopened row: old protected material stays local. */
@Entity(tableName = "ai_conversation_rule", primaryKeys = ["app_source", "peer_id"])
data class AiConversationRule(
    @ColumnInfo(name = "app_source") val appSource: String,
    @ColumnInfo(name = "peer_id") val peerId: String,
    @ColumnInfo(name = "local_only") val localOnly: Boolean,
    @ColumnInfo(name = "after_id") val afterId: Long,
    @ColumnInfo(name = "after_ts") val afterTs: Long,
    val revision: Long,
    @ColumnInfo(name = "stable_token") val stableToken: String? = null,
)

@Dao
interface AiConversationRuleDao {
    @Query("SELECT * FROM ai_conversation_rule")
    suspend fun list(): List<AiConversationRule>

    @Query("DELETE FROM ai_conversation_rule WHERE app_source=:app AND peer_id=:peer")
    suspend fun removeAlias(app: String, peer: String)

    @Query("SELECT COALESCE(MAX(revision), 0) FROM ai_conversation_rule")
    suspend fun revision(): Long

    @Upsert
    suspend fun save(rule: AiConversationRule)
}

internal class AiConversationPrivacy(private val db: InfoAgentDatabase) {
    private val dao = db.aiConversationRuleDao()
    private val queued = synchronized(activeRequests) {
        activeRequests.getOrPut(db) { ConcurrentHashMap.newKeySet() }
    }

    class WirePermit(
        private val checkAtWire: () -> Unit = {},
        private val bodyStarting: () -> Unit = {},
        private val compatibilityRejected: () -> Unit = {},
    ) {
        private val revoked = AtomicReference<IOException?>(null)
        @Volatile internal var cancel: (() -> Unit)? = null
        private var cleanups: MutableList<() -> Unit>? = mutableListOf()

        fun ensure() {
            revoked.get()?.let { throw it }
            checkAtWire()
            revoked.get()?.let { throw it }
        }

        internal fun beginBodyWrite() {
            ensure()
            // Any error once the sink is about to be used has an unknown delivery outcome.
            bodyStarting()
        }

        internal fun settleCompatibilityRejection() { compatibilityRejected() }

        internal fun onRelease(cleanup: () -> Unit) {
            val ran = synchronized(this) { cleanups?.add(cleanup) == null }
            if (ran) cleanup()
        }

        fun release() {
            val ended = synchronized(this) { cleanups.also { cleanups = null } }
            ended?.forEach { it() }
        }

        internal fun revoke(reason: IOException = Revoked()) {
            if (revoked.compareAndSet(null, reason)) cancel?.invoke()
        }
    }

    data class Snapshot(val revision: Long, val rules: List<AiConversationRule>) {
        private val byApp = rules.groupBy { it.appSource }

        fun allows(message: WechatMessageEntity): Boolean {
            if (message.source != "notification") return false
            if (message.appSource !in knownSources && rules.isNotEmpty()) return false
            val appRules = byApp[message.appSource].orEmpty()
            val relevant = appRules.filter {
                it.stableToken == null || message.conversationToken == null ||
                    it.stableToken == message.conversationToken || it.peerId == message.peerId
            }
            if (relevant.any { it.localOnly }) return false
            // postTime is the notification delivery time, not the time of a message
            // inside a replayed history. Only a new proven item crosses a reopen.
            return relevant.all {
                message.id > it.afterId && message.reportedMessageTime > it.afterTs &&
                    message.reportedMessageTime == message.ts
            }
        }

        // An old or imported brief can have uncited generated prose. Do not infer safety
        // from a subset of citations. A policy change never reauthorizes cached summaries.
        fun allowsFollowup(slice: BriefSliceEntity): Boolean =
            slice.aiPolicyRevision == revision
    }

    data class View(val app: String, val peer: String, val stableToken: String?, val localOnly: Boolean,
        val blockedElsewhere: Boolean)

    private data class SourceEvidence(val known: Boolean, val token: String?)

    private fun sourceEvidence(app: String, peer: String): SourceEvidence =
        db.openHelper.writableDatabase.query(
            "SELECT DISTINCT conversation_token FROM wechat_message WHERE app_source=? AND peer_id=? " +
                "AND source='notification' AND msg_type NOT IN ('folded','system') LIMIT 2",
            arrayOf(app, peer),
        ).use { c ->
            if (!c.moveToFirst()) SourceEvidence(false, null)
            else SourceEvidence(true, c.getString(0).takeIf { !c.moveToNext() })
        }

    private fun matching(rules: List<AiConversationRule>, app: String, peer: String, stable: String?) =
        rules.filter { it.appSource == app && (it.peerId == peer || stable != null && it.stableToken == stable) }

    fun observe(peers: List<String>) = db.invalidationTrackerFlow("wechat_message", "ai_conversation_rule")
        .map {
            db.withTransaction {
                val stored = dao.list()
                peers.flatMap { peer ->
                    knownSources.mapNotNull { app ->
                        val evidence = sourceEvidence(app, peer)
                        val direct = stored.firstOrNull { it.appSource == app && it.peerId == peer }
                        if (!evidence.known && direct == null) return@mapNotNull null
                        val token = if (evidence.known) evidence.token else direct?.stableToken
                        val same = matching(stored, app, peer, token)
                        View(app, peer, token, same.any { it.localOnly }, stored.any {
                            it.appSource == app && it.localOnly && it !in same &&
                                (it.stableToken == null || token == null)
                        })
                    }
                }
            }
        }.distinctUntilChanged()
    suspend fun snapshot(): Snapshot {
        val rows = dao.list()
        return Snapshot(rows.maxOfOrNull { it.revision } ?: 0, rows)
    }

    suspend fun setLocalOnly(app: String, peer: String, enabled: Boolean, now: Long = System.currentTimeMillis(),
        expected: View? = null): Boolean =
        changes.withLock {
            db.withTransaction {
                if (app !in knownSources || peer.isBlank()) return@withTransaction false
                val current = snapshot()
                val direct = current.rules.firstOrNull { it.appSource == app && it.peerId == peer }
                val evidence = sourceEvidence(app, peer)
                if (!evidence.known && direct == null) return@withTransaction false
                val token = if (evidence.known) evidence.token else direct?.stableToken
                if (expected != null && (expected.peer != peer || expected.app != app || expected.stableToken != token)) {
                    return@withTransaction false
                }
                val aliases = matching(current.rules, app, peer, token)
                if (aliases.any { it.localOnly } == enabled && aliases.size <= 1) return@withTransaction true
                val prior = aliases.maxByOrNull { it.revision }
                val stable = if (aliases.any { it.stableToken == null || it.stableToken != token }) null else token
                val sql = db.openHelper.writableDatabase
                val afterId = sql.query("SELECT COALESCE(MAX(id),0) FROM wechat_message WHERE app_source=?", arrayOf(app))
                    .use { check(it.moveToFirst()); it.getLong(0) }
                // Cancel already admitted calls before the new preference may be reported.
                for (permit in queued.toList()) permit.revoke()
                val canonicalPeer = prior?.peerId ?: peer
                dao.save(AiConversationRule(app, canonicalPeer, enabled, maxOf(afterId, aliases.maxOfOrNull { it.afterId } ?: 0),
                    maxOf(now, aliases.maxOfOrNull { it.afterTs } ?: 0), Math.addExact(current.revision, 1L), stable))
                for (alias in aliases) if (alias.peerId != canonicalPeer) dao.removeAlias(app, alias.peerId)
                true
            }
        }

    /** Generated drafts stay local if the briefing they came from is no longer safe to send. */
    suspend fun allowsMemo(policy: Snapshot, memo: MemoItemEntity): Boolean {
        if (memo.aiOriginProof == MemoAiOrigin.UNKNOWN) return false
        if (memo.aiOriginProof == MemoAiOrigin.USER || memo.aiOriginProof == MemoAiOrigin.RECURRING) return true
        val link = db.briefMemoLinkDao().forMemo(memo.id) ?: return false
        val slice = db.briefSliceDao().byId(link.sliceId) ?: return false
        return slice.state == "OK" && policy.allowsFollowup(slice)
    }

    suspend fun ensure(revision: Long) {
        if (dao.revision() != revision) throw Revoked()
    }

    /** Commit policy and enqueue are ordered; never hold a mutex while waiting on the network. */
    suspend fun enqueue(revision: Long, permit: WirePermit, go: () -> Unit) = changes.withLock {
        ensure(revision)
        queued.add(permit)
        permit.onRelease { queued.remove(permit) }
        try { go() } catch (t: Throwable) {
            permit.release()
            throw t
        }
    }

    internal class Revoked : IOException("会话 AI 隐私设置已变化，本次没有继续发送")

    private companion object {
        val changes = Mutex()
        val activeRequests = WeakHashMap<InfoAgentDatabase, MutableSet<WirePermit>>()
        val knownSources = setOf("wechat", "qq")
    }
}
