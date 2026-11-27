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

    private val COUNT_PREFIX = Regex("""^\s*\[\s*\d+\s*条\s*\]\s*""")
    private val URL_LIKE = Regex("""^(https?://|www\.)""", RegexOption.IGNORE_CASE)
    private val LABELS = setOf(
        "会议地点", "地点", "时间", "预算", "工期", "费用", "价格", "地址", "备注", "内容",
        "主题", "项目", "需求", "安排", "状态", "进度", "原因", "结果", "结论", "问题",
    )
    private val SENDER_SPLIT = Regex("""^([^\s:：]{1,12})[:：]\s*(.+)$""")

    /** 只去掉微信自带的 `[N条]` 计数前缀 */
    fun stripCountPrefix(text: String): String = COUNT_PREFIX.replace(text.trim(), "").trim()

    data class Cleaned(val sender: String?, val content: String)

    /**
     * @param isGroup 只有群聊才把 `名字: 内容` 拆回发送者；单聊里的「会议地点：A 座」不动。
     * @return sender 非空表示需要改写发送者；content 为清洗后的正文。
     */
    fun clean(peerName: String, sender: String, content: String, isGroup: Boolean): Cleaned {
        var text = stripCountPrefix(content)
        if (text.isEmpty()) return Cleaned(null, text)

        val isUnsenderd = sender.isBlank() || sender == peerName
        if (isGroup && isUnsenderd) {
            SENDER_SPLIT.matchEntire(text)?.let { m ->
                val head = m.groupValues[1].trim()
                val tail = m.groupValues[2].trim()
                val looksLikeName = head.isNotEmpty() &&
                    head.length in 1..12 &&
                    head.none { it.isDigit() } &&
                    !head.contains("://") &&
                    !URL_LIKE.matches(head) &&
                    head !in LABELS
                if (looksLikeName && tail.isNotEmpty()) {
                    text = stripCountPrefix(tail)
                    return Cleaned(head, text)
                }
            }
        }
        return Cleaned(null, text)
    }
}
