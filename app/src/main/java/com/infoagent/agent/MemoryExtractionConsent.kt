package com.infoagent.agent

import android.content.Context
import androidx.room.withTransaction
import com.infoagent.data.db.AiConversationPrivacy.WirePermit
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.MemoAiOrigin
import com.infoagent.data.db.MemoItemEntity
import com.infoagent.data.db.MemoryMemoApproval
import com.infoagent.data.util.DayBoundary
import com.infoagent.data.util.DedupKeys
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.UUID
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap

/** A new opt-in never revives consent from a previously revoked generation. */
internal class MemoryExtractionConsent(
    context: Context,
    private val db: InfoAgentDatabase,
    private val dateProvider: () -> String = { DayBoundary.today() },
) {
    private val prefs = context.applicationContext.getSharedPreferences("memory_extraction_consent", Context.MODE_PRIVATE)
    private val approvals = db.memoryMemoApprovalDao()
    private companion object {
        val changes = Mutex()
        val active = WeakHashMap<InfoAgentDatabase, ConcurrentHashMap<WirePermit, Set<Long>>>()
    }
    private val pending = synchronized(active) { active.getOrPut(db) { ConcurrentHashMap() } }

    fun current(): String? = prefs.getString("generation", null)

    suspend fun setEnabled(enabled: Boolean): Boolean = changes.withLock {
        // Invalidate already admitted requests before saving the new authorization state.
        synchronized(active) { active.values.toList() }.forEach { calls ->
            calls.keys.forEach { it.revoke(MemoryWireRevoked()) }
        }
        // With no approvals, even a restart after a failed preferences write sends nothing.
        approvals.clearAll()
        val edit = prefs.edit().remove("approved")
        if (enabled) edit.putString("generation", UUID.randomUUID().toString()) else edit.remove("generation")
        withContext(Dispatchers.IO) { edit.commit() }
    }

    suspend fun permits(generation: String, row: MemoItemEntity): Boolean =
        current() == generation && memoryCandidate(row, dateProvider()) &&
            fingerprint(row) == approvals.fingerprint(row.id, generation)

    fun observe(generation: String) = approvals.observe(generation)
    fun candidates(date: String) = approvals.observeCandidates(date)

    suspend fun setApproved(generation: String, row: MemoItemEntity, approved: Boolean): Boolean = changes.withLock {
        if (current() != generation) return@withLock false
        if (!approved) {
            pending.forEach { (permit, ids) -> if (row.id in ids) permit.revoke(MemoryWireRevoked()) }
            approvals.clear(row.id)
            return@withLock true
        }
        db.withTransaction {
            val current = db.memoDao().byId(row.id) ?: return@withTransaction false
            if (fingerprint(current) != fingerprint(row) || !memoryCandidate(current, dateProvider()) ||
                db.memoDao().sourcesOfMemo(current.id).isNotEmpty()
            ) return@withTransaction false
            approvals.insert(MemoryMemoApproval(current.id, generation, fingerprint(current)))
            true
        }
    }

    /** Track only the exact approved memo IDs before the call can enter OkHttp's queue. */
    suspend fun enroll(generation: String, rows: List<MemoItemEntity>, permit: WirePermit, go: suspend () -> Unit) =
        changes.withLock {
            if (rows.isEmpty() || !rows.all { permits(generation, it) }) throw MemoryWireRevoked()
            pending[permit] = rows.mapTo(hashSetOf()) { it.id }
            permit.onRelease { pending.remove(permit) }
            try { go() } catch (e: Throwable) {
                permit.release()
                throw e
            }
        }

    /** Linearizes storing a result with user approval changes; never holds the lock over a request. */
    suspend fun <T> withStableApproval(write: suspend () -> T): T = changes.withLock { write() }

    fun fingerprint(row: MemoItemEntity): String =
        DedupKeys.sha256Hex(listOf(row.createdAt.toString(), row.updatedAt.toString(), row.cycleDate, row.kind,
            DedupKeys.contentHash(row.text)))
}

internal class MemoryWireRevoked : IOException("记忆素材授权已变化，本次没有继续发送")

/** Nightly consent is for today's provably handwritten temporary memo, never derived or restored text. */
internal fun memoryCandidate(row: MemoItemEntity, date: String): Boolean =
    row.aiOriginProof == MemoAiOrigin.USER && row.cycleDate == date && row.kind == "TEMP" &&
        row.origin == "MANUAL" && row.sourceMsgId == null && row.sourceConv.isNullOrBlank() &&
        row.sourceApp.isNullOrBlank() && row.calendarEventId == null && row.text.isNotBlank()
