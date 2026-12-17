package com.infoagent.ui.agent

import androidx.room.withTransaction
import com.infoagent.agent.SafeParser
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.StoredContentEpoch
import com.infoagent.data.repo.MemoRepository
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class BriefSuggestionDraft internal constructor(
    val sliceId: Long,
    val payload: String,
    val index: Int,
    val text: String,
    internal val generation: Long,
    internal val sliceRevision: Long,
) {
    // Guard the in-memory receipt across the full transaction commit.
    internal val saveGate = Mutex()
    internal var savedMemoId: Long? = null
}

internal class BriefSuggestionMemo(private val db: InfoAgentDatabase) {
    private val memos = MemoRepository(db)

    suspend fun prepare(sliceId: Long, expectedPayload: String, index: Int, expectedCreatedAt: Long? = null): BriefSuggestionDraft? =
        db.withTransaction {
            val slice = db.briefSliceDao().byId(sliceId) ?: return@withTransaction null
            if (expectedCreatedAt != null && expectedCreatedAt != slice.createdAt) return@withTransaction null
            val text = canonicalText(sliceId, expectedPayload, index, slice.createdAt) ?: return@withTransaction null
            BriefSuggestionDraft(sliceId, expectedPayload, index, text, StoredContentEpoch.current(db), slice.createdAt)
        }

    suspend fun save(draft: BriefSuggestionDraft, edited: String): Long? {
        val text = edited.trim().takeIf { it.isNotEmpty() } ?: return null
        return draft.saveGate.withLock {
            db.withTransaction {
                if (StoredContentEpoch.current(db) != draft.generation) return@withTransaction null
                draft.savedMemoId?.let { return@withTransaction it.takeIf { id -> db.memoDao().byId(id) != null } }
                if (canonicalText(draft.sliceId, draft.payload, draft.index, draft.sliceRevision) != draft.text) {
                    return@withTransaction null
                }
                memos.add("TEMP", text)
            }.also { if (it != null) draft.savedMemoId = it }
        }
    }

    private suspend fun canonicalText(sliceId: Long, expectedPayload: String, index: Int, revision: Long): String? {
        val slice = db.briefSliceDao().byId(sliceId) ?: return null
        if (slice.state != "OK" || slice.payloadJson != expectedPayload || slice.createdAt != revision) return null
        val parsed = SafeParser.parseBrief(expectedPayload, slice.trigger) as? SafeParser.Result.Ok
        return parsed?.value?.recommendations?.getOrNull(index)?.text?.takeIf { it.isNotBlank() }
    }
}
