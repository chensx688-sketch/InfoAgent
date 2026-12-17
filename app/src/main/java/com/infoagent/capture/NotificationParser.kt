package com.infoagent.capture

import com.infoagent.data.util.MessageSanitizer

import com.infoagent.data.repo.IncomingMessage

/** MessagingStyle 里的结构化消息：sender/text/time 由系统给出，不再从文本猜 */
data class RawMessage(
    val sender: String?,
    val text: String,
    val time: Long,
    val isSelf: Boolean = false,
    val hasReportedTime: Boolean = true,
)

/** 通知的原始快照（由 NotificationListenerService 组装，便于纯逻辑测试） */
data class RawNotification(
    val packageName: String,
    val title: String?,
    val text: String?,
    val bigText: String?,
    val tag: String? = null,
    val category: String? = null,
    val postTime: Long,
    val isOngoing: Boolean = false,
    /** A5：会话是否已知为群聊（由会话表查询后传入）；单聊不再按冒号切分 */
    val knownGroup: Boolean = false,
    /** 兼容现有调用方；历史字符串不提供本次文本昵称的来源证明。 */
    val knownSenders: Set<String> = emptySet(),
    /** P0：EXTRA_MESSAGES 的结构化消息（为空则回退文本解析） */
    val messages: List<RawMessage> = emptyList(),
    /** 旧格式会话标题提示；显式平台标记优先。 */
    val isGroupConversation: Boolean = false,
    /** A platform MessagingStyle can explicitly declare a named conversation non-group. */
    val explicitGroupConversation: Boolean? = null,
    val hasStructuredPayload: Boolean = false,
    val conversationToken: String? = null,
    val platformMessaging: Boolean = false,
)

sealed interface ParseOutcome {
    /** 正常解析出的一条或多条入站消息 */
    data class Messages(val messages: List<IncomingMessage>) : ParseOutcome

    /** 撤回通知（§8.8：不猜，只给候选会话与发送者） */
    data class Withdraw(val peerName: String, val sender: String, val isGroup: Boolean) : ParseOutcome

    /** 折叠通知「N 条新消息」：占位行，不生成 AI 备忘（D48） */
    data class Folded(val peerName: String, val count: Int) : ParseOutcome

    /** 无正文或系统类通知：忽略 */
    data object Ignored : ParseOutcome
}

/**
 * 微信/QQ 通知解析（§8.8 规则表）：
 * - 标题=会话名；群聊正文「发送者: 内容」；单聊正文即内容；
 * - 媒体占位符映射 msg_type；折叠「N条新消息」→ 占位；撤回 → Withdraw 候选；
 * - 多行 bigText 逐行拆解；连续重复行去重。
 */
object NotificationParser {

    const val WECHAT = "com.tencent.mm"
    const val QQ = "com.tencent.mobileqq"

    private val SUPPORTED = setOf(WECHAT, QQ)

    /** 折叠摘要/应用名不能拿来建会话，否则会出现一个叫「微信」的假会话 */
    private val APP_TITLES = setOf("微信", "WeChat", "QQ", "通知", "消息")

    private val FOLDED = Regex("""(?:你?收到)?(?:\[)?(\d+)\s*条(?:新)?消息""")

    // 撤回：可能是「张三」撤回了一条消息 / 张三撤回了一条消息 / 你撤回了一条消息
    private val WITHDRAW = Regex("""(?:[「（(]?([^」）)]{1,40}?)[」）)]?\s*)?撤回了一条消息""")

    // 群聊发送者前缀："张三: 内容"、张三：内容、[回复李四] xxx 保留原文
    private val SENDER_PREFIX = Regex("""^\s*([^:：\n]{1,30}?)[:：]\s?(.*)$""")

    /** 冒号前的「标签词」不是发送者（A5 的反例集合） */
    private val LABELS = setOf(
        "会议地点", "时间", "地点", "地址", "主题", "内容", "备注", "价格", "日程",
        "提醒", "注意", "标题", "说明", "电话", "链接", "预算", "工期", "费用",
        "项目", "需求", "安排", "状态", "进度", "原因", "结果", "结论", "问题",
    )

    /** B2：供 Service 过滤历史发送者用 */
    fun isLabelWord(word: String): Boolean = word.trim() in LABELS

    private val SYSTEM_HINTS = listOf(
        "你已成为", "修改群名", "加入了群聊", "退出了群聊",
        "被移出", "你有一条新消息", "对方正在输入",
    )

    // Restrict the exclusion to an entire group-join template, not a conversational substring.
    // A quoted inviter prefix is narrowly supported; an unquoted natural sentence can stay local.
    private val systemInvitation = Regex(
        """^(?:(?:"[^"\r\n]{1,40}"|“[^”\r\n]{1,40}”|「[^」\r\n]{1,40}」)\s*)?邀请你加入了?(?:群聊|群组)[。！!]*$""",
    )

    /** 微信群通知的「[18条]」前缀：微信只对群聊加，作为群聊证据 */
    private val COUNT_PREFIX_LINE = Regex("""^\s*\[\s*\d+\s*条\s*\]""")

    private val TYPE_PLACEHOLDERS = mapOf(
        "[图片]" to "image",
        "[语音]" to "voice",
        "[视频]" to "video",
        "[文件]" to "file",
        "[表情]" to "emoji",
        "[动画表情]" to "emoji",
        "[链接]" to "link",
        "[红包]" to "redpacket",
        "[转账]" to "transfer",
        "[位置]" to "location",
        "[名片]" to "card",
        "[视频通话]" to "call",
        "[语音通话]" to "call",
    )

    fun isSupported(packageName: String) = packageName in SUPPORTED

    fun parse(raw: RawNotification): ParseOutcome {
        if (!isSupported(raw.packageName)) return ParseOutcome.Ignored
        val peerName = raw.title?.trim().orEmpty()
        if (peerName.isEmpty()) return ParseOutcome.Ignored
        if (peerName in APP_TITLES) return ParseOutcome.Ignored

        // P0：有结构化消息就按条走，消息边界/发送者/时间都由系统给定
        if (raw.messages.isNotEmpty()) {
            val structured = parseStructured(raw, peerName)
            if (structured.isNotEmpty()) return ParseOutcome.Messages(structured)
            // The publisher's preview may repeat a self reply, withdrawal, or system item.
            // Never turn a rejected structured notification back into an inbound text message.
            return ParseOutcome.Ignored
        }

        val originalBody = (raw.bigText?.takeIf { it.isNotBlank() }
            ?: raw.text?.takeIf { it.isNotBlank() }).orEmpty().trim()
        val rawLines = originalBody.lineSequence().toList()
        val wechat = raw.packageName == WECHAT
        val hasWechatCount = wechat && rawLines.any { COUNT_PREFIX_LINE.containsMatchIn(it) }
        val group = raw.explicitGroupConversation
            ?: (raw.knownGroup || hasWechatCount)
        val body = rawLines.joinToString("\n") {
            if (wechat && group) MessageSanitizer.stripCountPrefix(it) else it
        }.trim()
        if (body.isEmpty()) return ParseOutcome.Folded(peerName, 0)

        FOLDED.find(body)?.let { m ->
            if (body.trim().length <= 20) return ParseOutcome.Folded(peerName, m.groupValues[1].toIntOrNull() ?: 0)
        }

        WITHDRAW.find(body)?.let { m ->
            val who = m.groupValues[1].trim().ifEmpty { "" }.ifEmpty { peerName }
            val looksGroup = who.isNotEmpty() && who != peerName
            return ParseOutcome.Withdraw(peerName = peerName, sender = who, isGroup = looksGroup)
        }

        if (systemInvitation.matches(body) || SYSTEM_HINTS.any { body.contains(it) }) return ParseOutcome.Ignored

        val isQQ = raw.packageName == QQ
        val notificationKey = buildString {
            if (!raw.tag.isNullOrBlank()) append(raw.tag)
            append(':').append(raw.category.orEmpty())
        }

        val rows = parseTextRows(rawLines, peerName, group, wechat)
        val messages = rows.mapNotNull { (nickname, content) ->
            if (content.isEmpty() || content == peerName || systemInvitation.matches(content)) return@mapNotNull null
            val ambiguous = raw.explicitGroupConversation != false &&
                content.lineSequence().any { possibleNickname(it, peerName) != null }
            val sender = nickname ?: if (group || ambiguous) MessageSanitizer.UNKNOWN_SENDER else peerName
            // QQ 群@前缀保留原文（规则见 §13 FR-28）
            // 微信经常把「[图片]晚上一起吃饭？」放同一条，用包含匹配 + 取最长键，避免图文混排被当成纯文本
            val msgType = TYPE_PLACEHOLDERS.entries
                .filter { content.contains(it.key) }
                .maxByOrNull { it.key.length }?.value ?: "text"
            IncomingMessage(
                appSource = if (isQQ) "qq" else "wechat",
                peerId = peerName,
                peerName = peerName,
                sender = sender,
                direction = "IN",
                msgType = msgType,
                content = content,
                ts = raw.postTime,
                notificationKey = notificationKey,
                isGroup = group,
            )
        }
        return if (messages.isEmpty()) ParseOutcome.Ignored else ParseOutcome.Messages(messages)
    }

    private data class TextRow(val nickname: String?, val text: String)

    private fun parseTextRows(
        lines: List<String>,
        peerName: String,
        group: Boolean,
        wechat: Boolean,
    ): List<TextRow> {
        val rows = mutableListOf<TextRow>()
        var nickname: String? = null
        val pending = mutableListOf<String>()
        fun flush() {
            val text = pending.joinToString("\n").trim()
            if (text.isNotEmpty()) rows += TextRow(nickname, text)
            pending.clear()
            nickname = null
        }
        for (rawLine in lines) {
            val counted = group && wechat && COUNT_PREFIX_LINE.containsMatchIn(rawLine)
            val line = if (counted) MessageSanitizer.stripCountPrefix(rawLine) else rawLine.trim()
            val wrapped = group && (line.startsWith("$peerName:") || line.startsWith("$peerName："))
            val text = if (wrapped) line.substring(peerName.length + 1).trim() else line
            if (counted || wrapped) flush()
            val marker = if (counted || wrapped) possibleNickname(text, peerName) else null
            if (marker != null) {
                nickname = marker.groupValues[1].trim()
                pending += marker.groupValues[2].trim()
            } else {
                // Ambiguous lines are content, not additional speakers. For a known group
                // without a publisher boundary the entire preview has an unknown speaker.
                pending += text
            }
        }
        flush()
        return rows
    }

    private fun possibleNickname(text: String, peerName: String): MatchResult? {
        val marker = SENDER_PREFIX.matchEntire(text) ?: return null
        val candidate = marker.groupValues[1].trim()
        val value = marker.groupValues[2].trim()
        return marker.takeIf {
            candidate != peerName && candidate.length in 1..20 && candidate.any { it.isLetter() } &&
                candidate !in LABELS && candidate.none { it in "[]【】「」『』<>@/：:" } &&
                !candidate.startsWith("http", ignoreCase = true) &&
                value.isNotEmpty() && !value.startsWith("//")
        }
    }

    /**
     * EXTRA_MESSAGES 结构化解析：一条 = 一条，不按 \n 拆、不 distinct、不靠冒号猜 sender。
     * 群判定优先用系统信号（会话标题/群标记），避免单聊「备注名 ≠ 资料名」被误判成群。
     */
    private fun parseStructured(raw: RawNotification, peerName: String): List<IncomingMessage> {
        val senders = raw.messages.asSequence().filterNot { it.isSelf }
            .mapNotNull { it.sender?.trim()?.takeIf { s -> s.isNotBlank() } }
            .distinct().take(2).count()
        val group = raw.explicitGroupConversation ?: (raw.knownGroup || raw.isGroupConversation || senders >= 2)
        val key = buildString {
            if (!raw.tag.isNullOrBlank()) append(raw.tag)
            append(':').append(raw.category.orEmpty())
        }
        val isQQ = raw.packageName == QQ
        val occurrences = mutableMapOf<Triple<Long, String, String>, Int>()
        return raw.messages.mapNotNull { m ->
            if (m.isSelf) return@mapNotNull null
            val text = MessageSanitizer.stripCountPrefix(m.text).trim()
            if (text.isEmpty() || text == peerName) return@mapNotNull null
            // 折叠摘要、撤回、系统提示不进入正文（与文本路径同规则）
            if (FOLDED.containsMatchIn(text) && text.length <= 20) return@mapNotNull null
            if (WITHDRAW.containsMatchIn(text)) return@mapNotNull null
            if (systemInvitation.matches(text) || SYSTEM_HINTS.any { text.contains(it) }) return@mapNotNull null

            val sender = m.sender?.trim()?.takeIf { it.isNotBlank() }
                ?: if (raw.explicitGroupConversation != false) MessageSanitizer.UNKNOWN_SENDER else peerName
            val msgType = TYPE_PLACEHOLDERS.entries
                .filter { text.contains(it.key) }
                .maxByOrNull { it.key.length }?.value ?: "text"
            val identity = Triple(m.time, sender, text)
            val ordinal = occurrences.getOrDefault(identity, 0)
            occurrences[identity] = ordinal + 1
            IncomingMessage(
                appSource = if (isQQ) "qq" else "wechat",
                peerId = peerName,
                peerName = peerName,
                sender = sender,
                direction = "IN",
                msgType = msgType,
                content = text,
                ts = m.time,
                notificationKey = key,
                isGroup = group,
                conversationToken = raw.conversationToken.takeIf { raw.platformMessaging },
                reportedMessageTime = m.time.takeIf {
                    raw.platformMessaging && m.hasReportedTime && m.time in 1..raw.postTime
                } ?: 0,
                // 通知历史列表滚动时，同一消息的数组下标会变化。
                dedupSalt = "@"+m.time+"#"+ordinal,
            )
        }
    }
}



