package com.infoagent.ui.messages

import com.infoagent.data.util.DayBoundary

/**
 * 会话列表的「按天分组」和「最后一条说了什么」——纯函数，便于单测。
 *
 * 分组按**自然日**（本机时区）切：昨天 23:59 必须算昨天，不能用「24 小时前」这种滚动窗口，
 * 否则早上打开时昨晚的消息会被错误地归到「今天」。
 */
enum class ConvDay(val label: String) {
    TODAY("今天"),
    YESTERDAY("昨天"),
    EARLIER("更早"),
}

object ConversationGrouping {

    /**
 * 置顶优先：置顶的会话固定在列表最上面，**不参与**「今天/昨天/更早」分组。
 *
 * 为什么单独拆出来：置顶如果还留在「更早」那一组里，就会排到整个列表最底下，
 * 用户点了「置顶」反倒觉得消息消失了。规则写成纯函数才能用测试钉住。
 */
fun splitPinned(conversations: List<ConversationUi>): Pair<List<ConversationUi>, List<ConversationUi>> =
    conversations.filter { it.pinned } to conversations.filterNot { it.pinned }

/** 这条会话最后一条消息属于哪一天 */
    fun dayOf(
        lastTs: Long,
        today: String = DayBoundary.today(),
        zone: java.time.ZoneId = java.time.ZoneId.systemDefault(),
    ): ConvDay {
        val day = java.time.Instant.ofEpochMilli(lastTs).atZone(zone).toLocalDate().toString()
        val todayDate = runCatching { java.time.LocalDate.parse(today) }
            .getOrElse { java.time.LocalDate.now(zone) }
        val date = runCatching { java.time.LocalDate.parse(day) }.getOrElse { return ConvDay.EARLIER }
        return when {
            date == todayDate -> ConvDay.TODAY
            date == todayDate.minusDays(1) -> ConvDay.YESTERDAY
            else -> ConvDay.EARLIER
        }
    }

    /** 分组 + 组内按最后时间倒序；空组不返回，保证列表里不会出现孤立的分组标题 */
    fun group(
        conversations: List<ConversationUi>,
        today: String = DayBoundary.today(),
    ): List<Pair<ConvDay, List<ConversationUi>>> {
        if (conversations.isEmpty()) return emptyList()
        val buckets = conversations
            .sortedByDescending { it.lastTs }
            .groupBy { dayOf(it.lastTs, today) }
        return listOf(ConvDay.TODAY, ConvDay.YESTERDAY, ConvDay.EARLIER)
            .mapNotNull { day -> buckets[day]?.let { day to it } }
    }

    /**
     * 第二行文案：会话预览。
     *
     * 非文本消息必须给占位符——显示空白会让人以为消息丢了；
     * 群聊带发送者前缀（不然看不出谁在说），单聊不带；自己发的标「我：」。
     */
    fun previewOf(
        msgType: String?,
        direction: String?,
        sender: String?,
        content: String?,
        isGroup: Boolean,
    ): String {
        val body = placeholderOf(msgType, content)
        if (body.isEmpty()) return "[无文字内容]"
        return when {
            direction == "OUT" -> "我：$body"
            isGroup && !sender.isNullOrBlank() -> "$sender：$body"
            else -> body
        }
    }

    private fun placeholderOf(msgType: String?, content: String?): String {
        val text = content?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
        return when (msgType) {
            "image" -> "[图片]"
            "voice" -> "[语音]"
            "video" -> "[视频]"
            "file" -> "[文件]"
            "emoji" -> "[表情]"
            "link" -> "[链接]"
            "recall" -> "[撤回了一条消息]"
            else -> text
        }
    }
}