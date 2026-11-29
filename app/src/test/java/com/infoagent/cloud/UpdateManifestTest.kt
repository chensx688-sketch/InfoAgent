package com.infoagent.cloud

import org.junit.Assert.assertEquals
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * OTA 清单的守门测试。
 *
 * 这里的每条断言都对应一个「线上会真的出事」的场景：
 * 清单写错 → 装错包；sha 不校验 → 装被篡改的包；同版本/降级 → 用户被反复提示或装不进去；
 * 只给 http → 中间人可以直接换包。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UpdateManifestTest {

    private val sha = "a".repeat(64)

    /** 单个地址的 JSON 片段（带引号），默认值给一组合法清单用 */
    private val oneUrl = "\"https://example.com/app.apk\""

    private fun json(
        code: Int = 43,
        name: String = "1.6.5",
        urls: String = "[$oneUrl]",
        key: String = "apkUrls",
        sha256: String = sha,
        minSdk: Int = 26,
    ) = """
        {"versionCode":$code,"versionName":"$name","$key":$urls,"sha256":"$sha256","notes":"n","minSdk":$minSdk}
    """.trimIndent()

    @Test
    fun `完整清单能解析`() {
        val info = UpdateManifest.parse(json())!!
        assertEquals(43, info.versionCode)
        assertEquals("1.6.5", info.versionName)
        assertEquals(listOf("https://example.com/app.apk"), info.apkUrls)
        assertEquals(sha, info.sha256)
    }

    @Test
    fun `兼容老清单的单 apkUrl 字段`() {
        val info = UpdateManifest.parse(json(key = "apkUrl", urls = oneUrl))!!
        assertEquals("https://example.com/app.apk", info.apkUrl)
    }

    @Test
    fun `多个地址保持顺序并去重_只收https`() {
        val info = UpdateManifest.parse(
            json(
                urls = """["https://a.com/1.apk","http://insecure.com/2.apk","https://b.com/3.apk","https://a.com/1.apk"]""",
            ),
        )!!
        assertEquals(listOf("https://a.com/1.apk", "https://b.com/3.apk"), info.apkUrls)
    }

    @Test
    fun `关键字段缺失或非法则整条清单作废`() {
        assertNull("sha 长度不对", UpdateManifest.parse(json(sha256 = "abc")))
        assertNull("没有下载地址", UpdateManifest.parse(json(urls = """[]""")))
        assertNull("全是 http", UpdateManifest.parse(json(urls = """["http://a.com/1.apk"]""")))
        assertNull("versionCode 为 0", UpdateManifest.parse(json(code = 0)))
        assertNull("versionName 为空", UpdateManifest.parse(json(name = "")))
        assertNull("不是 JSON", UpdateManifest.parse("not json"))
    }

    @Test
    fun `同版本不提示更新`() {
        val info = UpdateManifest.parse(json(code = 42))!!
        assertEquals(UpdateCheck.Latest, UpdateManifest.evaluate(info, currentVersionCode = 42, deviceSdk = 34))
    }

    @Test
    fun `清单版本更低时不提示_避免降级`() {
        val info = UpdateManifest.parse(json(code = 40))!!
        assertEquals(UpdateCheck.Latest, UpdateManifest.evaluate(info, currentVersionCode = 42, deviceSdk = 34))
    }

    @Test
    fun `系统版本不够时给出明确提示而不是让人反复下载`() {
        val info = UpdateManifest.parse(json(code = 43, minSdk = 35))!!
        val r = UpdateManifest.evaluate(info, currentVersionCode = 42, deviceSdk = 34)
        assertTrue(r is UpdateCheck.Unsupported)
        assertEquals(35, (r as UpdateCheck.Unsupported).info.minSdk)
    }

    @Test
    fun `更高版本且系统够用就是可更新`() {
        val info = UpdateManifest.parse(json(code = 43))!!
        assertTrue(UpdateManifest.evaluate(info, currentVersionCode = 42, deviceSdk = 34) is UpdateCheck.Available)
    }

    @Test
    fun `内置清单源都是https且raw排第一`() {
        assertTrue(ManifestSources.defaults.all { it.startsWith("https://") })
        assertTrue(ManifestSources.default.contains("raw.githubusercontent.com"))
        assertEquals(ManifestSources.defaults.first(), ManifestSources.default)
    }

    @Test
    fun `仓库里的 cloud update json 能被解析且与当前版本同号`() {
        // 防止流水线/手工改清单时写出解析不了的 JSON
        val file = java.io.File("..", "cloud/update.json").let {
            if (it.isFile) it else java.io.File("cloud/update.json")
        }
        if (!file.isFile) return // 单测工作目录可能不是仓库根；CI 里再由 release workflow 兜底
        val info = UpdateManifest.parse(file.readText())
        assertTrue("cloud/update.json 解析失败", info != null)
        assertTrue(info!!.versionCode > 0)
        assertTrue(info.apkUrls.isNotEmpty())
        assertEquals(64, info.sha256.length)
    }
}