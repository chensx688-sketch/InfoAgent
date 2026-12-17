package com.infoagent.agent

import androidx.room.withTransaction
import com.infoagent.data.db.BriefOverflow
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.WechatMessageEntity
import com.infoagent.data.util.DedupKeys

/** Never reconstruct an offer from a watermark or a model-supplied citation. */
internal class BriefOverflowStore(private val db: InfoAgentDatabase) {
    data class Input(
        val fresh: List<WechatMessageEntity>,
        val deferred: List<WechatMessageEntity>,
        val unusable: List<Long>,
    )

    private val dao get() = db.briefOverflowDao()

    suspend fun load(
        fresh: List<WechatMessageEntity>, now: Long, cutoff: Long, includeOverflow: Boolean,
    ): Input = db.withTransaction {
        // Existing overflow receipts cannot silently re-enter with the fresh time-window rows.
        val tracked = fresh.map { it.id }.chunked(400).flatMap { dao.receipts(it) }.mapTo(hashSetOf()) { it.messageId }
        val genuinelyFresh = fresh.filterNot { it.id in tracked }
        if (!includeOverflow) return@withTransaction Input(genuinelyFresh, emptyList(), emptyList())
        val selected = dao.eligible(now - RETENTION_MS, cutoff, BriefingPipeline.SLICE_MESSAGE_LIMIT)
        val byId = currentRows(selected.map { it.messageId })
        val matching = selected.mapNotNull { item -> byId[item.messageId]?.takeIf { fingerprint(it) == item.fingerprint } }
        val good = matching.mapTo(hashSetOf()) { it.id }
        // Do not restore eligibility if a replacement row or altered content later changes back.
        Input(genuinelyFresh, matching, selected.map { it.messageId }.filterNot(good::contains))
    }

    /** This precedes transport. On unknown outcomes a future run must not retransmit this overflow. */
    suspend fun beginOffer(
        messages: List<WechatMessageEntity>, offer: String, canStillSend: suspend (List<WechatMessageEntity>) -> Boolean,
    ): Boolean = db.withTransaction {
        if (messages.isEmpty()) return@withTransaction true
        val ids = messages.map { it.id }
        val now = currentRows(ids)
        for (captured in messages) {
            val current = now[captured.id] ?: return@withTransaction false
            if (fingerprint(current) != fingerprint(captured)) return@withTransaction false
        }
        if (!canStillSend(now.values.toList())) return@withTransaction false
        val queued = dao.receipts(ids)
        if (queued.size != ids.size || queued.any { it.state != "QUEUED" }) return@withTransaction false
        check(dao.claim(ids, offer) == ids.size)
        true
    }

    /** The caller must have evidence that no body write began, not merely a failed call. */
    suspend fun releaseUnsent(
        offer: String, canStillSend: (WechatMessageEntity) -> Boolean,
    ) = db.withTransaction {
        val claimed = dao.offered(offer)
        val live = currentRows(claimed.map(BriefOverflow::messageId))
        val stillEligible = claimed.mapNotNull { item ->
            live[item.messageId]?.takeIf { fingerprint(it) == item.fingerprint && canStillSend(it) }?.id
        }
        stillEligible.chunked(400).forEach { dao.requeueUnsent(offer, it) }
        dao.withholdRemainingOffer(offer)
    }

    /** Called inside the successful slice transaction, before its scan cursor becomes visible. */
    suspend fun record(
        deferred: List<WechatMessageEntity>, blocked: List<Long>, offer: String?, now: Long,
    ) {
        val existing = currentRows(deferred.map { it.id })
        val inserts = deferred.filter { m -> existing[m.id]?.let { fingerprint(it) == fingerprint(m) } == true }
        if (inserts.isNotEmpty()) dao.append(inserts.map { BriefOverflow(it.id, fingerprint(it), now, "QUEUED") })
        blocked.distinct().chunked(400).forEach { dao.withhold(it) }
        if (offer != null) dao.finish(offer)
        dao.prune(now - RETENTION_MS)
    }

    private suspend fun currentRows(ids: List<Long>) =
        ids.distinct().chunked(400).flatMap { db.messageDao().byIds(it) }.associateBy { it.id }

    private fun fingerprint(m: WechatMessageEntity) = DedupKeys.sha256Hex(listOf(
        m.id.toString(), m.dedupKey, m.appSource, m.source, m.peerId, m.sender, m.ts.toString(),
        m.recalled.toString(), DedupKeys.contentHash(m.content),
    ))

    private companion object {
        // One day, no historical replay after long pauses or an intentionally archived brief.
        const val RETENTION_MS = 24L * 60 * 60 * 1_000
    }
}
