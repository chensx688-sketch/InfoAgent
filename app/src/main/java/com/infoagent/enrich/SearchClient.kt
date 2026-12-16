package com.infoagent.enrich

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/**
 * 网页搜索客户端（默认 Tavily；接口是「POST JSON 带 api_key」这一族的服务都能配）。
 *
 * 用途不是「让模型显得渊博」，而是查那些**模型不可能知道、但会直接影响决策**的事实：
 * 某地周末限行规则、某景区/场馆开放时间、某公司是做什么的、某条政策有没有生效。
 */
class SearchClient(private val http: OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
    .readTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
    .callTimeout(12, java.util.concurrent.TimeUnit.SECONDS)
    .build()) {

    internal val credentialHttp = http.newBuilder().followRedirects(false).followSslRedirects(false).build()

    /** 一条查询 → 一句话摘要（带来源域名，方便用户自己核） */
    fun search(cfg: EnrichConfig, query: String): String? = searchDetailed(cfg, query).line

    /** 同 [search]，但失败时带回可读原因（P1-4） */
    fun searchDetailed(cfg: EnrichConfig, query: String): SearchResult {
        if (query.isBlank()) return SearchResult(error = "搜索词为空")
        if (cfg.searchKey.isBlank()) return SearchResult(error = "请先填写搜索 Key")
        val endpoint = SearchCredentialPolicy.endpoint(cfg.searchEndpoint)
            ?: return SearchResult(error = "搜索接口地址无效")
        if (!SearchCredentialPolicy.authorized(cfg, endpoint)) return SearchResult(error = "此服务需要重新填写搜索 Key")
        val payload = JSONObject()
            .put("api_key", cfg.searchKey)
            .put("query", query)
            .put("search_depth", "basic")
            .put("max_results", 3)
            .put("include_answer", true)
        val req = Request.Builder()
            .url(endpoint)
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
            .build()
        return try {
            credentialHttp.newCall(req).execute().use { resp ->
                if (resp.code in 300..399) return SearchResult(error = "搜索服务返回跳转，未转发密钥")
                if (!resp.isSuccessful) return SearchResult(error = describeHttp(resp.code))
                val body = resp.body?.string().orEmpty()
                if (body.isBlank()) return SearchResult(error = "搜索接口返回空响应")
                val json = runCatching { JSONObject(body) }.getOrNull()
                    ?: return SearchResult(error = "搜索接口返回不是 JSON")
                val answer = json.optString("answer").take(200)
                val results = json.optJSONArray("results")
                val top = results?.optJSONObject(0)
                val title = top?.optString("title").orEmpty().take(60)
                val snippet = top?.optString("content").orEmpty().replace("\n", " ").take(140)
                val domain = top?.optString("url").orEmpty()
                    .substringAfter("://").substringBefore("/").removePrefix("www.")
                val core = answer.ifBlank { listOf(title, snippet).filter { it.isNotBlank() }.joinToString("：") }
                if (core.isBlank()) {
                    SearchResult(error = "没有搜到「$query」的结果")
                } else {
                    SearchResult(
                        line = "搜「$query」：$core" + if (domain.isNotBlank()) "（来源 $domain）" else "",
                    )
                }
            }
        } catch (e: Exception) {
            SearchResult(error = describeThrowable(e))
        }
    }
}