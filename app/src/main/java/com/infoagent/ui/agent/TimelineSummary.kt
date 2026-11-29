package com.infoagent.ui.agent

import com.infoagent.agent.model.Brief
import com.infoagent.data.db.BriefSliceEntity

/**
 * 折叠态那「一句话」的取值规则。
 *
 * 时间轴首屏要能一眼看出**最新一条说了什么**，所以优先级按「可执行性」排，而不是按字段顺序：
 * 1. 建议（谁在等你做什么）—— 唯一能直接行动的信息；
 * 2. 事项（topic）—— 一个话题的进展；
 * 3. 会话要点 —— 谁说了什么；
 * 4. 推荐 / 时间线 —— 兜底。
 *
 * 解析不出内容时不显示空白，而是说明**为什么没有**（失败/跳过/没新消息），
 * 否则折叠行看起来像加载失败。
 */
object TimelineSummary {

    /** 一行最多多少字（超出省略）：超过这个长度在 360dp 宽的折叠行里会被截断成两截 */
    const val MAX_CHARS = 46

    fun of(brief: Brief?): String {
        if (brief == null) return ""
        brief.advice.firstOrNull()?.let { a ->
            val ask = a.ask.trim()
            if (ask.isNotEmpty()) {
                return trim(if (a.who.isBlank()) ask else "${a.who}：$ask")
            }
        }
        brief.topics.firstOrNull()?.let { t ->
            val point = t.points.firstOrNull()?.trim()
            if (point != null && point.isNotEmpty()) {
                return trim(if (t.name.isBlank()) point else "${t.name}：$point")
            }
        }
        brief.wechatPoints.firstOrNull()?.let { p ->
            val point = p.point.trim()
            if (point.isNotEmpty()) {
                return trim(if (p.conv.isBlank()) point else "${p.conv}：$point")
            }
        }
        brief.recommendations.firstOrNull()?.let { r ->
            val text = r.text.trim()
            if (text.isNotEmpty()) return trim(text)
        }
        brief.plan.timeline.firstOrNull()?.let { item ->
            val title = item.title.trim()
            if (title.isNotEmpty()) return trim(title)
        }
        brief.tomorrow?.todos?.firstOrNull()?.let { t ->
            val text = t.text.trim()
            if (text.isNotEmpty()) return trim("明天：$text")
        }
        return ""
    }

    /** 没有 payload 时退化成状态说明，保证折叠行永远有字 */
    fun fallback(slice: BriefSliceEntity): String = when (slice.state) {
        "FAILED" -> "这次没生成出来"
        "SKIPPED" -> "没有新消息，已跳过"
        "RUNNING" -> "正在生成…"
        else -> if (slice.newCount > 0) "新增 ${slice.newCount} 条消息" else "这次没有新的内容"
    }

    /** 压成单行 + 截断，避免把多行正文塞进折叠行 */
    fun trim(text: String, max: Int = MAX_CHARS): String {
        val flat = text.replace(Regex("\\s+"), " ").trim()
        if (flat.length <= max) return flat
        return flat.take(max - 1).trimEnd() + "…"
    }
}