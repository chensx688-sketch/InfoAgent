package com.infoagent.data.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
        assertEquals("群成员", c.sender)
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
        assertEquals("群成员", c.sender)
        assertEquals("预算: 5 万", c.content)
    }

    @Test
    fun `正文出现多个不同人名前缀时判成群`() {
        assertTrue(
            MessageSanitizer.looksLikeGroup(
                peerName = "yt弟存步□定",
                senders = listOf("yt弟存步□定", "yt弟存步□定"),
                contents = listOf("彬: 格调好", "陈英钿: 下星期5一节课", "钅: 有人术王者啊没"),
            ),
        )
        assertFalse(
            "只有一个人名前缀不足以判群",
            MessageSanitizer.looksLikeGroup(
                peerName = "王总",
                senders = listOf("王总"),
                contents = listOf("李四: 明天见"),
            ),
        )
    }

    @Test
    fun `字段名与占位符不算人名`() {
        assertNull(MessageSanitizer.namePrefix("会议地点: A 座 3 楼"))
        assertNull(MessageSanitizer.namePrefix("[表情]: 666"))
        assertEquals("陈英钿", MessageSanitizer.namePrefix("[18条]陈英钿: 下星期5一节课"))
    }

    @Test
    fun `表情发送者归一为群成员`() {
        val c = MessageSanitizer.clean("群A", "表情", "绷不住", isGroup = true)
        assertEquals("群成员", c.sender)
        assertEquals("绷不住", c.content)
    }

    @Test
    fun `群内没有发送者时记为群成员而不是群名`() {
        val c = MessageSanitizer.clean("yt弟存步[狗]定", "yt弟存步[狗]定", "存步名刀定", isGroup = true)
        assertEquals("群成员", c.sender)
        assertEquals("存步名刀定", c.content)
    }

    @Test
    fun `表情不是人名`() {
        val c = MessageSanitizer.clean("群A", "群A", "表情: 绷不住", isGroup = true)
        assertEquals("群成员", c.sender)
        assertEquals("表情: 绷不住", c.content)
    }
    @Test
    fun `群动作句也能拆出发送者`() {
        val c = MessageSanitizer.clean("群A", "群A", "陈英钿在群聊中发了一个表情", isGroup = true)
        assertEquals("陈英钿", c.sender)
        assertEquals("[表情]", c.content)
    }

    @Test
    fun `单聊里不会误拆动作句之外的普通文本`() {
        val c = MessageSanitizer.clean("王总", "王总", "我明天在群里发了一个文件", isGroup = false)
        assertNull(c.sender)
        assertEquals("我明天在群里发了一个文件", c.content)
    }
    @Test
    fun `普通内容不受影响`() {
        val c = MessageSanitizer.clean("家人群", "妈妈", "周末回家吃饭", isGroup = true)
        assertNull(c.sender)
        assertEquals("周末回家吃饭", c.content)
    }
}



