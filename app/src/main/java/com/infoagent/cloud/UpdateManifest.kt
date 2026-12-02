package com.infoagent.cloud

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

/**
 * 云端更新清单（托管在仓库 `cloud/update.json`，指向 GitHub Release 资产）。
 *
 * [apkUrls] 是**有序回退列表**：国内直连 github.com 的 release 资产经常被掐，
 * 所以清单里可以同时给「直连 + 加速前缀」多个地址，下载时按顺序试。
 */
data class UpdateInfo(
    val versionCode: Int,
    val versionName: String,
    val apkUrls: List<String>,
    val sha256: String,
    val notes: String,
    val minSdk: Int,
    /** 清单声明「本版换了签名」：老用户装不上，需要卸载重装一次 */
    val keyChange: Boolean = false,
) {
    /** 兼容旧清单/旧代码：主地址 */
    val apkUrl: String get() = apkUrls.firstOrNull().orEmpty()
}

sealed interface UpdateCheck {
    data class Available(val info: UpdateInfo) : UpdateCheck
    data object Latest : UpdateCheck
    /** 有新版本，但当前系统版本装不了（清单写了更高的 minSdk） */
    data class Unsupported(val info: UpdateInfo) : UpdateCheck
    data class Failed(val reason: String) : UpdateCheck
}

object UpdateManifest {

    private val SHA = Regex("[0-9a-f]{64}")

    /** 解析清单；关键字段不合法就整体判废——宁可不更新，也不装错包 */
    fun parse(json: String): UpdateInfo? {
        val o = runCatching { JSONObject(json) }.getOrNull() ?: return null
        val code = o.optInt("versionCode", 0)
        if (code <= 0) return null
        val name = o.optString("versionName").takeIf { it.isNotBlank() } ?: return null
        val sha = o.optString("sha256").lowercase()
        if (!SHA.matches(sha)) return null
        val urls = urlsOf(o)
        if (urls.isEmpty()) return null
        return UpdateInfo(
            versionCode = code,
            versionName = name,
            apkUrls = urls,
            sha256 = sha,
            notes = o.optString("notes").take(500),
            minSdk = o.optInt("minSdk", 26),
            keyChange = o.optBoolean("keyChange", false),
        )
    }

    /** `apkUrls` 数组优先；兼容老清单的单个 `apkUrl`；只收 https，去重保序 */
    private fun urlsOf(o: JSONObject): List<String> {
        val out = LinkedHashSet<String>()
        val arr = o.optJSONArray("apkUrls")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val s = arr.optString(i).trim()
                if (s.startsWith("https://")) out += s
            }
        }
        val single = o.optString("apkUrl").trim()
        if (single.startsWith("https://")) out += single
        return out.toList()
    }

    /**
     * 纯函数版「要不要更新」：单测能直接覆盖「同版本不提示」「降级不提示」「系统过低」三个边界。
     * 返回 null 表示清单本身不可用。
     */
    fun evaluate(info: UpdateInfo?, currentVersionCode: Int, deviceSdk: Int): UpdateCheck? {
        info ?: return null
        if (info.versionCode <= currentVersionCode) return UpdateCheck.Latest
        if (deviceSdk < info.minSdk) return UpdateCheck.Unsupported(info)
        return UpdateCheck.Available(info)
    }
}

/** 清单一组源，按顺序回退；改顺序等于改「失败时要等多久」 */
object ManifestSources {
    const val REPO = "chensx688-sketch/InfoAgent"
    const val PATH = "cloud/update.json"

    // 顺序=实际可用性优先：raw 直连最可信，其次加速前缀。
    // 不放 jsDelivr：它有最长 12 小时缓存，会读到旧清单导致“永远已是最新”。
    val defaults: List<String> = listOf(
        "https://raw.githubusercontent.com/$REPO/main/$PATH",
        "https://ghfast.top/https://raw.githubusercontent.com/$REPO/main/$PATH",
    )

    val default: String get() = defaults.first()

    /**
     * 仓库转私有后：加速前缀读不到私有内容，只能直连 raw，
     * 且必须带 `Authorization`（只读令牌）。
     */
    fun forPrivateRepo(): List<String> = listOf(defaults.first())
}

/** 只读清单；不下载、不安装。[token] 非空时带上 `Authorization`（读私有仓库） */
class UpdateChecker(
    /** 有 Context 时启用源健康记忆；纯测试可不传 */
    private val context: android.content.Context? = null,
    private val http: OkHttpClient = defaultHttp(),
    private val token: String = "",
) {

    suspend fun check(
        manifestUrl: String,
        currentVersionCode: Int,
        deviceSdk: Int = android.os.Build.VERSION.SDK_INT,
    ): UpdateCheck = checkAny(listOf(manifestUrl), currentVersionCode, deviceSdk)

    /**
     * 多源回退：按「源记忆」排序后依次试，第一个解析成功的清单说了算。
     * 整体 20 秒预算：手动点检查最多等 20 秒，超时给明确原因，不再逐个源 8+ 秒叠到 80 秒。
     */
    suspend fun checkAny(
        manifestUrls: List<String>,
        currentVersionCode: Int,
        deviceSdk: Int = android.os.Build.VERSION.SDK_INT,
    ): UpdateCheck = withContext(Dispatchers.IO) {
        val ordered = if (context != null) {
            SourceHealth.order(context, manifestUrls, "manifest")
        } else {
            manifestUrls.map { it.trim() }.filter { it.startsWith("http") }.distinct()
        }
        try {
            kotlinx.coroutines.withTimeout(20_000L) {
                val errors = mutableListOf<String>()
                for (url in ordered) {
                    val r = fetch(url, currentVersionCode, deviceSdk)
                    if (r !is UpdateCheck.Failed) {
                        context?.let { SourceHealth.markOk(it, url, "manifest") }
                        return@withTimeout r
                    }
                    context?.let { SourceHealth.markFail(it, url, "manifest") }
                    errors += "${hostOf(url)}: ${r.reason}"
                }
                UpdateCheck.Failed(
                    if (errors.isEmpty()) "没有可用的更新清单地址" else errors.joinToString("；").take(300),
                )
            }
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            UpdateCheck.Failed("检查超时（网络太慢），请换网络或填写可用的清单地址")
        }
    }

    private fun fetch(url: String, currentVersionCode: Int, deviceSdk: Int): UpdateCheck {
        return try {
            val builder = Request.Builder().url(url).get()
            if (token.isNotBlank()) builder.header("Authorization", "token ${token.trim()}")
            http.newCall(builder.build()).execute().use { resp ->
                if (resp.code == 401 || resp.code == 404) {
                    return UpdateCheck.Failed(
                        if (token.isBlank()) "HTTP ${resp.code}（仓库是私有的，需要填更新令牌）"
                        else "HTTP ${resp.code}（令牌无效或无该仓库读权限）",
                    )
                }
                if (!resp.isSuccessful) return UpdateCheck.Failed("HTTP ${resp.code}")
                val body = resp.body?.string().orEmpty()
                if (body.isBlank() || body.length > 256 * 1024) {
                    return UpdateCheck.Failed("清单为空或过大")
                }
                val info = UpdateManifest.parse(body)
                    ?: return UpdateCheck.Failed("清单格式不对（versionCode/versionName/apkUrl(s)/sha256）")
                UpdateManifest.evaluate(info, currentVersionCode, deviceSdk)
                    ?: UpdateCheck.Failed("清单解析失败")
            }
        } catch (e: Exception) {
            UpdateCheck.Failed(e.message?.take(80) ?: e.javaClass.simpleName)
        }
    }

    private fun hostOf(url: String): String = runCatching { java.net.URI(url).host }.getOrNull() ?: url

    companion object {
        fun defaultHttp(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
    }
}
