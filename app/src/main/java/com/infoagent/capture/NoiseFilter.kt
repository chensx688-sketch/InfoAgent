package com.infoagent.capture

/**
 * 垃圾消息过滤（简报“全是垃圾消息”问题的第一道闸）。
 *
 * 判定原则：只按「有没有实义字符」和「像不像广告」判断，
 * 不再按语言（无汉字即噪音）或长度（1 个字即噪音）判断——
 * 英文消息（ok / Thanks / meeting at 3pm）和确认类短消息（好 / 嗯 / 1）
 * 都是简报要用的信息，不能提前丢掉。
 */
object NoiseFilter {

    private val CONTENT_PATTERNS = listOf(
        "砍一刀", "拼多多", "帮我助力", "助力一下", "领红包", "领取红包", "点击领取",
        "优惠券", "限时特价", "秒杀", "代购", "刷单", "兼职刷单", "无抵押贷款", "加微信领",
        "拉票", "关注公众号", "复制口令",
        "免费领", "0元购", "包邮", "返现", "开户", "荐股", "牛股", "健身卡", "办卡",
    )

    /** 会话级“降权”信号：只影响排序，不再用来整会话丢弃 */
    private val PEER_PATTERNS = listOf(
        "优惠", "福利", "红包", "砍价", "助力", "拼单", "团购", "广告", "推广",
        "闲置", "二手", "招聘", "求职", "兼职", "贷款", "粉丝",
    )

    private val PURE_MEDIA = Regex("""^(\[[^\]]{1,6}\])+$""")
    private val PURE_URL = Regex("""^(https?://|www\.)\S+$""")
    private val SYMBOL_ONLY = Regex("""^[\p{P}\p{S}\s]+$""")

    /** 至少含一个实义字符（汉字 / 字母 / 数字）才算正文；纯符号、纯 emoji 走这里 */
    private val HAS_SUBSTANCE = Regex("""[\p{L}\p{N}]""")

    /** 确认类短消息：永远保留，它们是“答应了/收到了”的关键证据 */
    private val ACK = setOf(
        "好", "好的", "好滴", "嗯", "嗯嗯", "行", "可以", "收到", "收到了", "是的", "对",
        "1", "+1", "谢谢", "多谢", "辛苦了", "ok", "okay", "k", "yes", "no",
        "thanks", "thx", "got it", "sure",
    )

    fun isAck(text: String) = text.lowercase() in ACK

    fun isPlaceholder(text: String): Boolean =
        PURE_MEDIA.matches(text) || PURE_URL.matches(text) || !HAS_SUBSTANCE.containsMatchIn(text)

    fun isNoise(peerName: String, content: String): Boolean {
        val text = content.trim()
        if (text.isEmpty()) return true
        if (PURE_MEDIA.matches(text)) return true
        if (PURE_URL.matches(text)) return true
        if (SYMBOL_ONLY.matches(text)) return true
        if (!HAS_SUBSTANCE.containsMatchIn(text)) return true
        if (ACK.contains(text.lowercase())) return false
        if (CONTENT_PATTERNS.any { text.contains(it) }) return true
        return false
    }

    /** 会话名像营销号：排序时靠后，但消息本身不丢（招聘群里也可能谈正经 offer） */
    fun isLowPriorityPeer(peerName: String): Boolean =
        PEER_PATTERNS.any { peerName.contains(it) }
}