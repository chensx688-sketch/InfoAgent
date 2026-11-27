package com.infoagent.enrich

/**
 * P1-1：接口已上移到 agent 包（调用方）；这里保留别名，
 * ContextEnricher 与测试仍可写 `: Enricher`，但依赖方向是 enrich → agent。
 */
typealias Enricher = com.infoagent.agent.Enricher

/** 配置来源抽象：真机是 DataStore + Keystore，测试里给内存实现 */
interface EnrichConfigSource {
    suspend fun enabled(): Boolean
    suspend fun load(): EnrichConfig
}