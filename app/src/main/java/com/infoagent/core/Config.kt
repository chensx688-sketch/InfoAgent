package com.infoagent.core

import java.net.URI

/**
 * P1-2：接口配置属于「配置领域」，下沉到 core，避免 data 层反向依赖 agent。
 */
data class ApiConfig(
    val baseUrl: String,
    val endpoint: String = "/chat/completions",
    val apiKey: String,
    val model: String,
    val temperature: Double = 0.3,
    /** 简报输出（怎么办/要点/时间线/推荐）用 2048 会被截断，默认给 3072 */
    val maxTokens: Int = 3072,
)

/** §6 URL 校验：强制 HTTPS；HTTP 仅允许 localhost/局域网字面量 */
object EndpointSecurity {

    private val privateHost = Regex("""^(localhost|127\.0\.0\.1|10\.\d+\.\d+\.\d+|192\.168\.\d+\.\d+|172\.(1[6-9]|2\d|3[01])\.\d+\.\d+)$""")

    fun validate(baseUrl: String): String? {
        val trimmed = baseUrl.trim().trimEnd('/')
        if (trimmed.isEmpty()) return "接口地址不能为空"
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return "接口地址格式不正确"
        val scheme = uri.scheme?.lowercase()
        val host = uri.host ?: return "接口地址缺少域名"
        if (scheme == "https") return null
        if (scheme == "http") {
            return if (privateHost.matches(host)) null
            else "出于安全，仅允许 https 或局域网 http 地址"
        }
        return "接口地址必须以 http(s) 开头"
    }
}