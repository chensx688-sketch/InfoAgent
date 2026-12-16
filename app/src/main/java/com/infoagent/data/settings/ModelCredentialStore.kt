package com.infoagent.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.infoagent.core.ApiConfig
import com.infoagent.core.EndpointSecurity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class SettingsSnapshot(
    val baseUrl: String = "",
    val endpoint: String = "/chat/completions",
    val model: String = "",
    val temperature: Double = 0.3,
    val maxTokens: Int = 2048,
    val apiKeyPresent: Boolean = false,
)

/** Actual production DataStore boundary, with an injectable encrypted-slot adapter. */
internal class ModelCredentialStore(
    private val dataStore: DataStore<Preferences>,
    private val credentials: CredentialPointer,
) {
    private object Keys {
        val BASE_URL = stringPreferencesKey("base_url")
        val ENDPOINT = stringPreferencesKey("endpoint")
        val API_KEY_REF = stringPreferencesKey("api_key_ref")
        val MODEL = stringPreferencesKey("model")
        val TEMPERATURE = doublePreferencesKey("temperature")
        val MAX_TOKENS = intPreferencesKey("max_tokens")
    }
    private companion object {
        val credentialWrites = Mutex()
    }

    suspend fun storedKeyFor(address: String): String? {
        val prefs = dataStore.data.first()
        return credentials.resolve(prefs[Keys.API_KEY_REF], prefs[Keys.BASE_URL].orEmpty(), address)
    }

    suspend fun snapshot(): SettingsSnapshot {
        val prefs = dataStore.data.first()
        return snapshotOf(prefs)
    }

    private fun snapshotOf(prefs: androidx.datastore.preferences.core.Preferences): SettingsSnapshot {
        return SettingsSnapshot(
            baseUrl = prefs[Keys.BASE_URL].orEmpty(),
            endpoint = prefs[Keys.ENDPOINT] ?: "/chat/completions",
            model = prefs[Keys.MODEL].orEmpty(),
            temperature = prefs[Keys.TEMPERATURE] ?: 0.3,
            maxTokens = prefs[Keys.MAX_TOKENS] ?: 2048,
            apiKeyPresent = !credentials.resolve(prefs[Keys.API_KEY_REF], prefs[Keys.BASE_URL].orEmpty(),
                prefs[Keys.BASE_URL].orEmpty()).isNullOrBlank(),
        )
    }

    /** 保存接口设置；返回错误文案（null = 成功） */
    suspend fun saveApi(
        baseUrl: String,
        endpoint: String,
        model: String,
        temperature: Double,
        maxTokens: Int,
        apiKey: String?,
    ): String? = withContext(Dispatchers.IO) {
        credentialWrites.withLock {
            EndpointSecurity.validate(baseUrl)?.let { return@withLock it }
            if (model.isBlank()) return@withLock "模型名不能为空"
            if (maxTokens <= 0) return@withLock "最大输出长度必须大于 0"
            val prefs = dataStore.data.first()
            val previous = prefs[Keys.BASE_URL].orEmpty()
            val oldRef = prefs[Keys.API_KEY_REF]
            val address = baseUrl.trim().trimEnd('/')
            suspend fun publish(ref: String) {
                dataStore.edit {
                    it[Keys.BASE_URL] = address
                    it[Keys.ENDPOINT] = endpoint.trim().ifBlank { "/chat/completions" }
                    it[Keys.MODEL] = model.trim()
                    it[Keys.TEMPERATURE] = temperature
                    it[Keys.MAX_TOKENS] = maxTokens
                    it[Keys.API_KEY_REF] = ref
                }
            }
            if (apiKey.isNullOrBlank()) {
                val old = credentials.resolve(oldRef, previous, previous)
                    ?: return@withLock "请填写 API Key"
                if (!CredentialPointer.sameServer(previous, address))
                    return@withLock "更换服务地址后请重新输入 API Key"
                if (oldRef != null) publish(oldRef)
                else if (!credentials.replace(address, old, ::publish))
                    return@withLock "无法安全保存 API Key，请重试"
            } else if (!credentials.replace(address, apiKey.trim(), ::publish)) {
                return@withLock "无法安全保存 API Key，请重试"
            }
            null
        }
    }

    /** 供流水线使用；缺 key/地址/模型时返回 null */
    suspend fun config(): ApiConfig? {
        val prefs = dataStore.data.first()
        val snap = snapshotOf(prefs)
        val key = credentials.resolve(prefs[Keys.API_KEY_REF], snap.baseUrl, snap.baseUrl)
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
