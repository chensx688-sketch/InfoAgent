package com.infoagent.data.repo

import androidx.room.withTransaction
import com.infoagent.agent.SafeParser
import com.infoagent.data.db.BriefFeedbackEntity
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.util.DedupKeys

/** The vote is a local event, never permission for a model-supplied fact ID to mutate memory. */
internal object BriefVoteStore {
    private const val Helpful = "已记录：有帮助"
    private const val Unhelpful = "已记录：不合适"
    private const val Older = "该位置有旧反馈，不能作为这条建议的反馈"

    internal fun isSettled(label: String?): Boolean = label == Helpful || label == Unhelpful || label == Older

    private fun identity(recommendation: com.infoagent.agent.model.Recommendation) =
        "brief-vote-v1:" + DedupKeys.contentHash(
            "${recommendation.text.length}:${recommendation.text}${recommendation.reason.orEmpty()}",
        )

    private fun display(vote: BriefFeedbackEntity, identity: String): String = when {
        vote.reason != identity || (vote.vote != 0L && vote.vote != 1L) -> Older
        vote.vote == 1L -> Helpful
        else -> Unhelpful
    }

    /** Re-opening an exact slice restores evidence without writing a new vote. */
    suspend fun receipts(db: InfoAgentDatabase, sliceId: Long, expectedPayload: String): Map<Int, String> =
        db.withTransaction {
            val slice = db.briefSliceDao().byId(sliceId) ?: return@withTransaction emptyMap()
            if (slice.state != "OK" || slice.payloadJson != expectedPayload) return@withTransaction emptyMap()
            val parsed = SafeParser.parseBrief(expectedPayload, slice.trigger) as? SafeParser.Result.Ok
                ?: return@withTransaction emptyMap()
            val dao = db.agentDao()
            buildMap {
                parsed.value.recommendations.take(5).forEachIndexed { index, recommendation ->
                    dao.firstRecommendationVote(sliceId, index.toLong())?.let { vote ->
                        put(index, display(vote, identity(recommendation)))
                    }
                }
            }
        }

    suspend fun record(
        db: InfoAgentDatabase,
        sliceId: Long,
        expectedPayload: String,
        index: Int,
        up: Boolean,
        today: String,
    ): String = db.withTransaction {
        val slice = db.briefSliceDao().byId(sliceId) ?: return@withTransaction "原建议已不可用"
        val payload = slice.payloadJson ?: return@withTransaction "原建议已不可用"
        if (slice.bizDate != today || slice.state != "OK" || payload != expectedPayload || index !in 0 until 5) {
            return@withTransaction "建议已变化或不是今天的简报，请返回后重新查看"
        }
        val parsed = SafeParser.parseBrief(payload, slice.trigger) as? SafeParser.Result.Ok
        val recommendation = parsed?.value?.recommendations?.getOrNull(index)
            ?: return@withTransaction "没有这条建议，未记录反馈"
        val identity = identity(recommendation)
        val dao = db.agentDao()
        val prior = dao.firstRecommendationVote(sliceId, index.toLong())
        if (prior != null) return@withTransaction display(prior, identity)
        dao.insertBriefFeedback(
            BriefFeedbackEntity(
                sliceId = sliceId, section = "recommendation", itemIndex = index.toLong(),
                vote = if (up) 1L else 0L, reason = identity, ts = System.currentTimeMillis(),
            ),
        )
        if (up) Helpful else Unhelpful
    }
}
