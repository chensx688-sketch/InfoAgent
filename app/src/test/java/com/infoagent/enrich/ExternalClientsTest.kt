package com.infoagent.enrich

import com.infoagent.agent.ExternalFacts
import org.json.JSONObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 搜索请求与响应使用离线合成拦截器，无真实网络。
 *
 * 为什么要这么测：这两层是最容易「静默错」的地方——字段名写错、日期对不上、code 不是 200，
 * 都会让简报里出现「查到了但其实是空的」，用户完全看不出来。断言必须落在**拼出来的那句话**上。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExternalClientsTest {

    private val requests = mutableListOf<Request>()
    private val replies = ArrayDeque<Triple<Int, String, String?>>()
    private val client = SearchClient(OkHttpClient.Builder()
        .followRedirects(true).followSslRedirects(true)
        .addInterceptor { chain ->
            requests += chain.request()
            val (code, content, location) = replies.removeFirst()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(code).message("synthetic")
                .apply { if (location != null) header("Location", location) }
                .body(content.toResponseBody("application/json".toMediaType())).build()
        }.build())

    private fun cfg() = requireNotNull(
        SearchCredentialPolicy.bind(EnrichConfig(), "https://search-a.invalid/search", "fake-key-a"),
    )

    @Test
    fun `搜索 401 与 404 都带可读原因（P1-4）`() {
        replies.add(Triple(401, "{}", null))
        val unauthorized = client.searchDetailed(cfg(), "杭州 限行")
        assertNull(unauthorized.line)
        assertTrue("401：${unauthorized.error}", unauthorized.error.orEmpty().contains("401"))

        replies.add(Triple(404, "{}", null))
        val wrongEndpoint = client.searchDetailed(cfg(), "杭州 限行")
        assertNull(wrongEndpoint.line)
        assertTrue("404：${wrongEndpoint.error}", wrongEndpoint.error.orEmpty().contains("404"))
    }

    @Test
    fun `搜索命中时带来源域名`() {
        replies.add(
            json(
                """{"answer":"西湖景区周末不限行，但周边停车位紧张，建议地铁 1 号线龙翔桥站。",
                    "results":[{"title":"杭州西湖出行提示","url":"https://example.gov.cn/tip","content":"..."}]}""",
            ),
        )
        val line = client.search(cfg(), "杭州西湖 周末 限行")
        assertTrue(line!!.contains("不限行"))
        assertTrue("要标来源，用户才能自己核：" + line, line.contains("example.gov.cn"))
    }

    @Test
    fun `搜索 429 时返回 null 而不是半截数据`() {
        replies.add(Triple(429, "{}", null))
        assertNull(client.search(cfg(), "任意查询"))
    }

    @Test
    fun `外部事实拼成 prompt 块时逐行带 -`() {
        assertEquals("", ExternalFacts().toPromptBlock())
        val block = ExternalFacts(lines = listOf("明天杭州 12~19℃", "周末不限行")).toPromptBlock()
        assertEquals("- 明天杭州 12~19℃\n- 周末不限行", block)
    }

    @Test
    fun explicitSearchSendsOnlyTypedQueryAndNoRequestForInvalidConfiguration() {
        val c = client
        assertNull(c.searchDetailed(cfg(), " ").line)
        assertNull(c.searchDetailed(cfg().copy(searchEndpoint = "not a url"), "only my query").line)
        assertNull(c.searchDetailed(cfg().copy(searchKey = ""), "only my query").line)
        assertEquals(0, requests.size)
        replies.add(json("""{"answer":"test reply"}"""))
        assertTrue(c.searchDetailed(cfg(), "only my query").ok)
        val payload = JSONObject(Buffer().apply { requireNotNull(requests.single().body).writeTo(this) }.readUtf8())
        assertEquals("only my query", payload.getString("query"))
        assertEquals(setOf("api_key", "query", "search_depth", "max_results", "include_answer"),
            payload.keys().asSequence().toSet())
    }

    @Test fun oldKeyCannotChangeOriginOrLeaveThroughRedirects() {
        val saved = cfg()
        assertNull(SearchCredentialPolicy.bind(saved, "https://search-b.invalid/lookup", null))
        assertNull(SearchCredentialPolicy.bind(saved, "https://search-a.invalid:444/lookup", null))
        assertNull(SearchCredentialPolicy.bind(saved, "http://search-a.invalid/lookup", "fake-new"))
        assertNull(SearchCredentialPolicy.bind(saved, "https://@search-a.invalid/lookup", "fake-new"))
        assertNull(SearchCredentialPolicy.bind(saved, "https://user:secret@search-a.invalid/", "fake-new"))
        assertNull(SearchCredentialPolicy.bind(saved.copy(searchKeyOrigin = null), saved.searchEndpoint, null))
        assertFalse(client.searchDetailed(saved.copy(searchEndpoint = "https://search-b.invalid"), "test").ok)
        assertEquals(0, requests.size)

        for (code in listOf(307, 308)) {
            replies.add(Triple(code, "{}", "https://search-b.invalid/new"))
            assertFalse(client.searchDetailed(saved, "test").ok)
        }
        assertFalse(client.credentialHttp.followRedirects)
        assertFalse(client.credentialHttp.followSslRedirects)
        assertEquals(listOf("search-a.invalid", "search-a.invalid"), requests.map { it.url.host })
        assertEquals(saved.searchKey, SearchCredentialPolicy.bind(saved, "https://SEARCH-A.invalid:443/next", "")?.searchKey)
        assertEquals("fake-key-b", SearchCredentialPolicy.bind(saved, "https://search-b.invalid/new", "fake-key-b")?.searchKey)
    }

    private fun json(body: String) = Triple(200, body, null)
}
