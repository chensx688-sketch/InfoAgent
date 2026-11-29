package com.infoagent.cloud

import java.io.File
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 云端更新/上报的协议边界：清单校验、HTTP 错误、Gist/Webhook 请求形状 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CloudModulesTest {

    private lateinit var server: MockWebServer

    private fun json(s: String) = MockResponse()
        .setHeader("Content-Type", "application/json")
        .setBody(s)

    private val valid = """
        {"versionCode":38,"versionName":"1.6.0","apkUrl":"https://example.com/app.apk",
         "sha256":"${"a".repeat(64)}","notes":"修复","minSdk":26}
    """.trimIndent()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `清单解析与版本比较`() {
        val info = UpdateManifest.parse(valid)
        assertEquals(38, info?.versionCode)
        assertEquals("1.6.0", info?.versionName)
        assertNull("sha 不是 64 位 hex 应拒绝", UpdateManifest.parse(valid.replace("a".repeat(64), "xyz")))
        assertNull(UpdateManifest.parse("""{"versionCode":1}"""))
    }

    @Test
    fun `检查更新区分有新版本与已是最新`() = runBlocking {
        server.enqueue(json(valid))
        val available = UpdateChecker().check(server.url("/update.json").toString(), currentVersionCode = 37)
        assertTrue(available is UpdateCheck.Available)

        server.enqueue(json(valid))
        val latest = UpdateChecker().check(server.url("/update.json").toString(), currentVersionCode = 38)
        assertEquals(UpdateCheck.Latest, latest)
    }

    @Test
    fun `清单 500 返回可读失败`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(500))
        val r = UpdateChecker().check(server.url("/update.json").toString(), 1)
        assertTrue(r is UpdateCheck.Failed)
        assertTrue((r as UpdateCheck.Failed).reason.contains("500"))
    }

    @Test
    fun `SHA 校验能识别篡改`() {
        val f = File.createTempFile("apk", ".bin").apply { writeText("hello") }
        try {
            val updater = ApkUpdater(org.robolectric.RuntimeEnvironment.getApplication())
            assertTrue(updater.verifySha(f, "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824"))
            assertFalse(updater.verifySha(f, "0".repeat(64)))
        } finally {
            f.delete()
        }
    }

    @Test
    fun `Webhook 上报带 JSON 与 Bearer`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(204))
        val cfg = ReportConfig(ReportMode.WEBHOOK, server.url("/hook").toString(), "", "tok")
        val result = HealthReporter().report(cfg, snapshot())
        assertTrue(result.isSuccess)
        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertTrue(req.body.readUtf8().contains("\"listenerConnected\":true"))
        assertEquals("Bearer tok", req.getHeader("Authorization"))
    }

    @Test
    fun `Gist 上报走 PATCH 并带 token`() = runBlocking {
        server.enqueue(json("""{"id":"abc"}"""))
        val cfg = ReportConfig(ReportMode.GIST, "", "abc", "ghp_x")
        val reporter = HealthReporter(gistApiBase = server.url("/").toString())
        val result = reporter.report(cfg, snapshot())
        assertTrue("Gist 上报应成功：${result.exceptionOrNull()}", result.isSuccess)
        val req = server.takeRequest()
        assertEquals("PATCH", req.method)
        assertEquals("/gists/abc", req.path)
        assertEquals("Bearer ghp_x", req.getHeader("Authorization"))
        assertTrue(req.body.readUtf8().contains("infoagent-status.json"))
    }

    @Test
    fun `源记忆优先上次成功并冷却失败源`() {
        val ctx = org.robolectric.RuntimeEnvironment.getApplication()
        ctx.getSharedPreferences("ota_sources", android.content.Context.MODE_PRIVATE).edit().clear().commit()
        SourceHealth.markOk(ctx, "https://b", "manifest")
        assertEquals("上次成功的排第一", listOf("https://b", "https://a"), SourceHealth.order(ctx, listOf("https://a", "https://b"), "manifest"))
        SourceHealth.markFail(ctx, "https://a", "manifest")
        assertEquals("失败源进冷却，但仍在列表末尾", listOf("https://b", "https://a"), SourceHealth.order(ctx, listOf("https://a", "https://b"), "manifest"))
        SourceHealth.markFail(ctx, "https://b", "manifest")
        assertEquals("都冷却时保持稳定顺序", 2, SourceHealth.order(ctx, listOf("https://a", "https://b"), "manifest").size)
    }

    @Test
    fun `未配置上报方式时明确失败`() = runBlocking {
        val r = HealthReporter().report(ReportConfig(ReportMode.NONE, "", "", ""), snapshot())
        assertTrue(r.isFailure)
        assertTrue(r.exceptionOrNull()?.message.orEmpty().contains("未配置"))
    }

    private fun snapshot() = HealthSnapshot(
        versionName = "1.6.0",
        versionCode = 38,
        listenerConnected = true,
        connectedAt = 1L,
        lastIngestAt = 2L,
        lastOutcome = "messages:1",
        todayMessages = 3L,
        generatedAt = 4L,
    )
}
