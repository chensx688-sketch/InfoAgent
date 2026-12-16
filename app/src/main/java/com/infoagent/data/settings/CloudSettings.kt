package com.infoagent.data.settings

import com.infoagent.cloud.UpdateCheck

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.infoagent.cloud.ManifestSources
import com.infoagent.cloud.ReportConfig
import com.infoagent.cloud.ReportMode
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * 云端更新/上报配置。
 * 非敏感项（开关、地址、Gist id）走普通 SharedPreferences；
 * token 只存 Keystore 加密区，和 API key 同一套机制，不随导出/备份外流。
 */
class CloudSettings(context: Context) {

    private val prefs = context.getSharedPreferences("cloud_settings", Context.MODE_PRIVATE)

    private val secure: SharedPreferences by lazy {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            context,
            "info_agent_secure",
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    fun enabled(): Boolean = prefs.getBoolean(KEY_ENABLED, false)

    /** 每日自动检查更新：与「状态上报」分开开关，默认开（只读一个静态 JSON，不涉及上报） */
    fun autoUpdate(): Boolean = prefs.getBoolean(KEY_AUTO_UPDATE, true)

    /**
     * 检查更新时要试的清单地址（按顺序回退）。
     * 用户没改过就返回内置多源列表（jsDelivr → raw → 加速前缀），改过就只试他填的那一个。
     */
    fun manifestUrls(): List<String> {
        val custom = prefs.getString(KEY_MANIFEST, "").orEmpty().trim()
        if (custom.isBlank() || custom == DEFAULT_MANIFEST) return com.infoagent.cloud.ManifestSources.defaults
        return listOf(custom)
    }
    fun manifestUrl(): String = prefs.getString(KEY_MANIFEST, DEFAULT_MANIFEST).orEmpty().ifBlank { DEFAULT_MANIFEST }

    fun setAutoUpdate(on: Boolean) { prefs.edit().putBoolean(KEY_AUTO_UPDATE, on).apply() }
    fun reportMode(): ReportMode = runCatching {
        ReportMode.valueOf(prefs.getString(KEY_MODE, ReportMode.NONE.name).orEmpty())
    }.getOrDefault(ReportMode.NONE)
    fun reportUrl(): String = prefs.getString(KEY_REPORT_URL, "").orEmpty()
    fun gistId(): String = prefs.getString(KEY_GIST_ID, "").orEmpty()
    fun token(): String = secure.getString(KEY_TOKEN, "").orEmpty()

    /** 私有仓库的只读令牌：只用来读更新清单/下载 APK，存加密区，不随导出/备份外流 */
    fun updaterToken(): String = secure.getString(KEY_UPDATER_TOKEN, "").orEmpty()

    fun setUpdaterToken(value: String) {
        secure.edit().putString(KEY_UPDATER_TOKEN, value.trim()).apply()
    }

    fun saveManifestUrl(value: String): Boolean {
        val url = value.trim()
        require(url.isBlank() || url.toHttpUrlOrNull()?.scheme == "https") { "更新清单必须使用 HTTPS" }
        return prefs.edit().putString(KEY_MANIFEST, url.ifBlank { DEFAULT_MANIFEST }).commit()
    }

    /** Manual and automatic checks read the same settings. Private tokens only go to the official raw origin. */
    fun savedUpdateRequest(): Pair<List<String>, String> = updateRequest(manifestUrls(), updaterToken())

    fun disableReport(): Boolean = synchronized(REPORT_LOCK) {
        prefs.edit().putBoolean(KEY_ENABLED, false).commit()
    }

    fun saveReport(
        enabled: Boolean,
        mode: ReportMode,
        reportUrl: String,
        gistId: String,
        token: String?,
    ): Boolean = synchronized(REPORT_LOCK) {
        val url = reportUrl.trim()
        val id = gistId.trim()
        if (!enabled || mode == ReportMode.NONE) return@synchronized disableReport()

        val destination = reportDestination(mode, url, id)
        val sameDestination = (mode == reportMode() &&
            destination == runCatching { reportDestination(reportMode(), reportUrl(), gistId()) }.getOrNull())
        val key = token?.trim() ?: if (sameDestination) reportConfig().token else ""
        require(mode != ReportMode.GIST || key.isNotBlank()) { "为这个 Gist 填写令牌" }

        // A storage failure must not leave an enabled report combining old/new fields.
        if (!disableReport()) return@synchronized false
        if (!secure.edit().putString(KEY_TOKEN, key).putString(KEY_TOKEN_TARGET, destination).commit()) {
            return@synchronized false
        }
        prefs.edit()
            .putString(KEY_MODE, mode.name)
            .putString(KEY_REPORT_URL, url)
            .putString(KEY_GIST_ID, id)
            .putBoolean(KEY_ENABLED, true)
            .commit().also { if (!it) disableReport() }
    }

    private fun reportConfig(): ReportConfig {
        val mode = reportMode()
        val url = reportUrl()
        val id = gistId()
        val target = secure.getString(KEY_TOKEN_TARGET, null)
        val sameDestination = target == null || target ==
            runCatching { reportDestination(mode, url, id) }.getOrNull()
        return ReportConfig(mode, url, id, if (sameDestination) token() else "")
    }

    fun activeReportConfig(): ReportConfig? = synchronized(REPORT_LOCK) {
        if (!enabled() || reportMode() == ReportMode.NONE) null else reportConfig()
    }

    fun setLastCheck(result: UpdateCheck, text: String) {
        val status = when (result) {
            is UpdateCheck.Available -> StoredUpdateStatus.AVAILABLE
            UpdateCheck.Latest -> StoredUpdateStatus.LATEST
            is UpdateCheck.Unsupported -> StoredUpdateStatus.UNSUPPORTED
            is UpdateCheck.Failed -> StoredUpdateStatus.FAILED
        }
        val version = when (result) {
            is UpdateCheck.Available -> result.info.versionCode
            is UpdateCheck.Unsupported -> result.info.versionCode
            else -> 0
        }
        prefs.edit().putString(KEY_LAST_CHECK, text)
            .putString(KEY_UPDATE_STATUS, status.name).putInt(KEY_UPDATE_VERSION, version)
            .putLong(KEY_LAST_CHECK_AT, System.currentTimeMillis()).apply()
    }

    internal fun storedUpdateStatus(): StoredUpdateStatus? = prefs.getString(KEY_UPDATE_STATUS, null)?.let { text ->
        StoredUpdateStatus.entries.firstOrNull { it.name == text }
    }

    fun storedUpdateVersion(): Int = prefs.getInt(KEY_UPDATE_VERSION, 0)

    fun lastCheck(): String = prefs.getString(KEY_LAST_CHECK, "").orEmpty()
    fun lastCheckAt(): Long = prefs.getLong(KEY_LAST_CHECK_AT, 0L)

    fun setLastReport(text: String) {
        prefs.edit().putString(KEY_LAST_REPORT, text).putLong(KEY_LAST_REPORT_AT, System.currentTimeMillis()).apply()
    }

    fun lastReport(): String = prefs.getString(KEY_LAST_REPORT, "").orEmpty()
    fun lastReportAt(): Long = prefs.getLong(KEY_LAST_REPORT_AT, 0L)

    /** A7：同一版本只弹一次通知，用户不想装时不天天打扰 */
    fun lastNotifiedVersion(): Int = prefs.getInt(KEY_LAST_NOTIFIED, 0)

    fun setLastNotifiedVersion(versionCode: Int) {
        prefs.edit().putInt(KEY_LAST_NOTIFIED, versionCode).apply()
    }

    companion object {
        /** 默认清单（raw）；完整多源列表见 [com.infoagent.cloud.ManifestSources] */
        const val DEFAULT_MANIFEST =
            "https://raw.githubusercontent.com/chensx688-sketch/InfoAgent/main/cloud/update.json"

        private const val KEY_ENABLED = "enabled"
        private const val KEY_AUTO_UPDATE = "auto_update"
        private const val KEY_MANIFEST = "manifest_url"
        private const val KEY_MODE = "report_mode"
        private const val KEY_REPORT_URL = "report_url"
        private const val KEY_GIST_ID = "gist_id"
        private val REPORT_LOCK = Any()
        private const val KEY_TOKEN = "cloud_token"
        private const val KEY_TOKEN_TARGET = "cloud_token_target"
        private const val KEY_UPDATER_TOKEN = "updater_token"
        private const val KEY_UPDATE_STATUS = "last_update_status"
        private const val KEY_UPDATE_VERSION = "last_update_version"
        private const val KEY_LAST_CHECK = "last_check"
        private const val KEY_LAST_CHECK_AT = "last_check_at"
        private const val KEY_LAST_REPORT = "last_report"
        private const val KEY_LAST_REPORT_AT = "last_report_at"
        private const val KEY_LAST_NOTIFIED = "last_notified_version"
    }
}
/** A custom or mirrored host must never receive the official repository credential. */
internal fun updateRequest(urls: List<String>, token: String): Pair<List<String>, String> =
    if (token.isNotBlank() && urls.firstOrNull() == ManifestSources.default) ManifestSources.forPrivateRepo() to token
    else urls to ""

internal fun reportDestination(mode: ReportMode, url: String, gistId: String): String = when (mode) {
    ReportMode.NONE -> ""
    ReportMode.GIST -> {
        require(gistId.matches(Regex("[0-9a-fA-F]{1,64}"))) { "Gist ID 格式不正确" }
        "gist:$gistId"
    }
    ReportMode.WEBHOOK -> {
        val target = url.toHttpUrlOrNull()
        require(target != null && target.scheme == "https" && target.username.isEmpty() &&
            target.password.isEmpty() && target.fragment == null) { "Webhook 必须为不含账号或片段的 HTTPS 地址" }
        target.toString()
    }
}
internal enum class StoredUpdateStatus { AVAILABLE, LATEST, UNSUPPORTED, FAILED }
