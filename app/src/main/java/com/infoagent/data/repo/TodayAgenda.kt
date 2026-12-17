package com.infoagent.data.repo

import com.infoagent.capture.Attention
import com.infoagent.capture.NotificationRelevance
import com.infoagent.data.db.ConversationEntity
import com.infoagent.data.db.MemoItemEntity
import com.infoagent.data.db.WechatMessageEntity

data class Receipt(
    val message: WechatMessageEntity,
    val kind: Attention.Kind,
    val hiddenFromAgenda: Boolean = false,
    val focused: Boolean = false,
)

sealed class AgendaItem(val key: String, val order: Int, val time: Long) {
    class Task(val memo: MemoItemEntity, now: Long) : AgendaItem(
        "memo-" + memo.id,
        when {
            memo.assignedTime == null -> 4
            memo.assignedTime <= now + 3_600_000L -> 0
            else -> 2
        },
        memo.assignedTime ?: Long.MAX_VALUE,
    )

    class Note(val receipt: Receipt) : AgendaItem(
        "msg-" + receipt.message.id, if (receipt.kind == Attention.Kind.REPLY) 1 else 3, -receipt.message.ts,
    )
}

object TodayAgenda {
    fun classify(
        messages: List<WechatMessageEntity>,
        conversations: List<ConversationEntity>,
        focus: Set<String> = emptySet(),
        ignored: Set<String> = emptySet(),
        ambiguous: Set<String> = emptySet(),
    ): List<Receipt> {
        val peers = conversations.associateBy { it.peerId }
        return messages.mapNotNull { msg ->
            val peer = peers[msg.peerId]
            if (peer?.muted == 1L) return@mapNotNull null
            val hidden = msg.peerId in ignored
            val shared = msg.peerId in ambiguous
            val group = shared || peer?.isGroup != 0L
            // Legacy descriptions retain their local log labels, not their authority to surface.
            val historyKind = Attention.classify(msg, group = group)
            val kind = when {
                historyKind == Attention.Kind.INACTIVE || historyKind == Attention.Kind.HIDDEN -> historyKind
                else -> {
                    val relevance = if (shared) NotificationRelevance.Kind.LOCAL_ONLY else NotificationRelevance.evaluate(msg, group)
                    when {
                        // A mark is independent of a reply requirement, not an acknowledgement.
                        relevance == NotificationRelevance.Kind.DIRECT_ASK -> Attention.Kind.REPLY
                        (msg.flagged and 1L) != 0L ||
                            relevance == NotificationRelevance.Kind.DIRECT_UPDATE ||
                            relevance == NotificationRelevance.Kind.GROUP_NOTICE -> Attention.Kind.IMPORTANT
                        historyKind == Attention.Kind.AD || historyKind == Attention.Kind.QUIET -> historyKind
                        else -> Attention.Kind.NORMAL
                    }
                }
            }
            Receipt(msg, kind, hiddenFromAgenda = hidden,
                focused = !hidden && !shared && (msg.peerId in focus || peer?.priority == 1L))
        }
    }

    fun rank(receipts: List<Receipt>, memos: List<MemoItemEntity>, now: Long,
        dispositions: List<com.infoagent.data.db.ReplyDisposition> = emptyList()): List<AgendaItem> {
        val replyById = dispositions.associateBy { it.messageId }
        val tasks = memos.filter { it.done == 0L }
        val represented = memos.mapNotNull { it.sourceMsgId }.toSet()
        val notes = receipts.filter { receipt ->
            !receipt.hiddenFromAgenda && receipt.message.id !in represented &&
                !(receipt.kind == Attention.Kind.REPLY && replyById[receipt.message.id]?.hides(receipt.message, now) == true) &&
                receipt.kind in setOf(Attention.Kind.REPLY, Attention.Kind.IMPORTANT)
        }.map { AgendaItem.Note(it) }
        return (tasks.map { AgendaItem.Task(it, now) } + notes)
            .sortedWith(compareBy<AgendaItem> { it.order }
                .thenByDescending { it is AgendaItem.Note && it.receipt.focused }
                .thenBy { it.time })
    }
}
