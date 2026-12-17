package com.infoagent.agent

import com.infoagent.data.db.AiConversationPrivacy
import com.infoagent.data.db.AiConversationPrivacy.WirePermit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ensureActive
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

/** P1-2：配置模型下沉到 core；保留别名，agent 内现有代码无需改 import */
typealias ApiConfig = com.infoagent.core.ApiConfig
typealias EndpointSecurity = com.infoagent.core.EndpointSecurity

data class ChatMessage(val role: String, val content: String)

data class ChatResult(
    val content: String,
    val tokensIn: Long = 0,
    val tokensOut: Long = 0,
    /**
     * 服务端给的结束原因：stop=正常结束，length=**被 max_tokens 截断**。
     *
     * 为什么要单独记录：截断和「模型不肯按 JSON 回答」在用户看来都是「解析失败」，
     * 但处理方式完全不同——前者加长重试就能救回来，后者重试一百次也一样。
     */
    val finishReason: String? = null,
)

interface AgentClient {
    /** 非流式补全；[onDelta] 不为 null 时尝试流式增量回调（失败则整体回退非流式） */
    suspend fun complete(config: ApiConfig, messages: List<ChatMessage>, onDelta: ((String) -> Unit)? = null): ChatResult
    fun cancel()
}

/** 对外只给状态码，兼容性判断在客户端内部处理，避免接口回显密钥或聊天正文。 */
class ApiHttpException(val code: Int, message: String, internal val detail: String = "") : IOException(message) {
    // Set only by the concrete transport after it observes an actual rejected response.
    internal var rejectedAttempt: WirePermit? = null
}

/**
 * OpenAI 兼容客户端（§8.1）：SSE 流式；event-only 空 data 帧丢弃（D14）；
 * 60s 超时；仅对 429/5xx/网络异常重试一次并退避。
 */
class OpenAiCompatibleClient(
    private val http: OkHttpClient = SHARED_HTTP,
    private val transportRetry: Boolean = true,
    private val beforeRequest: suspend () -> Unit = {},
) : AgentClient {

    companion object {
        /** C4：进程内共享连接池，避免每个 Worker 新建 OkHttpClient */
        val SHARED_HTTP: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .callTimeout(120, TimeUnit.SECONDS)
                .connectTimeout(30, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                // All provider retries must cross the explicit authorization guard again.
                .retryOnConnectionFailure(false)
                // A provider redirect is not permission to resend personal prompt data to another address.
                .followRedirects(false)
                .followSslRedirects(false)
                .writeTimeout(30, TimeUnit.SECONDS)
                .build()
        }

        // Automatic scheduled work must not retransmit a POST with an unknown remote outcome.
        private val scheduledHttp by lazy {
            SHARED_HTTP.newBuilder().retryOnConnectionFailure(false)
                .followRedirects(false).followSslRedirects(false).build()
        }

        /** No opaque POST replay inside OkHttp for background notification content. */
        internal fun forAutoMemoRequests(): OpenAiCompatibleClient =
            OpenAiCompatibleClient(scheduledHttp, transportRetry = false)

        internal fun forScheduledRequests(beforeRequest: suspend () -> Unit): OpenAiCompatibleClient =
            OpenAiCompatibleClient(scheduledHttp, transportRetry = false, beforeRequest = beforeRequest)
    }

    /** 取消交给协程取消（await 已注册 invokeOnCancellation），不再用共享的可变字段 */
    override fun cancel() = Unit

    override suspend fun complete(
        config: ApiConfig,
        messages: List<ChatMessage>,
        onDelta: ((String) -> Unit)?,
    ): ChatResult {
        if (onDelta != null) {
            var received = false
            try {
                return stream(config, messages) { piece ->
                    received = true
                    onDelta(piece)
                } // 流式成功直接返回
            } catch (e: IOException) {
                // C5：已经吐字后失败不再回退非流式，否则半截流 + 完整结果会叠加
                if (e is AiConversationPrivacy.Revoked || e is MessageWireSources.Changed || received || (e is ApiHttpException && e.code !in setOf(400, 406, 415, 422)) ||
                    (!transportRetry && e !is ApiHttpException)
                ) throw e
                if (e is ApiHttpException && ProviderCompatibilityRejection.matches(
                        e.detail, setOf("response_format", "stream_options", "max_tokens"),
                    )
                ) {
                    e.rejectedAttempt?.settleCompatibilityRejection()
                }
            }
        }
        return nonStreaming(config, messages)
    }

    private fun endpointUrl(config: ApiConfig): String {
        val base = config.baseUrl.trim().trimEnd('/')
        val path = config.endpoint.trim()
        // C7：baseUrl 已经写到 /chat/completions 时不再重复拼接
        if (base.endsWith("/chat/completions") || base.endsWith("/v1/chat/completions")) return base
        return if (path.startsWith("/")) "$base$path" else "$base/$path"
    }

    private fun requestBody(
        config: ApiConfig,
        messages: List<ChatMessage>,
        stream: Boolean,
        jsonMode: Boolean = true,
        maxTokensKey: String = "max_tokens",
    ): String {
        val arr = JSONArray()
        messages.forEach { m ->
            arr.put(JSONObject().put("role", m.role).put("content", m.content))
        }
        val body = JSONObject()
            .put("model", config.model)
            .put("messages", arr)
            .put("temperature", config.temperature)
            .put(maxTokensKey, config.maxTokens)
            .put("stream", stream)
        // C7：部分兼容端点不认 response_format，400 时由上层的变体重试兜底
        if (jsonMode) body.put("response_format", JSONObject().put("type", "json_object"))
        if (stream) body.put("stream_options", JSONObject().put("include_usage", true))
        return body.toString()
    }

    private val guardedHttp: OkHttpClient by lazy {
        val check = okhttp3.Interceptor { chain ->
            chain.request().tag(WirePermit::class.java)?.ensure()
            chain.proceed(chain.request())
        }
        // Application guard runs before connecting; network guard runs before writing headers.
        http.newBuilder().apply {
            interceptors().add(0, check)
            networkInterceptors().add(0, check)
            retryOnConnectionFailure(false)
        }.build()
    }

    private fun buildRequest(config: ApiConfig, body: String, permit: WirePermit?): Request {
        val payload = body.toRequestBody("application/json".toMediaType())
        val requestBody = if (transportRetry && permit == null) payload else object : okhttp3.RequestBody() {
            override fun contentType() = payload.contentType()
            override fun contentLength() = payload.contentLength()
            // Also prevent automatic OkHttp follow-ups such as an HTTP 503 with Retry-After: 0.
            override fun isOneShot() = true
            override fun writeTo(sink: okio.BufferedSink) {
                permit?.beginBodyWrite()
                payload.writeTo(sink)
                permit?.ensure()
            }
        }
        return Request.Builder()
            .url(endpointUrl(config))
            .addHeader("Authorization", "Bearer ${config.apiKey}")
            .addHeader("Content-Type", "application/json")
            .post(requestBody)
            .tag(WirePermit::class.java, permit)
            .build()
    }

    /** 粗略估算：中文约 1.5 字/token，英文偏差可接受；只用于「端点不给 usage」时的预算兜底 */
    private fun estimateTokens(chars: Int): Long = (chars * 2L / 3).coerceAtLeast(1)

    private suspend fun nonStreaming(config: ApiConfig, messages: List<ChatMessage>): ChatResult {
        // C7 兼容链：标准 → 去掉 response_format → 换 max_completion_tokens；仅 400 时降级
        val variants = listOf(
            true to "max_tokens",
            false to "max_tokens",
            false to "max_completion_tokens",
        )
        var last: java.io.IOException? = null
        var needsCompletionTokens = false
        variants.forEachIndexed { index, (jsonMode, maxKey) ->
            if (needsCompletionTokens && maxKey == "max_tokens") return@forEachIndexed
            val body = requestBody(config, messages, stream = false, jsonMode = jsonMode, maxTokensKey = maxKey)
            try {
                val r = executeWithRetry(config, body)
                // P3-4：端点不返回 usage 时按字符数估算，避免预算统计恒为 0
                val promptChars = messages.sumOf { it.content.length }
                return r.copy(
                    tokensIn = if (r.tokensIn > 0L) r.tokensIn else estimateTokens(promptChars),
                    tokensOut = if (r.tokensOut > 0L) r.tokensOut else estimateTokens(r.content.length),
                )
            } catch (e: ApiHttpException) {
                last = e
                // A6：上下文超限也是 400，但重发同样的超长 prompt 三次毫无意义
                val body = e.detail.lowercase()
                if (e.code == 400 && maxKey == "max_tokens" && "max_tokens" in body &&
                    ("max_completion_tokens" in body || "unsupported" in body || "unknown parameter" in body)
                ) {
                    if (ProviderCompatibilityRejection.matches(e.detail, setOf(maxKey))) {
                        e.rejectedAttempt?.settleCompatibilityRejection()
                    }
                    needsCompletionTokens = true
                    return@forEachIndexed
                }
                if (e.code == 400 && listOf("context length", "context_length", "context window", "too long", "token limit", "上下文").any { body.contains(it) }) {
                    throw java.io.IOException("素材过长：超出模型上下文限制，请缩短素材或换更大上下文模型")
                }
                if (e.code != 400 || index == variants.lastIndex) throw e
                val sentOptions = if (jsonMode) setOf(maxKey, "response_format") else setOf(maxKey)
                if (ProviderCompatibilityRejection.matches(e.detail, sentOptions)) {
                    e.rejectedAttempt?.settleCompatibilityRejection()
                }
            }
        }
        throw last ?: java.io.IOException("请求失败")
    }

    /** C6：只对 429/5xx/网络异常重试一次，并做 400ms 退避；401/403 之类立即失败 */
    private suspend fun executeWithRetry(config: ApiConfig, body: String): ChatResult {
        if (!transportRetry) return executeOnce(config, body)
        var attempt = 0
        while (true) {
            try {
                return executeOnce(config, body)
            } catch (e: ApiHttpException) {
                val retriable = e.code == 429 || e.code >= 500
                if (!retriable || attempt >= 1) throw e
            } catch (e: InvalidModelResponse) {
                throw e
            } catch (e: java.io.IOException) {
                if (e is AiConversationPrivacy.Revoked || e is MessageWireSources.Changed || attempt >= 1) throw e
            }
            attempt++
            kotlinx.coroutines.delay(400L * attempt)
        }
    }

    private suspend fun executeOnce(config: ApiConfig, body: String): ChatResult {
        beforeRequest()
        ModelWireGuard.ensureIfScoped()
        com.infoagent.data.db.StoredContentEpoch.ensureIfScoped()
        val permit = ModelWireGuard.permit()
        val call = (if (permit == null) http else guardedHttp).newCall(buildRequest(config, body, permit))
        return call.readResponse(permit) { r ->
            if (!r.isSuccessful) {
                val detail = if (r.code == 400) runCatching { r.peekBody(2048).string() }.getOrDefault("") else ""
                throw ApiHttpException(r.code, "HTTP ${r.code}", detail).also { it.rejectedAttempt = permit }
            }
            val text = r.body?.string().orEmpty()
            val obj = runCatching { JSONObject(text) }.getOrElse { throw InvalidModelResponse("响应非 JSON") }
            val choice = obj.optJSONArray("choices")?.optJSONObject(0)
            val content = choice?.optJSONObject("message")?.opt("content") as? String ?: ""
            if (content.isBlank() && choice?.optString("finish_reason") != "length") {
                throw InvalidModelResponse("模型未返回可用正文")
            }
            val usage = obj.optJSONObject("usage")
            ChatResult(
                content = content,
                tokensIn = usage?.optLong("prompt_tokens") ?: 0,
                tokensOut = usage?.optLong("completion_tokens") ?: 0,
                finishReason = (choice?.opt("finish_reason") as? String)?.takeIf { it.isNotBlank() },
            )
        }
    }

    private suspend fun stream(config: ApiConfig, messages: List<ChatMessage>, onDelta: (String) -> Unit): ChatResult {
        val body = requestBody(config, messages, stream = true)
        beforeRequest()
        ModelWireGuard.ensureIfScoped()
        com.infoagent.data.db.StoredContentEpoch.ensureIfScoped()
        val permit = ModelWireGuard.permit()
        val call = (if (permit == null) http else guardedHttp).newCall(buildRequest(config, body, permit))
        return call.readResponse(permit) { r ->
            if (!r.isSuccessful) {
                val detail = if (r.code in setOf(400, 406, 415, 422)) {
                    runCatching { r.peekBody(2048).string() }.getOrDefault("")
                } else ""
                throw ApiHttpException(r.code, "HTTP ${r.code}", detail).also { it.rejectedAttempt = permit }
            }
            val source = r.body?.source() ?: throw IOException("空响应体")
            val buffer = StringBuilder()
            var tokensOut = 0L
            var tokensIn = 0L
            var finish: String? = null
            var done = false
            while (true) {
                val line = source.readUtf8Line() ?: break
                if (line.isEmpty() || !line.startsWith("data:")) continue // 丢弃 event-only/注释帧（D14）
                val payload = line.removePrefix("data:").trim()
                if (payload.isEmpty()) continue
                if (payload == "[DONE]") {
                    done = true
                    break
                }
                val chunk = runCatching { JSONObject(payload) }.getOrNull()
                    ?: throw InvalidModelResponse("流式数据格式错误")
                if (chunk.has("error") && !chunk.isNull("error")) throw InvalidModelResponse("流式接口返回错误")
                chunk.optJSONObject("usage")?.let { u ->
                    tokensIn = u.optLong("prompt_tokens", tokensIn)
                    tokensOut = u.optLong("completion_tokens", tokensOut)
                }
                val choice = chunk.optJSONArray("choices")?.optJSONObject(0)
                (choice?.opt("finish_reason") as? String)?.takeIf { it.isNotBlank() }?.let { finish = it }
                val delta = choice?.optJSONObject("delta")
                val piece = delta?.opt("content") as? String ?: ""
                if (piece.isNotEmpty()) {
                    buffer.append(piece)
                    onDelta(piece)
                }
            }
            if (buffer.isBlank()) throw InvalidModelResponse("流式接口未返回正文")
            if (!done && finish == null) throw InvalidModelResponse("流式连接提前断开")
            // P3-4：流式端点常不返回 usage（依赖 stream_options.include_usage），按字符估算兜底
            val promptChars = messages.sumOf { it.content.length }
            ChatResult(
                buffer.toString(),
                if (tokensIn > 0L) tokensIn else estimateTokens(promptChars),
                if (tokensOut > 0L) tokensOut else estimateTokens(buffer.length),
                finish,
            )
        }
    }
}

private class InvalidModelResponse(message: String) : IOException(message)

/** 读取正文也在 OkHttp 线程完成，超时或用户取消时可中断卡住的流式读取。 */
private suspend fun <T> Call.readResponse(permit: WirePermit?, read: (Response) -> T): T {
    val response = CompletableDeferred<T>()
    try {
        val context = coroutineContext
        if (permit != null) permit.cancel = ::cancel
        ModelWireGuard.enqueue(permit) {
            context.ensureActive()
            enqueue(object : okhttp3.Callback {
                override fun onFailure(call: Call, e: IOException) {
                    val failure = runCatching { permit?.ensure() }.exceptionOrNull() ?: e
                    response.completeExceptionally(failure)
                }

                override fun onResponse(call: Call, incoming: Response) {
                    if (response.isCancelled) incoming.close()
                    else runCatching { incoming.use { permit?.ensure(); read(it) } }
                        .fold(response::complete, response::completeExceptionally)
                }
            })
        }
        return response.await().also { permit?.ensure() }
    } finally {
        permit?.release()
        if (!response.isCompleted) {
            response.cancel()
            cancel()
        }
    }
}
