package com.infoagent.data.settings

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.infoagent.cloud.ReportConfig
import com.infoagent.cloud.ReportMode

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

    fun save(
        enabled: Boolean,
        manifestUrl: String,
        mode: ReportMode,
        reportUrl: String,
        gistId: String,
        token: String?,
    ) {
        prefs.edit()
            .putBoolean(KEY_ENABLED, enabled)
            .putString(KEY_MANIFEST, manifestUrl.trim().ifBlank { DEFAULT_MANIFEST })
            .putString(KEY_MODE, mode.name)
            .putString(KEY_REPORT_URL, reportUrl.trim())
            .putString(KEY_GIST_ID, gistId.trim())
            .apply()
        // token 传 null 表示“不修改”，避免界面上只显示 **** 时把真 token 覆盖掉
        if (token != null) secure.edit().putString(KEY_TOKEN, token.trim()).apply()
    }

    fun reportConfig(): ReportConfig = ReportConfig(reportMode(), reportUrl(), gistId(), token())

    fun setLastCheck(text: String) {
        prefs.edit().putString(KEY_LAST_CHECK, text).putLong(KEY_LAST_CHECK_AT, System.currentTimeMillis()).apply()
    }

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
        private const val KEY_TOKEN = "cloud_token"
        private const val KEY_UPDATER_TOKEN = "updater_token"
        private const val KEY_LAST_CHECK = "last_check"
        private const val KEY_LAST_CHECK_AT = "last_check_at"
        private const val KEY_LAST_REPORT = "last_report"
        private const val KEY_LAST_REPORT_AT = "last_report_at"
        private const val KEY_LAST_NOTIFIED = "last_notified_version"
    }
}