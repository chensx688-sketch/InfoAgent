package com.infoagent.data.repo

import androidx.room.withTransaction
import com.infoagent.agent.SafeParser
import com.infoagent.agent.model.Recommendation
import com.infoagent.data.db.BriefFeedbackEntity
import com.infoagent.data.db.BriefSliceEntity
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.util.DedupKeys

/** A versioned local vote; never applies a model-supplied ID to a memory record. */
internal object BriefVoteStore {
    private const val Helpful = "已记录：有帮助"
    private const val Unhelpful = "已记录：不合适"
    private const val Older = "这条建议有无法确认版本的旧反馈，原记录已保留"
    private const val V1 = "brief-vote-v1:"
    private const val V2 = "brief-vote-v2:"

    fun choice(label: String?): Boolean? = when (label) {
        Helpful -> true
        Unhelpful -> false
        else -> null
    }
    fun blocked(label: String?) = label == Older
    private fun label(up: Boolean) = if (up) Helpful else Unhelpful

    private fun legacyIdentity(rec: Recommendation) = V1 + DedupKeys.contentHash(
        "${rec.text.length}:${rec.text}${rec.reason.orEmpty()}",
    )
    private fun identity(slice: BriefSliceEntity, payload: String, index: Int) =
        V2 + DedupKeys.contentHash("${slice.id}:${slice.createdAt}:$index:$payload")

    private fun currentVote(records: List<BriefFeedbackEntity>, key: String): BriefFeedbackEntity? =
        records.firstOrNull { it.reason == key && (it.vote == 0L || it.vote == 1L) }

    private fun isDigest(text: String): Boolean =
        text.length == 64 && text.all { it in '0'..'9' || it in 'a'..'f' }

    private fun ambiguousLegacy(records: List<BriefFeedbackEntity>, key: String, oldKey: String): Boolean = records.any {
        val marker = it.reason
        when {
            // V1 never stored the full revision. Same position/text/reason and wall-clock
            // order cannot prove provenance across queued writes, regeneration, or clock changes.
            marker == oldKey -> true
            marker == null -> true
            marker.startsWith(V1) -> !isDigest(marker.removePrefix(V1))
            marker.startsWith(V2) -> !isDigest(marker.removePrefix(V2)) ||
                (marker == key && it.vote != 0L && it.vote != 1L)
            else -> true
        }
    }

    /** Null is unavailable/obsolete, not a successful read with no votes. */
    suspend fun receipts(
        db: InfoAgentDatabase, sliceId: Long, expectedPayload: String, expectedCreatedAt: Long,
    ): Map<Int, String>? = db.withTransaction {
        val slice = db.briefSliceDao().byId(sliceId) ?: return@withTransaction null
        if (slice.state != "OK" || slice.payloadJson != expectedPayload || slice.createdAt != expectedCreatedAt) {
            return@withTransaction null
        }
        val parsed = SafeParser.parseBrief(expectedPayload, slice.trigger) as? SafeParser.Result.Ok
            ?: return@withTransaction null
        val dao = db.agentDao()
        buildMap {
            parsed.value.recommendations.take(5).forEachIndexed { index, recommendation ->
                val key = identity(slice, expectedPayload, index)
                val records = dao.recommendationVotesAt(sliceId, index.toLong())
                val vote = currentVote(records, key)
                if (vote != null) put(index, label(vote.vote == 1L))
                else if (ambiguousLegacy(records, key, legacyIdentity(recommendation))) put(index, Older)
            }
        }
    }

    suspend fun record(
        db: InfoAgentDatabase, sliceId: Long, expectedPayload: String, expectedCreatedAt: Long,
        index: Int, up: Boolean, today: String,
    ): String = db.withTransaction {
        val slice = db.briefSliceDao().byId(sliceId) ?: return@withTransaction "原建议已不可用"
        val payload = slice.payloadJson ?: return@withTransaction "原建议已不可用"
        if (slice.bizDate != today || slice.state != "OK" || payload != expectedPayload ||
            slice.createdAt != expectedCreatedAt || index !in 0 until 5
        ) return@withTransaction "建议已变化或不是今天的简报，请返回后重新查看"

        val parsed = SafeParser.parseBrief(payload, slice.trigger) as? SafeParser.Result.Ok
        val recommendation = parsed?.value?.recommendations?.getOrNull(index)
            ?: return@withTransaction "没有这条建议，未记录反馈"
        val identity = identity(slice, payload, index)
        val dao = db.agentDao()
        val item = index.toLong()
        val records = dao.recommendationVotesAt(sliceId, item)
        val prior = currentVote(records, identity)
        val desired = if (up) 1L else 0L
        if (prior != null) {
            if (prior.vote != desired) {
                // Only a V2 vote tied to the exact current revision may be changed in place.
                check(dao.replaceRecommendationVote(
                    prior.id, sliceId, item, requireNotNull(prior.reason), identity, desired, System.currentTimeMillis(),
                ) == 1)
            }
        } else {
            if (ambiguousLegacy(records, identity, legacyIdentity(recommendation))) return@withTransaction Older
            dao.insertBriefFeedback(BriefFeedbackEntity(
                sliceId = sliceId, section = "recommendation", itemIndex = item, vote = desired,
                reason = identity, ts = System.currentTimeMillis(),
            ))
        }
        label(up)
    }
}
