package com.infoagent.agent

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ModelClientTest {
    private val server = MockWebServer().apply { start() }
    private val client = OpenAiCompatibleClient()
    private val config = ApiConfig(server.url("/v1").toString(), apiKey = "test-only", model = "demo")
    private val input = listOf(ChatMessage("user", "hello"))
    private val valid = """{"choices":[{"message":{"content":"ok"},"finish_reason":"stop"}]}"""

    @After fun close() = server.shutdown()

    @Test fun authFailureDoesNotResendOrExposeBody() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(401).setBody("secret details"))
        server.enqueue(MockResponse().setBody(valid))
        val error = runCatching { client.complete(config, input) {} }.exceptionOrNull()
        assertEquals(401, (error as ApiHttpException).code)
        assertEquals("HTTP 401", error.message)
        assertEquals(1, server.requestCount)
    }

    @Test fun unsupportedParameterSkipsRedundantAttempt() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(400).setBody("use max_completion_tokens instead of max_tokens"))
        server.enqueue(MockResponse().setBody(valid))
        assertEquals("ok", client.complete(config, input).content)
        assertEquals("/v1/chat/completions", server.takeRequest().path)
        val request = JSONObject(server.takeRequest().body.readUtf8())
        assertTrue(request.has("max_completion_tokens"))
        assertFalse(request.has("max_tokens"))
    }

    @Test fun invalidSuccessIsNotBilledTwice() = runBlocking {
        for (body in listOf("not json", """{"choices":[{"message":{"content":null}}]}""")) {
            server.enqueue(MockResponse().setBody(body))
        }
        server.enqueue(MockResponse().setBody(valid))
        repeat(2) {
            assertTrue(runCatching { client.complete(config, input) }.exceptionOrNull() is IOException)
        }
        assertEquals(2, server.requestCount)
    }

    @Test fun streamSkipsNullDeltasAndRejectsTruncation() = runBlocking {
        val data = """
            data: {"choices":[{"delta":{"content":null},"finish_reason":null}]}
            data: {"choices":[{"delta":{"content":"你好"},"finish_reason":null}]}
        """.trimIndent() + "\n"
        server.enqueue(MockResponse().setBody(data + "data: [DONE]\n"))
        server.enqueue(MockResponse().setBody(data))
        server.enqueue(MockResponse().setBody(valid))
        val pieces = mutableListOf<String>()
        assertEquals("你好", client.complete(config, input) { pieces += it }.content)
        assertTrue(runCatching { client.complete(config, input) { pieces += it } }.exceptionOrNull() is IOException)
        assertEquals(listOf("你好", "你好"), pieces)
        assertEquals(2, server.requestCount)
    }

    @Test fun stalledBodyCanBeCancelled() = runBlocking {
        server.enqueue(MockResponse().setBody(valid).setBodyDelay(3, TimeUnit.SECONDS))
        val start = System.nanoTime()
        assertNull(withTimeoutOrNull(450) { client.complete(config, input) })
        assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(2))
    }

    @Test fun scheduledClientDoesNotResendOnUncertainServerFailure() = runBlocking {
        val scheduled = OpenAiCompatibleClient.forScheduledRequests {}
        server.enqueue(MockResponse().setResponseCode(503).setHeader("Retry-After", "0"))
        server.enqueue(MockResponse().setBody(valid))
        val err = runCatching { scheduled.complete(config, input) }.exceptionOrNull()
        assertEquals(503, (err as ApiHttpException).code)
        assertEquals(1, server.requestCount)
    }

    @Test fun scheduledCompatibilityFallbackChecksTheClaimAgainBeforeSending() = runBlocking {
        var checks = 0
        val scheduled = OpenAiCompatibleClient.forScheduledRequests {
            if (++checks > 1) throw CancellationException("schedule changed")
        }
        server.enqueue(MockResponse().setResponseCode(400).setBody("use max_completion_tokens instead of max_tokens"))
        server.enqueue(MockResponse().setBody(valid))
        val err = runCatching { scheduled.complete(config, input) }.exceptionOrNull()
        assertTrue(err is CancellationException)
        assertEquals(2, checks)
        assertEquals(1, server.requestCount)
    }
}
