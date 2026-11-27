package com.infoagent.data.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 历史通知文案清洗：`[N条]` 前缀与群聊 `名字:` 拆分 */
class MessageSanitizerTest {

    @Test
    fun `群里剥掉条数前缀并把名字拆回 sender`() {
        val c = MessageSanitizer.clean(
            peerName = "yt弟存步[狗]定",
            sender = "yt弟存步[狗]定",
            content = "[273条]淑芬姐: [动画表情]",
            isGroup = true,
        )
        assertEquals("淑芬姐", c.sender)
        assertEquals("[动画表情]", c.content)
    }

    @Test
    fun `只有条数前缀没有发送者时只清前缀`() {
        val c = MessageSanitizer.clean(
            peerName = "群A",
            sender = "群A",
            content = "[277条][位置] 南海区悦汇广场 A 区",
            isGroup = true,
        )
        assertNull(c.sender)
        assertEquals("[位置] 南海区悦汇广场 A 区", c.content)
    }

    @Test
    fun `单聊里的字段名不拆成发送者`() {
        val c = MessageSanitizer.clean("王总", "王总", "会议地点: A 座 3 楼", isGroup = false)
        assertNull(c.sender)
        assertEquals("会议地点: A 座 3 楼", c.content)
    }

    @Test
    fun `群里字段名同样不拆`() {
        val c = MessageSanitizer.clean("项目群", "项目群", "预算: 5 万", isGroup = true)
        assertNull(c.sender)
        assertEquals("预算: 5 万", c.content)
    }

    @Test
    fun `普通内容不受影响`() {
        val c = MessageSanitizer.clean("家人群", "妈妈", "周末回家吃饭", isGroup = true)
        assertNull(c.sender)
        assertEquals("周末回家吃饭", c.content)
    }
}