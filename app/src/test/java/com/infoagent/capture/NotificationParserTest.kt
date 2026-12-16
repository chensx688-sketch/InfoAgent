package com.infoagent.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationParserTest {

    private fun wechat(title: String?, text: String?, big: String? = null, ts: Long = 1000L, group: Boolean = false) =
        RawNotification(NotificationParser.WECHAT, title, text, big, "tag", "msg", ts, knownGroup = group)

    @Test
    fun `单聊消息解析`() {
        val out = NotificationParser.parse(wechat("王总", "明天下午三点开会"))
        assertTrue(out is ParseOutcome.Messages)
        val m = (out as ParseOutcome.Messages).messages.single()
        assertEquals("王总", m.peerName)
        assertEquals("明天下午三点开会", m.content)
        assertEquals("text", m.msgType)
        assertEquals(false, m.isGroup)
        assertEquals("wechat", m.appSource)
    }

    @Test
    fun `群聊发送者前缀解析`() {
        val out = NotificationParser.parse(wechat("产品交流群", "产品交流群: 李四: 周五前交周报", group = true))
        val m = (out as ParseOutcome.Messages).messages.single()
        assertEquals("产品交流群", m.peerName)
        assertEquals("李四", m.sender)
        assertEquals("周五前交周报", m.content)
        assertTrue(m.isGroup)
    }

    @Test
    fun `多行 bigText 逐行拆解`() {
        val out = NotificationParser.parse(wechat("产品交流群", null, "[2条]李四: 文档放群文件了\n[2条]王五: 收到", group = true))
        val msgs = (out as ParseOutcome.Messages).messages
        assertEquals(2, msgs.size)
        assertEquals("李四", msgs[0].sender)
        assertEquals("王五", msgs[1].sender)
    }

    @Test
    fun `计数前缀视为群聊证据并拆出发送者`() {
        val m = (NotificationParser.parse(wechat("yt弟存步[狗]定", "[18条]钅: [表情]: 其实我现在 skz 吸经济不多")) as ParseOutcome.Messages)
            .messages.single()
        assertTrue("带 [N条] 的通知应判成群", m.isGroup)
        assertEquals("钅", m.sender)
        assertFalse("[N条] 前缀不应留在正文", m.content.contains("[18条]"))
    }

    @Test
    fun `群消息没有发送者前缀时不把群名当人`() {
        val m = (NotificationParser.parse(wechat("群A", "[68条]存步名刀定")) as ParseOutcome.Messages)
            .messages.single()
        assertTrue(m.isGroup)
        assertEquals("群成员", m.sender)
        assertEquals("存步名刀定", m.content)
    }

    @Test
    fun `图文混排按包含匹配识别类型`() {
        val m = (NotificationParser.parse(wechat("王总", "[图片]晚上一起吃饭？")) as ParseOutcome.Messages)
            .messages.single()
        assertEquals("image", m.msgType)
        assertEquals("[图片]晚上一起吃饭？", m.content)
    }

    @Test
    fun `折叠通知生成占位`() {
        val out = NotificationParser.parse(wechat("产品交流群", "10条新消息"))
        assertTrue(out is ParseOutcome.Folded)
        assertEquals(10, (out as ParseOutcome.Folded).count)
    }

    @Test
    fun `撤回通知进入 Withdraw 候选`() {
        val out = NotificationParser.parse(wechat("产品交流群", "李四撤回了一条消息"))
        assertTrue(out is ParseOutcome.Withdraw)
        assertEquals("李四", (out as ParseOutcome.Withdraw).sender)
    }

    @Test
    fun `媒体占位符映射类型`() {
        val out = NotificationParser.parse(wechat("王总", "[图片]"))
        val m = (out as ParseOutcome.Messages).messages.single()
        assertEquals("image", m.msgType)
        assertEquals("[图片]", m.content)
    }

    @Test
    fun `系统与空正文忽略`() {
        assertTrue(NotificationParser.parse(wechat("产品交流群", "你已成为新管理员")) is ParseOutcome.Ignored)
        assertTrue(NotificationParser.parse(wechat("王总", "")) is ParseOutcome.Folded)
        assertTrue(NotificationParser.parse(wechat(null, "x")) is ParseOutcome.Ignored)
    }

    @Test
    fun `非支持应用忽略`() {
        assertTrue(NotificationParser.parse(RawNotification("com.other", "a", "b", null, null, null, 1L)) is ParseOutcome.Ignored)
    }

    @Test
    fun `QQ 群@保留原文并标注来源`() {
        val out = NotificationParser.parse(
            RawNotification(
                NotificationParser.QQ, "产品交流群", "李四: @全体成员 周五下班前交周报", null, null, "msg", 1000L,
                knownGroup = true,
            ),
        )
        val m = (out as ParseOutcome.Messages).messages.single()
        assertEquals("qq", m.appSource)
        assertTrue(m.content.contains("@全体成员"))
    }
    @Test
    fun `QQ confirmed group preserves nicknames and reply text within explicit envelopes`() {
        val raw = RawNotification(NotificationParser.QQ, "项目群", null,
            "项目群: 小李: [回复王五]: 时间：三点\n项目群: 小李: 第二条\n项目群: 王五: 收到",
            postTime = 1000L, explicitGroupConversation = true)
        val rows = (NotificationParser.parse(raw) as ParseOutcome.Messages).messages
        assertEquals(listOf("小李", "小李", "王五"), rows.map { it.sender })
        assertEquals(listOf("[回复王五]: 时间：三点", "第二条", "收到"), rows.map { it.content })
    }

    @Test
    fun `group preview without a publisher envelope keeps colons quotes and newlines as one unknown message`() {
        val body = "地点：西楼\n[回复小李]: 别急\n引用：小王: 不必回复"
        val rows = (NotificationParser.parse(wechat("项目群", body, group = true)) as ParseOutcome.Messages).messages
        assertEquals("群成员", rows.single().sender)
        assertEquals(body, rows.single().content)
    }

    @Test
    fun `explicit platform direct conversation overrides stale group history and legacy count`() {
        val raw = wechat("备注名", "[2条]李四: 地址：西楼", group = true)
            .copy(explicitGroupConversation = false)
        val text = (NotificationParser.parse(raw) as ParseOutcome.Messages).messages.single()
        assertFalse(text.isGroup)
        assertEquals("备注名", text.sender)
        assertEquals("[2条]李四: 地址：西楼", text.content)

        val structured = raw.copy(messages = listOf(RawMessage("资料名", "原文：不拆", 123L),
            RawMessage("旧资料名", "第二条", 456L)))
        val rows = (NotificationParser.parse(structured) as ParseOutcome.Messages).messages
        assertTrue(rows.none { it.isGroup })
        assertEquals(listOf("资料名", "旧资料名"), rows.map { it.sender })
        assertEquals(listOf(123L, 456L), rows.map { it.ts })
    }

    @Test
    fun `filtered structured sender is not resurrected from preview`() {
        val raw = wechat("李四", "我刚回复过了").copy(
            messages = listOf(RawMessage(null, "我刚回复过了", 123L, isSelf = true)))
        assertEquals(ParseOutcome.Ignored, NotificationParser.parse(raw))
    }

    @Test
    fun `unproven addressed preview is unknown but ordinary direct text remains direct`() {
        val ambiguous = "小李：麻烦你今晚确认报告"
        val a = (NotificationParser.parse(wechat("项目群", ambiguous)) as ParseOutcome.Messages).messages.single()
        assertEquals("群成员", a.sender)
        assertEquals(ambiguous, a.content)
        assertFalse(a.isGroup)

        for (body in listOf("时间：明天九点", "https://example.com", "12:30前到", "今晚见")) {
            val row = (NotificationParser.parse(wechat("联系人", body)) as ParseOutcome.Messages).messages.single()
            assertEquals("联系人", row.sender)
            assertEquals(body, row.content)
            assertFalse(row.isGroup)
        }
    }

    @Test
    fun `structured missing sender with uncertain conversation stays unknown`() {
        val raw = RawNotification(NotificationParser.QQ, "收藏夹", null, null, postTime = 1000L,
            messages = listOf(RawMessage(null, "今晚见", 22L)))
        val row = (NotificationParser.parse(raw) as ParseOutcome.Messages).messages.single()
        assertEquals("群成员", row.sender)
        assertFalse(row.isGroup)
        val direct = (NotificationParser.parse(raw.copy(explicitGroupConversation = false))
            as ParseOutcome.Messages).messages.single()
        assertEquals("收藏夹", direct.sender)
    }
}
