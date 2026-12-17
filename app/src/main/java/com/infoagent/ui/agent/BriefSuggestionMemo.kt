package com.infoagent.ui.agent

import androidx.room.withTransaction
import com.infoagent.agent.SafeParser
import com.infoagent.data.db.BriefFollowupHistory
import com.infoagent.data.db.BriefMemoLink
import com.infoagent.data.db.BriefSliceEntity
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.StoredContentEpoch
import com.infoagent.data.repo.MemoRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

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

    private val links = db.briefMemoLinkDao()

    fun observe(slice: BriefSliceEntity) = flow<Result<Map<Int, Long>>> {
        val revision = withContext(Dispatchers.Default) { BriefFollowupHistory.revision(slice) }
        emitAll(links.observe(slice.id, revision).map { rows -> Result.success(rows.associate { it.slot to it.id }) })
    }.catch { error ->
        if (error is kotlinx.coroutines.CancellationException) throw error
        emit(Result.failure(error))
    }

    suspend fun prepare(sliceId: Long, expectedPayload: String, index: Int, expectedCreatedAt: Long? = null): BriefSuggestionDraft? =
        db.withTransaction {
            val slice = db.briefSliceDao().byId(sliceId) ?: return@withTransaction null
            if (expectedCreatedAt != null && expectedCreatedAt != slice.createdAt) return@withTransaction null
            val text = canonicalText(slice, expectedPayload, index, slice.createdAt) ?: return@withTransaction null
            if (links.at(sliceId, index) != null) return@withTransaction null
            BriefSuggestionDraft(sliceId, expectedPayload, index, text, StoredContentEpoch.current(db), slice.createdAt)
        }

    suspend fun save(draft: BriefSuggestionDraft, edited: String): Long? {
        val text = edited.trim().takeIf { it.isNotEmpty() } ?: return null
        return draft.saveGate.withLock {
            db.withTransaction {
                if (StoredContentEpoch.current(db) != draft.generation) return@withTransaction null
                val slice = db.briefSliceDao().byId(draft.sliceId) ?: return@withTransaction null
                if (canonicalText(slice, draft.payload, draft.index, draft.sliceRevision) != draft.text) {
                    return@withTransaction null
                }
                val revision = BriefFollowupHistory.revision(slice)
                val prior = links.at(draft.sliceId, draft.index)
                // A second editor may have opened before the first committed. Never
                // overwrite its work or report a different edit as successfully saved.
                if (prior != null) return@withTransaction prior.memoId.takeIf {
                    prior.revision == revision && (draft.savedMemoId == it ||
                        (draft.savedMemoId == null && db.memoDao().byId(it)?.text == text))
                }
                if (draft.savedMemoId != null) return@withTransaction null
                val memoId = memos.add("TEMP", text, aiOriginProof = com.infoagent.data.db.MemoAiOrigin.BRIEF)
                links.insert(BriefMemoLink(sliceId = slice.id, revision = revision, slot = draft.index, memoId = memoId))
                memoId
            }.also { if (it != null) draft.savedMemoId = it }
        }
    }

    private fun canonicalText(slice: BriefSliceEntity, expectedPayload: String, index: Int, revision: Long): String? {
        if (slice.state != "OK" || slice.payloadJson != expectedPayload || slice.createdAt != revision) return null
        val parsed = SafeParser.parseBrief(expectedPayload, slice.trigger) as? SafeParser.Result.Ok
        return parsed?.value?.recommendations?.getOrNull(index)?.text?.takeIf { it.isNotBlank() }
    }
}
