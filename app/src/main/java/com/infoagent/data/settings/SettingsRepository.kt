package com.infoagent.data.settings

import android.content.Context
import android.content.SharedPreferences
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.infoagent.core.ApiConfig
import com.infoagent.core.EndpointSecurity
import kotlinx.coroutines.flow.first

private val Context.settingsDataStore by preferencesDataStore(name = "info_agent_settings")

data class SettingsSnapshot(
    val baseUrl: String = "",
    val endpoint: String = "/chat/completions",
    val model: String = "",
    val temperature: Double = 0.3,
    val maxTokens: Int = 2048,
    val apiKeyPresent: Boolean = false,
)

/**
 * 设置存储（§6）：非敏感项走 DataStore；api_key 仅存 Keystore 加密的 EncryptedSharedPreferences，
 * 不随导出/备份外流（allowBackup=false + extraction rules）。
 */
class SettingsRepository(private val context: Context) {

    private val dataStore = context.settingsDataStore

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

    private object Keys {
        val BASE_URL = stringPreferencesKey("base_url")
        val ENDPOINT = stringPreferencesKey("endpoint")
        val MODEL = stringPreferencesKey("model")
        val TEMPERATURE = doublePreferencesKey("temperature")
        val MAX_TOKENS = intPreferencesKey("max_tokens")
        val ONBOARDED = androidx.datastore.preferences.core.booleanPreferencesKey("onboarded")
        val ISLAND = androidx.datastore.preferences.core.booleanPreferencesKey("island_enabled")
    }

    private companion object {
        val keyLock = Any()
        const val SECURE_KEY_API = "api_key"
        const val SECURE_KEY_URL_BACKUP = "base_url_display"
    }

    fun apiKey(): String? = runCatching { secure.getString(SECURE_KEY_API, null) }.getOrNull()

    suspend fun onboarded(): Boolean = dataStore.data.first()[Keys.ONBOARDED] ?: false

    suspend fun markOnboarded() {
        dataStore.edit { it[Keys.ONBOARDED] = true }
    }

    suspend fun islandEnabled(): Boolean = dataStore.data.first()[Keys.ISLAND] ?: false

    suspend fun setIslandEnabled(enabled: Boolean) {
        dataStore.edit { it[Keys.ISLAND] = enabled }
        // 同步写轻量 SharedPreferences：悬浮窗/广播里需要同步读取
        context.getSharedPreferences("ui_state", Context.MODE_PRIVATE)
            .edit().putBoolean("island_enabled", enabled).apply()
    }

    private fun saveApiKey(key: String, address: String) = synchronized(keyLock) {
        secure.edit().putString(SECURE_KEY_API, key.trim())
            .putString(SECURE_KEY_URL_BACKUP, address.trim()).apply()
    }

    /** 旧版密钥没有绑定信息，沿用已经保存的地址。 */
    fun keyForAddress(address: String, savedAddress: String): String? = synchronized(keyLock) {
        val bound = runCatching { secure.getString(SECURE_KEY_URL_BACKUP, null) }.getOrElse { return null }
        if (!sameServer(bound ?: savedAddress, address)) return null
        apiKey()
    }

    suspend fun snapshot(): SettingsSnapshot {
        val prefs = dataStore.data.first()
        return SettingsSnapshot(
            baseUrl = prefs[Keys.BASE_URL].orEmpty(),
            endpoint = prefs[Keys.ENDPOINT] ?: "/chat/completions",
            model = prefs[Keys.MODEL].orEmpty(),
            temperature = prefs[Keys.TEMPERATURE] ?: 0.3,
            maxTokens = prefs[Keys.MAX_TOKENS] ?: 2048,
            apiKeyPresent = !keyForAddress(prefs[Keys.BASE_URL].orEmpty(), prefs[Keys.BASE_URL].orEmpty()).isNullOrBlank(),
        )
    }

    fun sameServer(previous: String, address: String): Boolean = runCatching {
        val a = java.net.URI(previous.trim())
        val b = java.net.URI(address.trim())
        a.host != null && a.host.equals(b.host, true) && a.scheme.equals(b.scheme, true) && a.port == b.port
    }.getOrDefault(false)

    /** 保存接口设置；返回错误文案（null = 成功） */
    suspend fun saveApi(
        baseUrl: String,
        endpoint: String,
        model: String,
        temperature: Double,
        maxTokens: Int,
        apiKey: String?,
    ): String? {
        EndpointSecurity.validate(baseUrl)?.let { return it }
        if (model.isBlank()) return "模型名不能为空"
        if (maxTokens <= 0) return "最大输出长度必须大于 0"
        val previous = dataStore.data.first()[Keys.BASE_URL].orEmpty()
        if (apiKey.isNullOrBlank()) {
            if (keyForAddress(previous, previous).isNullOrBlank()) return "请填写 API Key"
            if (!sameServer(previous, baseUrl)) return "更换服务地址后请重新输入 API Key"
        } else {
            saveApiKey(apiKey, baseUrl)
        }
        dataStore.edit { prefs ->
            prefs[Keys.BASE_URL] = baseUrl.trim().trimEnd('/')
            prefs[Keys.ENDPOINT] = endpoint.trim().ifBlank { "/chat/completions" }
            prefs[Keys.MODEL] = model.trim()
            prefs[Keys.TEMPERATURE] = temperature
            prefs[Keys.MAX_TOKENS] = maxTokens
        }
        return null
    }

    /** 供流水线使用；缺 key/地址/模型时返回 null */
    suspend fun config(): ApiConfig? {
        val snap = snapshot()
        val key = keyForAddress(snap.baseUrl, snap.baseUrl)
        if (snap.baseUrl.isBlank() || snap.model.isBlank() || key.isNullOrBlank()) return null
        if (EndpointSecurity.validate(snap.baseUrl) != null) return null
        return ApiConfig(
            baseUrl = snap.baseUrl,
            endpoint = snap.endpoint,
            apiKey = key,
            model = snap.model,
            temperature = snap.temperature,
            maxTokens = snap.maxTokens,
        )
    }
}