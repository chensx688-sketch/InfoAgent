package com.infoagent.data.util

/**
 * 微信/QQ 通知文案清洗。
 *
 * 背景：微信群通知经常长这样（属于微信自己的格式，不是我们的元数据）：
 *   `[273条]淑芬姐: [动画表情]`
 *   `[277条][位置] 南海区悦汇广场 A 区`
 * 1.4.8 之前整段被当成正文入库，于是前端气泡里出现 `[273条]淑芬姐:`，
 * 发送者也回落成群名。这里统一剥离「[N条]」前缀，并（仅群聊）把 `名字: ` 拆回 sender。
 */
object MessageSanitizer {

    /** 群聊里拿不到发送者时的统一占位，避免把群名当成人 */
    const val UNKNOWN_SENDER = "群成员"

    private val CONTENT_WORDS = setOf(
        "表情", "动画表情", "图片", "照片", "视频", "语音", "文件", "链接",
        "红包", "转账", "位置", "名片", "视频通话", "语音通话",
    )

    private val COUNT_PREFIX = Regex("""^\s*\[\s*\d+\s*条\s*\]\s*""")
    private val URL_LIKE = Regex("""^(https?://|www\.)""", RegexOption.IGNORE_CASE)
    private val LABELS = setOf(
        "会议地点", "地点", "时间", "预算", "工期", "费用", "价格", "地址", "备注", "内容",
        "主题", "项目", "需求", "安排", "状态", "进度", "原因", "结果", "结论", "问题",
    )
    private val SENDER_SPLIT = Regex("""^([^\s:：]{1,12})[:：]\s*(.+)$""")
    private val PLACEHOLDER = Regex("""^\[[^\]]{1,8}\]$""")

    /** 微信群的「谁在群聊中发了什么」：没有冒号，但发送者与内容都很明确 */
    private val GROUP_ACTION = Regex("""^(.{1,12}?)在群聊中发了(?:一个|一条|一张|一段)?(.{1,6})$""")
    private val ACTION_KIND = mapOf(
        "表情" to "[表情]", "动画表情" to "[动画表情]", "图片" to "[图片]", "照片" to "[图片]",
        "视频" to "[视频]", "语音" to "[语音]", "链接" to "[链接]", "文件" to "[文件]",
        "红包" to "[红包]", "转账" to "[转账]", "位置" to "[位置]", "名片" to "[名片]",
    )

    /** 只去掉微信自带的 `[N条]` 计数前缀 */
    fun stripCountPrefix(text: String): String = COUNT_PREFIX.replace(text.trim(), "").trim()

    /**
     * 从 `名字: 内容` 里取人名；不像人名的（字段名、URL、图片占位符、含数字）返回 null。
     * 供「群里发送者没拆开」的历史数据判断用。
     */
    fun namePrefix(content: String): String? {
        val text = stripCountPrefix(content)
        val m = SENDER_SPLIT.matchEntire(text) ?: return null
        val head = m.groupValues[1].trim()
        val tail = m.groupValues[2].trim()
        val looksLikeName = head.isNotEmpty() &&
            head.length in 1..12 &&
            head.none { it.isDigit() } &&
            !head.contains("://") &&
            !URL_LIKE.matches(head) &&
            head !in LABELS &&
            !PLACEHOLDER.matches(head) &&
            head !in CONTENT_WORDS
        return if (looksLikeName && tail.isNotEmpty()) head else null
    }

    /**
     * 会话是不是群：已有群标记、出现过不同发送者，或正文里出现 ≥2 个不同人名前缀。
     * 最后一条专门救「历史入库时 sender 全落成群名」的数据。
     */
    fun looksLikeGroup(peerName: String, senders: List<String>, contents: List<String>): Boolean {
        if (senders.any { it.isNotBlank() && it != peerName }) return true
        if (contents.any { GROUP_ACTION.containsMatchIn(stripCountPrefix(it)) }) return true
        return contents.mapNotNull { namePrefix(it) }.distinct().size >= 2
    }

    data class Cleaned(val sender: String?, val content: String)

    /** 只处理「谁在群聊中发了什么」这一类；不依赖会话是否已判群 */
    fun cleanAction(peerName: String, content: String): Cleaned? {
        val text = stripCountPrefix(content)
        val m = GROUP_ACTION.matchEntire(text) ?: return null
        val who = m.groupValues[1].trim()
        val kind = m.groupValues[2].trim()
        val ok = who.isNotEmpty() && who != peerName && who.none { it.isDigit() } && who !in LABELS
        return if (ok) Cleaned(who, ACTION_KIND[kind] ?: "[$kind]") else null
    }

    /**
     * @param isGroup 只有群聊才把 `名字: 内容` 拆回发送者；单聊里的「会议地点：A 座」不动。
     * @return sender 非空表示需要改写发送者；content 为清洗后的正文。
     */
    fun clean(peerName: String, sender: String, content: String, isGroup: Boolean): Cleaned {
        var text = stripCountPrefix(content)
        if (text.isEmpty()) return Cleaned(null, text)

        // 「陈英钿在群聊中发了一个表情」：无冒号，但发送者明确，且只可能来自群聊
        cleanAction(peerName, content)?.let { return it }

        val isUnsenderd = sender.isBlank() || sender == peerName || sender in CONTENT_WORDS
        if (isGroup && isUnsenderd) {
            SENDER_SPLIT.matchEntire(text)?.let { m ->
                val head = m.groupValues[1].trim()
                val tail = m.groupValues[2].trim()
                val looksLikeName = head.isNotEmpty() &&
                    head.length in 1..12 &&
                    head.none { it.isDigit() } &&
                    !head.contains("://") &&
                    !URL_LIKE.matches(head) &&
                    head !in LABELS &&
                    !PLACEHOLDER.matches(head) &&
                    head !in CONTENT_WORDS
                if (looksLikeName && tail.isNotEmpty()) {
                    text = stripCountPrefix(tail)
                    return Cleaned(head, text)
                }
            }
        }
        // 群聊里没有 sender 前缀：不要把群名当发送者
        if (isGroup && isUnsenderd) {
            return Cleaned(UNKNOWN_SENDER, text)
        }
        return Cleaned(null, text)
    }
}

