package com.infoagent.cloud

import android.content.Context
import com.infoagent.BuildConfig
import com.infoagent.capture.NotifyCaptureService
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.util.DayBoundary
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

enum class ReportMode { NONE, WEBHOOK, GIST }

data class ReportConfig(
    val mode: ReportMode,
    val url: String,
    val gistId: String,
    val token: String,
)

data class HealthSnapshot(
    val versionName: String,
    val versionCode: Int,
    val listenerConnected: Boolean,
    val connectedAt: Long,
    val lastIngestAt: Long,
    val lastOutcome: String,
    val todayMessages: Long,
    val generatedAt: Long,
)

object HealthCollector {

    suspend fun collect(context: Context): HealthSnapshot = withContext(Dispatchers.IO) {
        val prefs = context.getSharedPreferences(NotifyCaptureService.PREFS, Context.MODE_PRIVATE)
        val today = DayBoundary.today()
        val start = DayBoundary.dayRange(today)[0]
        val count = runCatching {
            InfoAgentDatabase.get(context).messageDao().countSince(start)
        }.getOrDefault(0L)
        HealthSnapshot(
            versionName = BuildConfig.VERSION_NAME,
            versionCode = BuildConfig.VERSION_CODE,
            listenerConnected = NotifyCaptureService.isConnected,
            connectedAt = prefs.getLong(NotifyCaptureService.KEY_CONNECTED_AT, 0L),
            lastIngestAt = prefs.getLong(NotifyCaptureService.KEY_LAST_INGEST_AT, 0L),
            lastOutcome = prefs.getString(NotifyCaptureService.KEY_LAST_OUTCOME, "").orEmpty(),
            todayMessages = count,
            generatedAt = System.currentTimeMillis(),
        )
    }
}

fun HealthSnapshot.toJson(): String = JSONObject()
    .put("type", "infoagent_health")
    .put("versionName", versionName)
    .put("versionCode", versionCode)
    .put("listenerConnected", listenerConnected)
    .put("connectedAt", connectedAt)
    .put("lastIngestAt", lastIngestAt)
    .put("lastOutcome", lastOutcome)
    .put("todayMessages", todayMessages)
    .put("generatedAt", generatedAt)
    .toString()

/**
 * 状态上报：raw.githubusercontent.com 只读，所以“云端可见状态”需要可写端点。
 * 两种模式：通用 Webhook（POST）或 GitHub Gist（PATCH，用户自己的 fine-grained token）。
 */
class HealthReporter(
    private val http: OkHttpClient = UpdateChecker.defaultHttp(),
    /** 仅测试替换；生产固定 api.github.com */
    private val gistApiBase: String = "https://api.github.com",
) {

    suspend fun report(config: ReportConfig, snapshot: HealthSnapshot): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val payload = snapshot.toJson()
                when (config.mode) {
                    ReportMode.NONE -> error("未配置上报方式")
                    ReportMode.WEBHOOK -> {
                        require(config.url.startsWith("https://") || config.url.startsWith("http://")) {
                            "上报地址必须以 http(s) 开头"
                        }
                        val request = Request.Builder()
                            .url(config.url)
                            .post(payload.toRequestBody("application/json".toMediaType()))
                            .apply { if (config.token.isNotBlank()) header("Authorization", "Bearer ${config.token}") }
                            .build()
                        http.newCall(request).execute().use { resp ->
                            if (!resp.isSuccessful) error("上报失败：HTTP ${resp.code}")
                            "已上报（HTTP ${resp.code}）"
                        }
                    }
                    ReportMode.GIST -> {
                        require(config.gistId.isNotBlank()) { "缺少 Gist ID" }
                        require(config.token.isNotBlank()) { "缺少 GitHub token" }
                        val body = JSONObject()
                            .put(
                                "files",
                                JSONObject().put(
                                    "infoagent-status.json",
                                    JSONObject().put("content", payload),
                                ),
                            )
                        val request = Request.Builder()
                            .url("${gistApiBase.trimEnd('/')}/gists/${config.gistId}")
                            .patch(body.toString().toRequestBody("application/json".toMediaType()))
                            .header("Authorization", "Bearer ${config.token}")
                            .header("Accept", "application/vnd.github+json")
                            .build()
                        http.newCall(request).execute().use { resp ->
                            if (!resp.isSuccessful) error("Gist 上报失败：HTTP ${resp.code}")
                            "已写入 Gist（HTTP ${resp.code}）"
                        }
                    }
                }
            }
        }
}
