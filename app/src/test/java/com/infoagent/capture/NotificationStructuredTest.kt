package com.infoagent.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** EXTRA_MESSAGES 结构化解析：一条就是一条，不再按 \n 拆/去重/猜发送者 */
class NotificationStructuredTest {

    private fun raw(
        title: String,
        messages: List<RawMessage>,
        text: String? = null,
        knownGroup: Boolean = false,
        groupConversation: Boolean = false,
    ) = RawNotification(
        packageName = NotificationParser.WECHAT,
        title = title,
        text = text,
        bigText = null,
        postTime = 10_000L,
        knownGroup = knownGroup,
        messages = messages,
        isGroupConversation = groupConversation,
    )

    @Test
    fun `多行消息保持一条且使用自己的时间`() {
        val out = NotificationParser.parse(
            raw("王总", listOf(RawMessage("王总", "第一行\n第二行", 5_000L))),
        ) as ParseOutcome.Messages
        val m = out.messages.single()
        assertEquals("第一行\n第二行", m.content)
        assertEquals(5_000L, m.ts)
        assertFalse(m.isGroup)
    }

    @Test
    fun `连发三条含重复内容都保留且去重盐不同`() {
        val out = NotificationParser.parse(
            raw(
                "王总",
                listOf(
                    RawMessage("王总", "好的", 1_000L),
                    RawMessage("王总", "好的", 2_000L),
                    RawMessage("王总", "收到", 3_000L),
                ),
            ),
        ) as ParseOutcome.Messages
        assertEquals(3, out.messages.size)
        assertEquals(listOf("好的", "好的", "收到"), out.messages.map { it.content })
        assertEquals(3, out.messages.map { it.dedupSalt }.distinct().size)
        assertEquals(listOf(1_000L, 2_000L, 3_000L), out.messages.map { it.ts })
    }

    @Test
    fun `群会话按系统信号判定并保留发送者`() {
        val out = NotificationParser.parse(
            raw(
                "项目群",
                listOf(RawMessage("张三", "明天交", 1_000L)),
                groupConversation = true,
            ),
        ) as ParseOutcome.Messages
        val m = out.messages.single()
        assertTrue(m.isGroup)
        assertEquals("张三", m.sender)
    }

    @Test
    fun `单聊资料名与备注名不同不判成群`() {
        val out = NotificationParser.parse(
            raw("王总", listOf(RawMessage("张三", "明天见", 1_000L))),
        ) as ParseOutcome.Messages
        val m = out.messages.single()
        assertFalse("单条不同名不能当群证据", m.isGroup)
        assertEquals("张三", m.sender)
    }

    @Test
    fun `群里缺发送者时用群成员占位`() {
        val out = NotificationParser.parse(
            raw(
                "项目群",
                listOf(RawMessage(null, "有人吗", 1_000L)),
                groupConversation = true,
            ),
        ) as ParseOutcome.Messages
        assertEquals("群成员", out.messages.single().sender)
    }

    @Test
    fun `折叠与撤回不进入结构化正文`() {
        val out = NotificationParser.parse(
            raw(
                "项目群",
                listOf(
                    RawMessage("张三", "3条新消息", 1_000L),
                    RawMessage("李四", "李四撤回了一条消息", 2_000L),
                ),
                groupConversation = true,
            ),
        )
        assertFalse("过滤后没有正文，应回退到占位/忽略而不是入库", out is ParseOutcome.Messages)
    }

    @Test
    fun `应用名标题不建假会话`() {
        val out = NotificationParser.parse(
            raw("微信", listOf(RawMessage("张三", "真实消息", 1_000L))),
        )
        assertEquals(ParseOutcome.Ignored, out)
    }
}