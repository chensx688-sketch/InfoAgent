package com.infoagent.cloud

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

/** 云端更新清单（托管在仓库 cloud/update.json，指向 GitHub Release 资产） */
data class UpdateInfo(
    val versionCode: Int,
    val versionName: String,
    val apkUrl: String,
    val sha256: String,
    val notes: String,
    val minSdk: Int,
)

sealed interface UpdateCheck {
    data class Available(val info: UpdateInfo) : UpdateCheck
    data object Latest : UpdateCheck
    data class Failed(val reason: String) : UpdateCheck
}

object UpdateManifest {

    private val SHA = Regex("[0-9a-f]{64}")

    fun parse(json: String): UpdateInfo? {
        val o = runCatching { JSONObject(json) }.getOrNull() ?: return null
        val code = o.optInt("versionCode", 0)
        if (code <= 0) return null
        val name = o.optString("versionName").takeIf { it.isNotBlank() } ?: return null
        val url = o.optString("apkUrl").takeIf { it.startsWith("https://") || it.startsWith("http://") } ?: return null
        val sha = o.optString("sha256").lowercase()
        if (!SHA.matches(sha)) return null
        return UpdateInfo(
            versionCode = code,
            versionName = name,
            apkUrl = url,
            sha256 = sha,
            notes = o.optString("notes").take(500),
            minSdk = o.optInt("minSdk", 26),
        )
    }
}

/** 只读清单；不下载、不安装 */
class UpdateChecker(private val http: OkHttpClient = defaultHttp()) {

    suspend fun check(manifestUrl: String, currentVersionCode: Int): UpdateCheck = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder().url(manifestUrl).get().build()
            http.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext UpdateCheck.Failed("清单请求失败：HTTP ${resp.code}")
                val body = resp.body?.string().orEmpty()
                if (body.isBlank() || body.length > 256 * 1024) {
                    return@withContext UpdateCheck.Failed("清单为空或过大")
                }
                val info = UpdateManifest.parse(body)
                    ?: return@withContext UpdateCheck.Failed("清单格式不对（versionCode/apkUrl/sha256）")
                if (info.versionCode <= currentVersionCode) UpdateCheck.Latest else UpdateCheck.Available(info)
            }
        } catch (e: Exception) {
            UpdateCheck.Failed("检查更新失败：${e.message?.take(80) ?: e.javaClass.simpleName}")
        }
    }

    companion object {
        fun defaultHttp(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
    }
}