package com.infoagent.capture

import com.infoagent.data.db.WechatMessageEntity

/** 仅从通知中能看到的内容判断。弱信号留在原会话，避免把所有问句都推成待办。 */
object Attention {
    enum class Kind(val label: String) {
        REPLY("可能待回复"), IMPORTANT("值得看"), NORMAL("普通消息"),
        QUIET("简短回应或闲聊"), AD("疑似推广"), HIDDEN("仅通知摘要"),
        INACTIVE("已撤回或已处理"),
    }

    private val request = Regex("请.{0,6}(回复|确认|答复|回我|告知)|回我一下|收到请回|麻烦.{0,5}(发|给|回)|等你回复|能不能|可以吗|方便吗|行吗|来吗|去吗|到吗|有空吗|什么时候|几点(到|来|走|见)|你.{0,16}[吗呢？?]|确认一下|发我一份|发给我|给我发|请问|能否|能帮我|帮我.{1,8}一下|你看怎么样")
    private val change = Regex("截止|最晚|务必|必须|明早|明晚|报名|补交|签字|签收|领仪器|还书|出发|放假|面谈|紧急|改到|改为|改期|推迟|提前|延期|取消|停课|调课|集合|开会|提交|上交|请带|记得|缴费|考试|请假|面试|快递|取件码|群公告|@所有人|已通过|已发你")
    private val scheduled = Regex("(今天|明天|后天|周[一二三四五六日天]|星期.|[0-9]{1,2}[:：][0-9]{2}|[一二三四五六七八九十0-9]+点).{0,18}(交|到|开|带|见|去|来|前|课|实训|报告)")
    private val chatter = Regex("^(哈+|嘿嘿+|笑死我了?|早安|晚安|笑死|好家伙|确实|牛啊|不错|好吧|笑死了|在吗|在不在|吃了吗|好[的嘞呀啊]*|收到了?|谢谢你?|没事|嗯+|ok+|thanks|thx|[+]?1|666+)[ ~！!。.?？]*$", RegexOption.IGNORE_CASE)
    private val promotion = Regex("扫码领|限时抢|下单立减|领券|红包雨|拼团价|加群领|私聊返利|点击抢|满[0-9]+减[0-9]+|转发抽奖")

    fun classify(m: WechatMessageEntity, group: Boolean = false, focus: Boolean = false): Kind {
        val text = m.content.trim()
        if (m.recalled != 0L || m.archived != 0L || m.direction != "IN") return Kind.INACTIVE
        if (m.msgType == "folded" || m.msgType == "system" || NoiseFilter.isPlaceholder(text)) return Kind.HIDDEN
        if ((m.flagged and 1L) != 0L) return Kind.IMPORTANT
        if (NoiseFilter.isAck(text) || chatter.matches(text)) return Kind.QUIET
        if (promotion.containsMatchIn(text) || NoiseFilter.isNoise(m.peerName, text)) return Kind.AD
        val ask = request.containsMatchIn(text)
        if (ask && (!group || text.contains("@我") || text.contains("有人@我"))) return Kind.REPLY
        if (focus || change.containsMatchIn(text) || scheduled.containsMatchIn(text)) return Kind.IMPORTANT
        return Kind.NORMAL
    }

    fun worthSurfacing(m: WechatMessageEntity, group: Boolean, focus: Boolean) =
        when (classify(m, group, focus)) {
            Kind.REPLY, Kind.IMPORTANT -> true
            else -> false
        }

    fun canSummarize(m: WechatMessageEntity): Boolean = when (classify(m)) {
        Kind.REPLY, Kind.IMPORTANT, Kind.NORMAL -> true
        else -> false
    }
}
