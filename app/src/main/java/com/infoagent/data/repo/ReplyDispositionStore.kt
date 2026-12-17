package com.infoagent.data.repo

import androidx.room.withTransaction
import com.infoagent.capture.Attention
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.ReplyDisposition
import com.infoagent.data.db.WechatMessageEntity

internal enum class ReplyChoice { REPLIED, NO_REPLY, LATER }

internal class ReplyDispositionStore(private val db: InfoAgentDatabase) {
    suspend fun choose(expected: WechatMessageEntity, choice: ReplyChoice, now: Long): ReplyDisposition? = db.withTransaction {
        val dao = db.messageDao()
        val live = dao.byIds(listOf(expected.id)).singleOrNull()?.takeIf {
            it.dedupKey == expected.dedupKey && it.appSource == expected.appSource &&
                it.source == "notification" && it.appSource in setOf("wechat", "qq")
        } ?: return@withTransaction null
        val peer = dao.conversation(live.peerId) ?: return@withTransaction null
        if (TodayAgenda.classify(listOf(live), listOf(peer), ignored = dao.ignoredPeerIds().toSet(), ambiguous = dao.ambiguousNotificationPeers().toSet())
                .none { it.kind == Attention.Kind.REPLY && !it.hiddenFromAgenda }) return@withTransaction null
        val receipt = ReplyDisposition(live.id, live.dedupKey, live.appSource, choice.name,
            java.util.UUID.randomUUID().toString(), if (choice == ReplyChoice.LATER) now + 3_600_000L else null)
        db.replyDispositionDao().write(receipt)
        receipt
    }

    suspend fun undo(receipt: ReplyDisposition): Boolean =
        db.replyDispositionDao().undo(receipt.messageId, receipt.dedupKey, receipt.appSource, receipt.operationToken) == 1
}
