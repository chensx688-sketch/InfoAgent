package com.infoagent.data.repo

import androidx.room.InvalidationTracker
import androidx.room.withTransaction
import com.infoagent.data.db.AutoMemoJobEntity
import com.infoagent.data.db.AutoMemoReviewSource
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.MemoItemEntity
import com.infoagent.data.util.DedupKeys
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapLatest
import org.json.JSONArray
import org.json.JSONObject

/** Exact local review grants live only in their committed job and are never included in backup. */
internal class ExactAutoMemoReview(private val db: InfoAgentDatabase) {
    data class Page(val rows: List<MemoItemEntity>, val hasUnlistedItems: Boolean)
    data class Batch(val ticket: String, val committedAt: Long, val reviewable: Int)
    data class Inbox(val batches: List<Batch>, val hasMore: Boolean)

    private data class Item(val memo: MemoItemEntity, val proof: String, val sources: Set<Long>)
    private data class Grant(val proof: String, val sources: Set<Long>)
    private data class CachedGrant(val inputs: List<AutoMemoReviewSource>, val grant: Grant?)
    private data class Lease(
        val job: AutoMemoJobEntity, val raw: String, val json: JSONObject, val review: JSONObject,
        val grants: Map<Long, Grant>,
    )
    companion object {
        private const val KEY = "localBatchReview"
        private const val RANGE = 128L
        private const val MAX_ITEMS = 128
        private const val INBOX_SIZE = 12
        private const val INBOX_JOB_LIMIT = 32
        private const val INBOX_REFRESH_MS = 450L
        private const val LOOKUP_BATCH = 400
        private const val MARKER = "\"localBatchReview\":"
        private const val MAX_SOURCES_PER_ITEM = 20
        private val canonicalUuid = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
        private val digest = Regex("[0-9a-f]{64}")

        fun validTicket(ticket: String?): Boolean = keyOf(ticket) != null

        private fun keyOf(ticket: String?): Long? {
            if (ticket == null || ticket.length !in 38..52) return null
            val id = ticket.substringBefore('.')
            if (!canonicalUuid.matches(ticket.substringAfter('.', ""))) return null
            return id.toLongOrNull(36)?.takeIf { it > 0 && it.toString(36) == id }
        }
    }

    /** Must run inside the existing commit that saves DONE, the new memos, and their source links. */
    suspend fun prepare(jobId: Long, body: JSONObject, memoIds: List<Long>, epoch: Long): String? {
        if (jobId <= 0 || memoIds.isEmpty() || memoIds.distinct().size != memoIds.size) return null
        // Do not change how many legitimate tasks commit. Bound only this shortcut.
        val actual = lookup(memoIds.take(MAX_ITEMS))
        if (actual.isEmpty()) return null
        val grant = JSONObject()
        actual.forEach { item ->
            grant.put(item.memo.id.toString(), JSONObject().put("proof", item.proof)
                .put("sources", JSONArray(item.sources.toList())))
        }
        val ticket = "${jobId.toString(36)}.${UUID.randomUUID()}"
        body.put(KEY, JSONObject().put("version", 1).put("ticket", ticket).put("generation", epoch).put("grants", grant).put("unlisted", memoIds.size > MAX_ITEMS))
        return ticket
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun changes() = callbackFlow {
        val observer = object : InvalidationTracker.Observer(
            "auto_memo_job", "memo_item", "memo_source", "wechat_message", "stored_content_epoch",
        ) {
            override fun onInvalidated(tables: Set<String>) { trySend(Unit) }
        }
        db.invalidationTracker.addObserver(observer)
        trySend(Unit)
        awaitClose { db.invalidationTracker.removeObserver(observer) }
    }.conflate()

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observe(ticket: String) = changes()
        .mapLatest { db.withTransaction { pageInTransaction(ticket) } }.flowOn(Dispatchers.IO)

    /**
     * First read is immediate. Later Room events conflate while the single-reader waits,
     * so a busy conversation cannot hold the first emission or the final refresh forever.
     */
    fun observeInbox() = flow {
        var first = true
        val cache = mutableMapOf<Long, CachedGrant>()
        changes().collect {
            if (!first) delay(INBOX_REFRESH_MS)
            first = false
            emit(readInbox(cache))
        }
    }.distinctUntilChanged().flowOn(Dispatchers.IO)

    /**
     * The inbox shows counts, not memo text. Read at most the newest 32 candidate
     * receipts, once in bounded batches of their memo IDs, without a writable
     * Room transaction. A before/after epoch and job-receipt check excludes a
     * clear/restoration/acknowledgment crossing this read. Items still go through
     * the authoritative exact transaction when opened or changed.
     */
    suspend fun readInbox(): Inbox = readInbox(mutableMapOf())

    private suspend fun readInbox(cache: MutableMap<Long, CachedGrant>): Inbox {
        val epoch = db.storedContentGenerationDao().generation() ?: 0L
        val from = firstActiveId()
        fun changedGeneration(current: Long?) = (current ?: 0L) != epoch
        val dao = db.agentDao()
        val heads = dao.reviewInboxJobHeads(from, MARKER, INBOX_JOB_LIMIT + 1)
        val leases = heads.take(INBOX_JOB_LIMIT).mapNotNull { decode(it, epoch) }
        val relevant = leases.flatMapTo(linkedSetOf()) { it.grants.keys }
        val fresh = grants(relevant.toList(), cache)
        val finalHeads = dao.reviewInboxJobHeads(firstActiveId(), MARKER, INBOX_JOB_LIMIT + 1)
        val finalJobs = finalHeads.take(INBOX_JOB_LIMIT).associateBy { it.id }
        if (changedGeneration(db.storedContentGenerationDao().generation())) {
            cache.clear()
            return Inbox(emptyList(), false)
        }
        val found = ArrayList<Batch>(INBOX_SIZE)
        for (lease in leases) {
            if (finalJobs[lease.job.id]?.resultJson != lease.raw) continue
            val ready = lease.grants.count { (id, expected) -> fresh[id] == expected }
            if (ready == 0) continue
            if (found.size == INBOX_SIZE) return Inbox(found, true)
            found.add(Batch(lease.review.getString("ticket"), lease.job.updatedAt, ready))
        }
        return Inbox(found, finalHeads.size > INBOX_JOB_LIMIT)
    }

    suspend fun rowsInTransaction(ticket: String): List<MemoItemEntity> = pageInTransaction(ticket).rows

    suspend fun pageInTransaction(ticket: String): Page {
        val lease = load(ticket) ?: return Page(emptyList(), false)
        return Page(liveRows(lease), lease.review.optBoolean("unlisted"))
    }

    private suspend fun liveRows(lease: Lease) =
        lookup(lease.grants.keys.toList()).filter { actual ->
            lease.grants[actual.memo.id] == Grant(actual.proof, actual.sources)
        }.map { it.memo }

    suspend fun acknowledge(ticket: String, expected: MemoItemEntity, newTitle: String, now: Long): Boolean =
        db.withTransaction {
            val title = newTitle.trim()
            if (title.isEmpty() || title.length > 200) return@withTransaction false
            val lease = load(ticket) ?: return@withTransaction false
            val expectedGrant = lease.grants[expected.id] ?: return@withTransaction false
            val actual = lookup(listOf(expected.id)).singleOrNull() ?: return@withTransaction false
            if (actual.memo != expected || expectedGrant != Grant(actual.proof, actual.sources))
                return@withTransaction false
            if (actual.memo.text != title) {
                check(db.memoDao().editExactMemo(expected.id, expected.updatedAt, title, expected.assignedTime, now) == 1)
            }
            retire(lease, setOf(expected.id))
            true
        }

    /** Run inside restore: matching numbers, even byte-identical, never re-enable a notification. */
    suspend fun retireRestored(memoIds: Set<Long> = emptySet(), sourceIds: Set<Long> = emptySet()) {
        if (memoIds.isEmpty() && sourceIds.isEmpty()) return
        val epoch = db.storedContentGenerationDao().generation() ?: 0L
        db.agentDao().recentJobsWithReview(firstActiveId(), "\"$KEY\":").forEach { job ->
            val lease = decode(job, epoch) ?: return@forEach
            val affected = lease.grants.filter { (memo, grant) ->
                memo in memoIds || grant.sources.any(sourceIds::contains)
            }.keys
            if (affected.isNotEmpty()) retire(lease, affected)
        }
    }

    private suspend fun firstActiveId() =
        ((db.agentDao().latestAutoMemoReviewJobId() ?: 0L) - RANGE + 1L).coerceAtLeast(1L)

    private suspend fun load(ticket: String): Lease? {
        val id = keyOf(ticket) ?: return null
        if (id < firstActiveId()) return null
        val job = db.agentDao().jobById(id)?.takeIf { it.state == "DONE" } ?: return null
        return decode(job, db.storedContentGenerationDao().generation() ?: 0L)
            ?.takeIf { it.review.getString("ticket") == ticket }
    }

    private fun decode(job: AutoMemoJobEntity, epoch: Long): Lease? {
        val raw = job.resultJson ?: return null
        return runCatching {
            val body = JSONObject(raw)
            val review = body.getJSONObject(KEY)
            if (review.getInt("version") != 1 || review.getLong("generation") != epoch ||
                keyOf(review.getString("ticket")) != job.id) return null
            val grantsJson = review.getJSONObject("grants")
            if (grantsJson.length() !in 1..MAX_ITEMS) return null
            val grants = grantsJson.keys().asSequence().associate { key ->
                val id = key.toLong().also { require(it > 0 && it.toString() == key) }
                val item = grantsJson.getJSONObject(key)
                val proof = item.getString("proof").also { require(digest.matches(it)) }
                val sources = item.getJSONArray("sources")
                require(sources.length() in 1..MAX_SOURCES_PER_ITEM)
                val refs = (0 until sources.length()).map { sources.getLong(it).also { n -> require(n > 0) } }.toSet()
                require(refs.size == sources.length())
                id to Grant(proof, refs)
            }
            Lease(job, raw, body, review, grants)
        }.getOrNull()
    }

    private suspend fun retire(lease: Lease, ids: Set<Long>) {
        val grants = lease.review.getJSONObject("grants")
        ids.forEach { grants.remove(it.toString()) }
        if (grants.length() == 0) lease.json.remove(KEY)
        check(db.agentDao().updateReviewReceipt(lease.job.id, lease.raw, lease.json.toString()) == 1)
    }

    private suspend fun lookup(ids: List<Long>): List<Item> {
        if (ids.isEmpty()) return emptyList()
        val proofByMemo = grants(ids)
        return db.memoDao().pendingAutoMemoReview(ids).mapNotNull { row ->
            proofByMemo[row.id]?.let { Item(row, it.proof, it.sources) }
        }
    }

    private suspend fun grants(
        ids: List<Long>, cache: MutableMap<Long, CachedGrant>? = null,
    ): Map<Long, Grant> {
        if (ids.isEmpty()) {
            cache?.clear()
            return emptyMap()
        }
        val result = mutableMapOf<Long, Grant>()
        val seen = if (cache == null) null else hashSetOf<Long>()
        for (chunk in ids.chunked(LOOKUP_BATCH)) {
            val groups = db.memoDao().autoMemoReviewSources(chunk).groupBy { it.memoId }
            for ((id, rows) in groups) {
                seen?.add(id)
                val previous = cache?.get(id)
                val proof = if (previous?.inputs == rows) previous.grant else {
                    identify(rows).also { cache?.put(id, CachedGrant(rows, it)) }
                }
                if (proof != null) result[id] = proof
            }
        }
        if (seen != null) cache?.keys?.retainAll(seen)
        return result
    }

    private fun identify(live: List<AutoMemoReviewSource>): Grant? {
        if (live.size !in 1..MAX_SOURCES_PER_ITEM || live.any {
                it.recalled != 0L || it.appSource == null || it.peerId == null ||
                    it.dedupKey.isNullOrBlank() || it.captureSource == null || it.sentAt == null
            }) return null
        val first = live.first()
        val identity = JSONArray().put(first.memoId).put(first.memoCreatedAt)
        live.forEach { identity.put(JSONArray().put(it.messageId).put(it.appSource).put(it.peerId)
            .put(it.dedupKey).put(it.captureSource).put(it.sentAt)) }
        return Grant(DedupKeys.sha256Hex(listOf(identity.toString())), live.mapTo(linkedSetOf()) { it.messageId })
    }
}
