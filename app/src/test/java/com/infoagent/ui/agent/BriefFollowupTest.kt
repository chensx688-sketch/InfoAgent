package com.infoagent.ui.agent

import com.infoagent.agent.AgentClient
import com.infoagent.agent.ApiConfig
import com.infoagent.agent.ChatMessage
import com.infoagent.agent.ChatResult
import com.infoagent.data.db.BriefSliceEntity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class BriefFollowupTest {
    private val one = BriefSliceEntity(id = 1, bizDate = "2026-12-17", seq = 1, trigger = "MANUAL",
        fromTs = 1, toTs = 2, payloadJson = "PRIVATE_JSON", state = "OK", createdAt = 100,
        contextJson = "PRIVATE_CONTEXT")
    private val two = one.copy(id = 2, seq = 2)
    private var active = one
    private var config = ApiConfig("https://example.invalid/v1", apiKey = "SYNTHETIC", model = "fixture")
    private var generation = 0L
    private val requests = mutableListOf<List<ChatMessage>>()
    private var reply: suspend () -> ChatResult = { ChatResult("答复") }
    private val service = BriefFollowup({ config }, { active.takeIf { a -> a.id == it } },
        { "摘要 ${it.id}" }, object : AgentClient {
            override suspend fun complete(config: ApiConfig, messages: List<ChatMessage>,
                onDelta: ((String) -> Unit)?): ChatResult {
                requests += messages
                return reply()
            }
            override fun cancel() = Unit
        }, { true }, { _, _ -> }, generation = { generation })

    @Test fun summaryOnlyAndExactSlice() = runBlocking {
        val approved = service.destination()!!
        assertEquals("答复", service.ask(one, approved, "做什么"))
        assertTrue(requests.single().last().content.contains("摘要 1"))
        assertFalse(requests.single().last().content.contains("PRIVATE"))
        assertTrue(runCatching { service.ask(two, approved, "做什么") }.isFailure)
        active = two
        config = config.copy(baseUrl = "https://different.invalid")
        assertTrue(runCatching { service.ask(two, approved, "做什么") }.isFailure)
        assertEquals(1, requests.size)
    }

    @Test fun simultaneousAndRewrittenSliceCannotAcceptOldReply() = runBlocking {
        val approved = service.destination()!!
        val inRequest = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<ChatResult>()
        reply = { inRequest.complete(Unit); finish.await() }
        val first = async { runCatching { service.ask(one, approved, "做什么") } }
        inRequest.await()
        assertTrue(runCatching { service.ask(one, approved, "第二次") }.isFailure)
        active = one.copy(createdAt = 101)
        finish.complete(ChatResult("过时"))
        assertTrue(first.await().isFailure)
        assertEquals(1, requests.size)
    }

    @Test fun rejectsEndpointChangeOnSameHostAndOldReplyAfterClear() = runBlocking<Unit> {
        val approved = service.destination()!!
        config = config.copy(endpoint = "/another/account")
        assertTrue(runCatching { service.ask(one, approved, "测试") }.isFailure)
        assertTrue(requests.isEmpty())
        val reopened = service.destination()!!
        reply = {
            generation++
            ChatResult("旧结果，即便简报 ID、时间和内容全相同也不能显示")
        }
        assertTrue(runCatching { service.ask(one, reopened, "测试") }.isFailure)
        assertEquals(1, requests.size)
    }

}
