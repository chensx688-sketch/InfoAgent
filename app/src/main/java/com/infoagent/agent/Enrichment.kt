package com.infoagent.agent

/**
 * 「查证层」抽象（P1-1：接口放在调用方 agent 包，enrich 只做实现，
 * 依赖方向变成 enrich → agent，不再 agent ⇄ enrich 双向依赖）。
 *
 * 设计原则：
 * 1) 只用用户自己的 key（和风天气 / 搜索服务），配额归用户；
 * 2) 查不到就什么都不说，绝不伪造（[ExternalFacts.ok] 为 false 时 prompt 不出现外部信息）；
 * 3) 结果落库缓存，避免连点「补一份」烧额度。
 */
interface Enricher {
    suspend fun enrich(
        client: AgentClient?,
        config: ApiConfig?,
        wechatLines: String,
        bizDate: String,
    ): ExternalFacts
}

/**
 * 查到的外部事实。
 *
 * [lines] 里每一行都是**可以直接写进简报的句子**（已包含地点与时间），
 * 这样模型只需要引用、不需要再加工数字，减少编造空间。
 */
data class ExternalFacts(
    val lines: List<String> = emptyList(),
    val ok: Boolean = false,
    /** 出问题的原因（给 UI/日志用，不进 prompt） */
    val error: String? = null,
    val fromCache: Boolean = false,
) {
    val isEmpty: Boolean get() = lines.isEmpty()

    fun toPromptBlock(): String = if (lines.isEmpty()) "" else lines.joinToString("\n") { "- $it" }
}