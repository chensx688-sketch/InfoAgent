package com.infoagent.data.repo

import com.infoagent.capture.Attention
import com.infoagent.data.db.ConversationEntity
import com.infoagent.data.db.MemoItemEntity
import com.infoagent.data.db.WechatMessageEntity

data class Receipt(
    val message: WechatMessageEntity,
    val kind: Attention.Kind,
    val hiddenFromAgenda: Boolean = false,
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
    ): List<Receipt> {
        val peers = conversations.associateBy { it.peerId }
        return messages.mapNotNull { msg ->
            val peer = peers[msg.peerId]
            if (peer?.muted == 1L) return@mapNotNull null
            val hidden = msg.peerId in ignored
            Receipt(
                msg, Attention.classify(msg, peer?.isGroup == 1L, !hidden && (msg.peerId in focus || peer?.priority == 1L)),
                hiddenFromAgenda = hidden,
            )
        }
    }

    fun rank(receipts: List<Receipt>, memos: List<MemoItemEntity>, now: Long): List<AgendaItem> {
        val tasks = memos.filter { it.done == 0L }
        val represented = memos.mapNotNull { it.sourceMsgId }.toSet()
        val notes = receipts.filter { receipt ->
            !receipt.hiddenFromAgenda && receipt.message.id !in represented &&
                receipt.kind in setOf(Attention.Kind.REPLY, Attention.Kind.IMPORTANT)
        }.map { AgendaItem.Note(it) }
        return (tasks.map { AgendaItem.Task(it, now) } + notes)
            .sortedWith(compareBy<AgendaItem> { it.order }.thenBy { it.time })
    }
}
