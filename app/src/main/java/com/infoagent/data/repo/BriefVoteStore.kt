package com.infoagent.data.repo

import androidx.room.withTransaction
import com.infoagent.agent.SafeParser
import com.infoagent.data.db.BriefFeedbackEntity
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.util.DedupKeys

/** The vote is a local event, never permission for a model-supplied fact ID to mutate memory. */
internal object BriefVoteStore {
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
        val identity = "brief-vote-v1:" + DedupKeys.contentHash(
            "${recommendation.text.length}:${recommendation.text}${recommendation.reason.orEmpty()}",
        )
        val dao = db.agentDao()
        val prior = dao.firstRecommendationVote(sliceId, index.toLong())
        if (prior != null) {
            // An older vote may already have changed memory, and its target/revision is not proven.
            // Keep it untouched; also never treat a replacement in this slot as the old suggestion.
            if (prior.reason != identity) return@withTransaction "该位置已有旧反馈，未重复记录"
            return@withTransaction if (prior.vote == 1L) "已记录：有帮助" else "已记录：不合适"
        }
        dao.insertBriefFeedback(
            BriefFeedbackEntity(
                sliceId = sliceId, section = "recommendation", itemIndex = index.toLong(),
                vote = if (up) 1L else 0L, reason = identity, ts = System.currentTimeMillis(),
            ),
        )
        if (up) "已记录：有帮助" else "已记录：不合适"
    }
}
