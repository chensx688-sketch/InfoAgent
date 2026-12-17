package com.infoagent.ui.messages

import com.infoagent.data.db.WechatMessageEntity
import com.infoagent.data.util.DayBoundary
import java.time.Instant
import java.time.ZoneId
import com.infoagent.ui.util.TimeFormat

/**
 * 把某一天的对话导出成可直接粘贴的纯文本。
 *
 * 做成纯函数而不是塞在 ViewModel 里：复制出来的格式是要被人贴到别处的「产品行为」，
 * 只有能单测才敢说它稳定（比如群聊必须带说话人、自己发的必须标「我」）。
 */
object MessageTranscript {

    /** 复制内容的最大字符数：防止把几万条的大群一天内容整段塞进剪贴板 */
    const val MAX_CHARS = 40_000

    /**
     * @param messages 界面已加载的消息（任意顺序都会先排序）
     * @param day `yyyy-MM-dd` 本地日；为空时取最后一条所在的日期
     * @param peerName 会话名（单聊=对方名字，群聊=群名）
     */
    fun dayText(
        messages: List<WechatMessageEntity>,
        day: String,
        peerName: String,
        zone: ZoneId = DayBoundary.zone,
    ): String {
        fun dateOf(ts: Long) = Instant.ofEpochMilli(ts).atZone(zone).toLocalDate().toString()
        val target = day.ifBlank { messages.maxByOrNull { it.ts }?.let { dateOf(it.ts) }.orEmpty() }
        if (target.isBlank()) return ""
        val inDay = messages
            .filter { it.recalled == 0L && dateOf(it.ts) == target }
            .sortedWith(compareBy({ it.ts }, { it.id }))
        if (inDay.isEmpty()) return ""
        val header = "—— $target 与 $peerName 的对话（${inDay.size} 条）——"
        val sb = StringBuilder(header)
        for (m in inDay) {
            sb.append('\n')
            sb.append('[').append(TimeFormat.clock(m.ts, zone)).append("] ")
            sb.append(speakerOf(m))
            sb.append('：')
            sb.append(bodyOf(m, m.content))
            if (sb.length > MAX_CHARS) {
                sb.setLength(MAX_CHARS)
                sb.append("\n…（超出 ").append(MAX_CHARS).append(" 字已截断）")
                break
            }
        }
        return sb.toString()
    }

    /** 说话人：自己发的统一「我」，群聊用消息里的 sender，单聊用会话名 */
    fun speakerOf(m: WechatMessageEntity): String = when {
        m.direction == "OUT" -> "我"
        knownSender(m) != null -> requireNotNull(knownSender(m))
        else -> "未知发言者"
    }

    internal fun knownSender(m: WechatMessageEntity): String? = m.sender.trim().takeIf {
        it.isNotEmpty() && it != "我" && it != m.peerName.trim() && it != m.peerId.trim()
    }

    /** 非文字消息给括号占位，不要把 image/voice 这种原始类型名拷出去 */
    fun bodyOf(m: WechatMessageEntity, content: String): String {
        val text = content.replace(Regex("\\s+"), " ").trim()
        val label = ChatRows.typeLabel(m.msgType)
        return when {
            label != null && text.isEmpty() -> "[$label]"
            label != null -> "[$label] $text"
            text.isEmpty() -> "[无文字内容]"
            else -> text
        }
    }
}