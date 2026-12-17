package com.infoagent.ui.agent

import com.infoagent.agent.ApiConfig
import com.infoagent.agent.OpenAiCompatibleClient
import com.infoagent.data.db.BriefSliceEntity
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class, manifest = Config.NONE)
class BriefFollowupWireTest {
    private enum class Change { ROUTE, SLICE, CLEAR, NONE }

    private suspend fun tryCompatibility(change: Change) {
        val approvedSlice = BriefSliceEntity(id = 1, bizDate = "2026-12-17", seq = 1, trigger = "MANUAL",
            fromTs = 1, toTs = 2, payloadJson = "PRIVATE_BODY", state = "OK", createdAt = 1)
        var slice = approvedSlice
        var config = ApiConfig("https://old.invalid", apiKey = "synthetic", model = "old")
        var generation = 0L
        val sent = mutableListOf<Pair<String, String>>()
        val transport = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .addInterceptor { chain ->
                val request = chain.request()
                val buffer = Buffer()
                requireNotNull(request.body).writeTo(buffer)
                sent += request.url.toString() to buffer.readUtf8()
                val code = if (sent.size == 1) {
                    when (change) {
                        Change.ROUTE -> config = config.copy(endpoint = "/new-account")
                        Change.SLICE -> slice = slice.copy(payloadJson = "NEW_PRIVATE_BODY")
                        Change.CLEAR -> generation++
                        Change.NONE -> Unit
                    }
                    400
                } else 200
                val json = if (code == 400) """{"error":"unsupported response_format"}"""
                    else """{"choices":[{"message":{"content":"答复"}}]}"""
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("fixture")
                    .body(json.toResponseBody("application/json".toMediaType())).build()
            }.build()
        var records = 0
        val service = BriefFollowup({ config }, { slice }, { "已知摘要" },
            OpenAiCompatibleClient(transport, transportRetry = false), { true }, { _, _ -> records++ },
            generation = { generation })
        val result = runCatching { service.ask(approvedSlice, requireNotNull(service.destination()), "本次问题") }
        if (change == Change.NONE) {
            assertEquals("答复", result.getOrThrow())
            assertEquals(2, sent.size)
            assertEquals(1, records)
        } else {
            assertTrue(result.isFailure)
            assertEquals(1, sent.size)
            assertEquals(0, records)
        }
        assertTrue(sent.all { (url, body) ->
            url == "https://old.invalid/chat/completions" &&
                body.contains("已知摘要") && body.contains("本次问题") && !body.contains("PRIVATE_BODY")
        })
    }

    @Test fun aChangedSelectedRouteStopsTheCompatibilityVariant() = runBlocking { tryCompatibility(Change.ROUTE) }
    @Test fun aReplacedSliceStopsTheCompatibilityVariant() = runBlocking { tryCompatibility(Change.SLICE) }
    @Test fun aClearGenerationChangeStopsTheCompatibilityVariant() = runBlocking { tryCompatibility(Change.CLEAR) }
    @Test fun unchangedApprovalPermitsTheSameCompatibleEndpoint() = runBlocking { tryCompatibility(Change.NONE) }
}
