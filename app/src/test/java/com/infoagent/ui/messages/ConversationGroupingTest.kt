package com.infoagent.ui.messages

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 会话列表分组/预览的纯函数守门。
 *
 * 重点防两类回归：
 * ① 「昨天夜里 23:50」被算成今天 —— 用滚动 24 小时窗口就会这样，必须按自然日；
 * ② 图片/语音这类没文字的消息显示成空白 —— 用户会以为消息丢了。
 */
class ConversationGroupingTest {

    private val zone = java.time.ZoneId.of("Asia/Shanghai")
    private val today = "2026-11-29"

    private fun ts(day: String, hour: Int, minute: Int): Long =
        java.time.LocalDateTime.of(
            java.time.LocalDate.parse(day),
            java.time.LocalTime.of(hour, minute),
        ).atZone(zone).toInstant().toEpochMilli()

    @Test
    fun `昨天深夜属于昨天而不是今天`() {
        val day = ConversationGrouping.dayOf(ts("2026-11-28", 23, 50), today, zone)
        assertEquals(ConvDay.YESTERDAY, day)
    }

    @Test
    fun `今天凌晨属于今天`() {
        val day = ConversationGrouping.dayOf(ts("2026-11-29", 0, 5), today, zone)
        assertEquals(ConvDay.TODAY, day)
    }

    @Test
    fun `分组只保留非空桶且按今天-昨天-更早排序`() {
        val list = listOf(
            ConversationUi("c", "老同学", false, ts("2026-11-20", 9, 0), 3, "在吗"),
            ConversationUi("a", "项目群", true, ts("2026-11-29", 10, 0), 12, "张三：上线了"),
            ConversationUi("b", "妈妈", false, ts("2026-11-28", 21, 0), 5, "吃饭了吗"),
        )
        val groups = ConversationGrouping.group(list, today)
        assertEquals(listOf(ConvDay.TODAY, ConvDay.YESTERDAY, ConvDay.EARLIER), groups.map { it.first })
        assertEquals(listOf("a"), groups[0].second.map { it.peerId })
        assertEquals(listOf("b"), groups[1].second.map { it.peerId })
        assertEquals(listOf("c"), groups[2].second.map { it.peerId })
    }

    @Test
    fun `空列表不产生分组标题`() {
        assertEquals(emptyList<Pair<ConvDay, List<ConversationUi>>>(), ConversationGrouping.group(emptyList(), today))
    }

    @Test
    fun `非文本消息给占位符_群聊带发送者_自己发的标我`() {
        assertEquals("[图片]", ConversationGrouping.previewOf("image", "IN", "张三", null, false))
        assertEquals("张三：[语音]", ConversationGrouping.previewOf("voice", "IN", "张三", null, true))
        assertEquals("我：好", ConversationGrouping.previewOf("text", "OUT", "我", "好", true))
        // 单聊不带发送者前缀，否则每行都是「张三：」，浪费一行里的宽度
        assertEquals("好", ConversationGrouping.previewOf("text", "IN", "张三", "好", false))
        // 换行/连续空格压平，避免第二行高度跳动
        assertEquals("第一句 第二句", ConversationGrouping.previewOf("text", "IN", "张三", "第一句\n  第二句", false))
    }
}