package com.infoagent.capture

import com.infoagent.data.db.*
import com.infoagent.data.repo.TodayAgenda
import org.junit.Assert.*
import org.junit.Test

class AttentionTest {
    private fun row(id: Long, text: String) = WechatMessageEntity(
        id = id, peerId = "p", direction = "IN", msgType = "text", content = text,
        ts = id, firstTs = id, lastTs = id, dedupKey = id.toString(),
    )

    @Test fun skipChatterAndAds() {
        listOf("好", "收到！", "谢谢", "哈哈哈", "在吗？", "扫码领券", "[图片]").forEach {
            assertFalse(it, Attention.canSummarize(row(1, it)))
        }
        assertFalse(Attention.canSummarize(row(1, "几点到？").copy(archived = 1)))
        assertFalse(Attention.canSummarize(row(1, "几点到？").copy(recalled = 1)))
        assertTrue(Attention.canSummarize(row(1, "收到，实训改到明天")))
        assertTrue(Attention.canSummarize(row(2, "招聘面试时间改到10点")))
    }

    @Test fun groupQuestionIsNotPersonal() {
        val msg = row(1, "明天几点到？")
        assertEquals(Attention.Kind.REPLY, Attention.classify(msg))
        assertEquals(Attention.Kind.IMPORTANT, Attention.classify(msg, group = true))
        assertEquals(Attention.Kind.NORMAL, Attention.classify(row(2, "你来吗？"), group = true))
        assertEquals(Attention.Kind.NORMAL, TodayAgenda.classify(listOf(row(3, "资料已整理")),
            emptyList(), setOf("p")).single().kind)
        assertTrue(TodayAgenda.classify(listOf(msg), listOf(ConversationEntity("p", muted = 1))).isEmpty())
    }

    @Test fun rankAndRemoveDuplicateMemoSource() {
        val rows = TodayAgenda.classify(listOf(row(1, "请确认实训时间"),
            row(2, "@所有人 明天实训课停课").copy(peerId = "class"),
            row(3, "@所有人 今晚截止，请提交实训报告").copy(peerId = "class"), row(4, "好的")),
            listOf(ConversationEntity("p"), ConversationEntity("class", isGroup = 1)))
        assertEquals(Attention.Kind.IMPORTANT, rows[2].kind)
        val due = MemoItemEntity(id = 1, kind = "TEMP", text = "上交", sortOrder = 0, cycleDate = "2026-12-15",
            assignedTime = 1000, createdAt = 0, updatedAt = 0, sourceMsgId = 3)
        assertTrue(TodayAgenda.rank(rows.takeLast(2), listOf(due.copy(done = 1)), 500).isEmpty())
        val later = due.copy(id = 2, assignedTime = 7200000, sourceMsgId = null)
        assertEquals(listOf("memo-1", "msg-1", "memo-2", "msg-2"),
            TodayAgenda.rank(rows, listOf(later, due), 500).map { it.key })
    }

    @Test fun ignoredConversationStaysInReceiptsButDoesNotBecomeAnAction() {
        val msg = row(1, "确认一下几点到？").copy(flagged = 1)
        val rows = TodayAgenda.classify(
            listOf(msg), listOf(ConversationEntity("p", priority = 1)),
            focus = setOf("p"), ignored = setOf("p"),
        )
        assertEquals(msg, rows.single().message)
        assertTrue(rows.single().hiddenFromAgenda)
        assertTrue(TodayAgenda.rank(rows, emptyList(), 500).isEmpty())
        val task = MemoItemEntity(id = 5, kind = "TEMP", text = "我自己添加", sortOrder = 0,
            cycleDate = "2026-12-15", createdAt = 0, updatedAt = 0, sourceMsgId = msg.id)
        assertEquals(listOf("memo-5"), TodayAgenda.rank(rows, listOf(task), 500).map { it.key })
    }

    @Test fun historyRotationPreservesIdentityAndAnnouncement() {
        val message = RawMessage("老师", "群公告 明天停课", 456)
        fun parse(vararg msgs: RawMessage) = (NotificationParser.parse(RawNotification(
            NotificationParser.WECHAT, "班级", null, null, postTime = 789,
            messages = msgs.toList(), isGroupConversation = true,
        )) as ParseOutcome.Messages).messages
        val first = parse(RawMessage("同学", "好", 123), message).last()
        assertEquals(first.dedupSalt, parse(message).single().dedupSalt)
        assertEquals(message.text, first.content)
    }
}
