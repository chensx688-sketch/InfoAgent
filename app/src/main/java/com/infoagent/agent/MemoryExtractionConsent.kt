package com.infoagent.agent

import android.content.Context
import androidx.room.withTransaction
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.MemoItemEntity
import com.infoagent.data.db.MemoryMemoApproval
import com.infoagent.data.util.DedupKeys
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID

/** A new opt-in never revives consent from a previously revoked generation. */
internal class MemoryExtractionConsent(context: Context, private val db: InfoAgentDatabase) {
    private val prefs = context.applicationContext.getSharedPreferences("memory_extraction_consent", Context.MODE_PRIVATE)
    private val approvals = db.memoryMemoApprovalDao()
    private companion object { val changes = Mutex() }

    fun current(): String? = prefs.getString("generation", null)

    suspend fun setEnabled(enabled: Boolean): Boolean = changes.withLock {
        // With no approvals, even a restart after a failed preferences write sends nothing.
        approvals.clearAll()
        val edit = prefs.edit().remove("approved")
        if (enabled) edit.putString("generation", UUID.randomUUID().toString()) else edit.remove("generation")
        withContext(Dispatchers.IO) { edit.commit() }
    }

    suspend fun permits(generation: String, row: MemoItemEntity): Boolean =
        current() == generation && fingerprint(row) == approvals.fingerprint(row.id, generation)

    fun observe(generation: String) = approvals.observe(generation)
    fun candidates(date: String) = approvals.observeCandidates(date)

    suspend fun setApproved(generation: String, row: MemoItemEntity, approved: Boolean): Boolean = changes.withLock {
        if (current() != generation) return@withLock false
        if (!approved) {
            approvals.clear(row.id)
            return@withLock true
        }
        db.withTransaction {
            val current = db.memoDao().byId(row.id) ?: return@withTransaction false
            if (fingerprint(current) != fingerprint(row) || !memoryCandidate(current) ||
                current.kind != "TEMP" || db.memoDao().sourcesOfMemo(current.id).isNotEmpty()
            ) return@withTransaction false
            approvals.insert(MemoryMemoApproval(current.id, generation, fingerprint(current)))
            true
        }
    }

    /** Linearizes storing a result with user approval changes; never holds the lock over a request. */
    suspend fun <T> withStableApproval(write: suspend () -> T): T = changes.withLock { write() }

    fun fingerprint(row: MemoItemEntity): String =
        DedupKeys.sha256Hex(listOf(row.createdAt.toString(), row.updatedAt.toString(), row.cycleDate, row.kind,
            DedupKeys.contentHash(row.text)))
}

internal fun memoryCandidate(row: MemoItemEntity): Boolean = row.origin == "MANUAL" &&
    row.sourceMsgId == null && row.sourceConv.isNullOrBlank() && row.sourceApp.isNullOrBlank() &&
    row.calendarEventId == null && row.text.isNotBlank()
