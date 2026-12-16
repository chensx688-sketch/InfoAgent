package com.infoagent.enrich

import com.infoagent.agent.ExternalFacts
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 天气/搜索客户端：用 MockWebServer 打真实 HTTP 解析路径。
 *
 * 为什么要这么测：这两层是最容易「静默错」的地方——字段名写错、日期对不上、code 不是 200，
 * 都会让简报里出现「查到了但其实是空的」，用户完全看不出来。断言必须落在**拼出来的那句话**上。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExternalClientsTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun cfg() = EnrichConfig(
        searchKey = "sk",
        searchEndpoint = "http://${server.hostName}:${server.port}/search",
    )

    @Test
    fun `搜索 401 与 404 都带可读原因（P1-4）`() {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":"invalid key"}"""))
        val unauthorized = SearchClient().searchDetailed(cfg(), "杭州 限行")
        assertNull(unauthorized.line)
        assertTrue("401：${unauthorized.error}", unauthorized.error.orEmpty().contains("401"))

        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":"not found"}"""))
        val wrongEndpoint = SearchClient().searchDetailed(cfg(), "杭州 限行")
        assertNull(wrongEndpoint.line)
        assertTrue("404：${wrongEndpoint.error}", wrongEndpoint.error.orEmpty().contains("404"))
    }

    @Test
    fun `搜索命中时带来源域名`() {
        server.enqueue(
            json(
                """{"answer":"西湖景区周末不限行，但周边停车位紧张，建议地铁 1 号线龙翔桥站。",
                    "results":[{"title":"杭州西湖出行提示","url":"https://example.gov.cn/tip","content":"..."}]}""",
            ),
        )
        val line = SearchClient().search(cfg(), "杭州西湖 周末 限行")
        assertTrue(line!!.contains("不限行"))
        assertTrue("要标来源，用户才能自己核：" + line, line.contains("example.gov.cn"))
    }

    @Test
    fun `搜索 429 时返回 null 而不是半截数据`() {
        server.enqueue(MockResponse().setResponseCode(429).setBody("""{"error":"rate limited"}"""))
        assertNull(SearchClient().search(cfg(), "任意查询"))
    }

    @Test
    fun `外部事实拼成 prompt 块时逐行带 -`() {
        assertEquals("", ExternalFacts().toPromptBlock())
        val block = ExternalFacts(lines = listOf("明天杭州 12~19℃", "周末不限行")).toPromptBlock()
        assertEquals("- 明天杭州 12~19℃\n- 周末不限行", block)
    }

    @Test
    fun explicitSearchSendsOnlyTypedQueryAndNoRequestForInvalidConfiguration() {
        val c = SearchClient()
        assertNull(c.searchDetailed(cfg(), " ").line)
        assertNull(c.searchDetailed(cfg().copy(searchEndpoint = "not a url"), "only my query").line)
        assertNull(c.searchDetailed(cfg().copy(searchKey = ""), "only my query").line)
        assertEquals(0, server.requestCount)
        server.enqueue(json("""{"answer":"test reply"}"""))
        assertTrue(c.searchDetailed(cfg(), "only my query").ok)
        val payload = JSONObject(requireNotNull(server.takeRequest(1, TimeUnit.SECONDS)).body.readUtf8())
        assertEquals("only my query", payload.getString("query"))
        assertEquals(setOf("api_key", "query", "search_depth", "max_results", "include_answer"),
            payload.keys().asSequence().toSet())
    }

    private fun json(body: String) = MockResponse()
        .setResponseCode(200)
        .setHeader("Content-Type", "application/json")
        .setBody(body)
}