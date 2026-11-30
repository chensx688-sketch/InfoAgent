package com.infoagent.ui.messages

import com.infoagent.data.db.WechatMessageEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/**
 * 置顶 / 复制整段对话：都是「点一下就该对」的行为，靠肉眼在真机上试太慢。
 */
class MessageTranscriptTest {

    private fun msg(
        id: Long,
        ts: Long,
        content: String,
        direction: String = "IN",
        sender: String = "张三",
        msgType: String = "text",
        peerName: String = "张三",
    ) = WechatMessageEntity(
        id = id,
        peerId = "p1",
        peerName = peerName,
        sender = sender,
        direction = direction,
        msgType = msgType,
        content = content,
        ts = ts,
        firstTs = ts,
        lastTs = ts,
        dedupKey = "k$id",
    )

    private fun at(hour: Int, minute: Int = 0, dayOffset: Long = 0): Long {
        val zone = ZoneId.systemDefault()
        val date = LocalDate.now(zone).minusDays(dayOffset)
        return date.atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()
    }

    private fun today() = LocalDate.now(ZoneId.systemDefault()).toString()

    @Test
    fun `只复制当天的消息，跨天的历史不掺进来`() {
        val messages = listOf(
            msg(1, at(23, 50, dayOffset = 1), "昨天深夜的话"),
            msg(2, at(9, 0), "今天的甲"),
            msg(3, at(9, 5), "今天的乙", direction = "OUT"),
        )
        val text = MessageTranscript.dayText(messages, today(), "张三")
        assertTrue("缺今天的第一句", text.contains("今天的甲"))
        assertTrue("缺今天自己发的", text.contains("今天的乙"))
        assertFalse("把昨天的消息也复制进来了", text.contains("昨天深夜的话"))
        assertTrue("头部应带日期", text.contains(today()))
        assertTrue("头部条数应为 2", text.contains("2 条"))
    }

    @Test
    fun `自己发的标我，群里带发送者`() {
        val messages = listOf(
            msg(1, at(10, 0), "群里甲说的", sender = "甲", peerName = "项目群"),
            msg(2, at(10, 1), "我回的一句", direction = "OUT", sender = "", peerName = "项目群"),
        )
        val text = MessageTranscript.dayText(messages, today(), "项目群")
        assertTrue(text.contains("甲：群里甲说的"))
        assertTrue(text.contains("我：我回的一句"))
    }

    @Test
    fun `非文字消息给占位符，不把 image 这种类型名拷出去`() {
        val messages = listOf(msg(1, at(11, 0), "", msgType = "image"))
        val text = MessageTranscript.dayText(messages, today(), "张三")
        assertTrue(text.contains("[图片]"))
        assertFalse(text.contains("image"))
    }

    @Test
    fun `空日期或空消息返回空串，不产出半截文本`() {
        assertEquals("", MessageTranscript.dayText(emptyList(), today(), "张三"))
        val messages = listOf(msg(1, at(12, 0), "有内容"))
        assertEquals("", MessageTranscript.dayText(messages, "2000-01-01", "张三"))
    }

    @Test
    fun `超长内容会截断并标注`() {
        val long = "长".repeat(MessageTranscript.MAX_CHARS + 100)
        val messages = listOf(msg(1, at(13, 0), long))
        val text = MessageTranscript.dayText(messages, today(), "张三")
        assertTrue("应在上限附近截断", text.length <= MessageTranscript.MAX_CHARS + 40)
        assertTrue("截断要有说明", text.contains("已截断"))
    }

    @Test
    fun `置顶的会话从分组里拆出来，且不影响其余排序`() {
        val pinned = ConversationUi("p1", "置顶的", false, at(1), pinned = true)
        val recent = ConversationUi("p2", "今天的", false, at(12), pinned = false)
        val old = ConversationUi("p3", "很久以前", true, at(12, dayOffset = 9), pinned = false)

        val (pinnedRows, rest) = ConversationGrouping.splitPinned(listOf(recent, pinned, old))

        assertEquals("置顶只应有一条", 1, pinnedRows.size)
        assertEquals("置顶的会话必须留下", "p1", pinnedRows.first().peerId)
        assertEquals("其余两条不该混进置顶组", listOf("p2", "p3"), rest.map { it.peerId })
        // 置顶的那条不能出现在「更早」组里（否则点了置顶反而沉到底部）
        val groups = ConversationGrouping.group(rest)
        assertTrue(groups.none { (_, items) -> items.any { it.peerId == "p1" } })
    }
}