package com.infoagent.capture

import com.infoagent.data.db.WechatMessageEntity
import com.infoagent.data.util.MessageSanitizer

/** Local positive-evidence fence for optional automatic surfaces, never for storage or manual input. */
object NotificationRelevance {
    enum class Kind(val autoMemoEligible: Boolean) {
        LOCAL_ONLY(false), DIRECT_ASK(true), DIRECT_UPDATE(true), GROUP_NOTICE(false);

        val scheduledEligible: Boolean get() = this != LOCAL_ONLY
        val priorityEligible: Boolean get() = scheduledEligible
    }

    private val leadingQuote = Regex(
        """^(?:>|[「『“]|(?:\[|【)?(?:转发(?:的?消息)?|引用|聊天记录|合并转发|回复\s*[^\s：:]{1,20})(?:\]|】|[：:]|$))""",
    )
    private val quoteBoundary = Regex("""\n\s*(?:>|[「『“]|(?:引用|转发|回复原文)[：:])""")
    private val allMarker = Regex(
        """^(?:[@＠](?:所有人|全体成员)(?=[\s：:，,]|$)|\[@(?:所有人|全体成员)]|【(?:群公告|全员通知|全体通知)】|\[(?:群公告|全员通知|全体通知)]|(?:群公告|全员通知|全体通知)[：:])[\s：:，,]*""",
    )
    private val addressedOthers = Regex(
        """[@＠]|(?:转发|引用|替.{1,8}转达)[：:]|不(?:用|需要|必)你|没你(?:的)?事|^(?:他们|她们|他|她)[\p{IsHan}]|(?:各自|其他|别的|另一个)(?:小组|组|班)|(?:第?[一二三四五六七八九十0-9]+|[甲乙丙丁A-D])(?:小)?组(?:成员|同学|负责|集合|提交|请|留[下堂])|(?:他|她|他们|她们|[\p{IsHan}]{1,4}(?:同学|老师|组长))(?:(?:今|明|后)(?:天|早|晚)|(?:本|下)周)?(?:来|会|才|去|要|负责|随|需要|提交|上交|汇报|确认|回复|说|请|记得)|(?:交给|请让|由)[\p{IsHan}]{1,8}(?:来|去|负责|处理|提交|回|办|参加)""",
    )
    private val collectiveSubjects = Regex("""(?:所有|全体|各位|本班)(?:的)?(?:同学|老师|组长|成员)""")
    private val socialOnly = Regex(
        """吃了[吗没]|吃什么|吃饭了没|吃饭了吗|你在干嘛|干啥呢|在做什么呢|问你个事(?:儿)?[吧哈。！!]*$|聊聊吗|开黑|打(?:一把|游戏)|王者(?:荣耀|来吗)|几点睡|最近(?:怎么样|还好[吗么])|好久不见|有空聊聊|中午吃啥|等下吃啥|周末去哪玩|接龙|^\s*(?:抢楼|签到打卡|打卡[！!]?|第?\s*\d+\s*位|[+＋]\d+)(?:[\s：:！!。]|$)""",
    )
    private val groupTitle = Regex("""(?:群(?:聊|通知)?|班级|交流群)(?:\s*[（(]\d+[)）])?$""")

    private val explicitDate = Regex(
        """(?:今|明|后)(?:天|早|晚)|今晚|本周|下周|周[一二三四五六日天]|星期[一二三四五六日天]|\d{1,2}\s*月\s*\d{1,2}|\d{4}[-/]\d{1,2}[-/]\d{1,2}|\d{1,2}[:：][0-5]\d|(?:[一二三四五六七八九十两]+|\d{1,2})点|截至|截止|最晚|会前|课前""",
    )
    private val coordination = Regex(
        """(?:提交|上交|补交|上报|递交|交(?:测量|实训|工程)?(?:表|稿|报告|作业|数据|手册|手簿|记录)|发送|发给|发我|给我发|发(?:表|稿|报告|资料|记录|测量)|带上|请带|记得带|备好|准备|确认|回复|答复|回我|签字|签收|填写|核对|报到|缴费|还(?:书|仪器|工具)|归还|领仪器|领取|送到|取件|取件码|集合|到场|开会|会议|调课|停课|考试|报名|面试|请假|实训|上课|课程|report|submit|confirm|send|meeting|deadline)""",
        RegexOption.IGNORE_CASE,
    )
    private val strongRequest = Regex(
        """(?:请(?:你|问)?|麻烦(?:你)?|劳烦(?:你)?|能否|能不能|能帮我|你能|你可以|方便(?:的话)?|拜托(?:你)?|需要你|等你|帮我|记得|务必|收到请|可否|请帮忙)[\s\S]{0,18}(?:确认|回复|答复|回我|发|提交|上交|带|填写|核对|签|参加|到|交|拿|领|还|处理|改|报|提供|递交|补|来|看|return|send|confirm)|(?:麻烦(?:你)?|请你).{0,18}(?:一下|一份)|(?:发我一份|发给我|等你回复|给我发)""",
        RegexOption.IGNORE_CASE,
    )
    // A bare, dated command to reply to the sender is still a direct ask. Anchor both
    // ends so narration, third-party assignments and quoted text do not gain eligibility.
    private val exactReplyToSender = Regex(
        """^(?:今天|明天|后天)\s*(?:上午|下午|晚上|中午|凌晨)?\s*(?:[0-9]{1,2}[:：][0-5]\d|(?:[0-9]{1,2}|[一二两三四五六七八九十]{1,3})点(?:半|[0-5]?\d分)?)\s*(?:之前|以前|前)[，,\s]*(?:回我确认|回复我确认)[。！!]*$""",
    )
    private val directQuestion = Regex(
        """(?:几点|什么时候|哪天|是否|能否|怎么|哪[里个]|何时).{0,12}(?:提交|上交|补交|到|来|见|发|确认|交|领|开会|实训|集合|考试|报名|签收|签字|缴费|取|完成)|(?:这份|上次|你上次|刚才|那份|测量|资料|表格|报告|草图|作业).{0,22}(?:收到|看过|处理好|确认|交|填|完成)(?:了)?[吗么呢？?]""",
    )
    private val changed = Regex("""改(?:到|成|期|为|在)|调(?:到|整为|整到|课)|取消|暂停|停课|推迟|延(?:期|至)|提前|通过|已(?:发送|发你|收到|到货|确认|提交)|新地点""")
    private val objective = Regex(
        """(?:表(?:格|单)?|证明|材料|附件|文件|文档|手册|手簿|报告|数据|记录|仪器|工具|课|实训|作业|项目|地点|教室|时间|会议|开会|考试|校区|工位|证件|合同|成绩|答辩|培训|照片|稿件|链接|班车|取件码|签到|集合|收件地址|方案|地址|发票|缴费|名额|证书|confirm|deadline|meeting|report|document)""",
        RegexOption.IGNORE_CASE,
    )

    fun evaluate(message: WechatMessageEntity, group: Boolean): Kind {
        // No inferential automation on explicitly pasted/imported material. An actual manual
        // selection still has its separate route, including its provenance link.
        if (message.source != "notification" || (message.appSource != "wechat" && message.appSource != "qq") ||
            message.direction != "IN" || message.recalled != 0L || message.archived != 0L) return Kind.LOCAL_ONLY
        val raw = message.content.trim()
        if (raw.isBlank() || raw.length > 1_200 || leadingQuote.containsMatchIn(raw) || quoteBoundary.containsMatchIn(raw)) {
            return Kind.LOCAL_ONLY
        }
        // Retaining an invitation locally does not prove the sender is asking this user to act.
        // Old parser ignored this phrase entirely; do not silently expand automatic model input.
        if ("邀请你" in raw) return Kind.LOCAL_ONLY
        // A mark or follow is never an authorization to send chat text to the model.
        when (Attention.classify(if (message.flagged != 0L) message.copy(flagged = 0L) else message,
            group = true, focus = false)) {
            Attention.Kind.QUIET, Attention.Kind.AD, Attention.Kind.HIDDEN, Attention.Kind.INACTIVE -> return Kind.LOCAL_ONLY
            else -> Unit
        }
        // A one-to-one MessagingStyle title can be a locally assigned contact name,
        // while the sender's Person carries their public profile nickname.
        val groupLike = group || message.sender == MessageSanitizer.UNKNOWN_SENDER ||
            groupTitle.containsMatchIn(message.peerName)
        val groupMarker = allMarker.find(raw)
        if (!groupLike && groupMarker != null) return Kind.LOCAL_ONLY
        val body = groupMarker?.let { raw.substring(it.range.last + 1) }?.trim() ?: raw
        val meaningful = body.length >= 4 && !NoiseFilter.isPlaceholder(body) && !NoiseFilter.isAck(body)
        if (!meaningful || leadingQuote.containsMatchIn(body) || addressedOthers.containsMatchIn(collectiveSubjects.replace(body, "")) ||
            socialOnly.containsMatchIn(body)) return Kind.LOCAL_ONLY

        val hasObjective = objective.containsMatchIn(body)
        val hasCoordination = coordination.containsMatchIn(body)
        val actionAsk = (strongRequest.containsMatchIn(body) && (hasObjective || hasCoordination)) ||
            directQuestion.containsMatchIn(body)
        val substantiveUpdate = hasObjective && hasCoordination &&
            (explicitDate.containsMatchIn(body) || changed.containsMatchIn(body))

        if (groupLike) {
            // No trusted per-message target is stored. Text such as [有人@我] can also be
            // typed by a sender; it is not proof of the recipient and stays local.
            if (groupMarker != null && substantiveUpdate) return Kind.GROUP_NOTICE
            return Kind.LOCAL_ONLY
        }
        return when {
            actionAsk || exactReplyToSender.matches(body) -> Kind.DIRECT_ASK
            substantiveUpdate -> Kind.DIRECT_UPDATE
            else -> Kind.LOCAL_ONLY
        }
    }
}
