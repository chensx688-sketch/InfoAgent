package com.infoagent.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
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

internal enum class ModelTask(val storageKey: String, val title: String) {
    ORGANIZE("organize", "待办整理"),
    BRIEF("brief", "简报与简报问答"),
    MEMORY("memory", "记忆整理"),
}

internal data class ModelPreset(val id: String, val model: String, val baseUrl: String, val current: Boolean)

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
        fun taskPreset(task: ModelTask) = stringPreferencesKey("model_task_preset_${task.storageKey}")
        val PRESET_IDS = stringSetPreferencesKey("model_preset_ids")
        fun address(id: String) = stringPreferencesKey("model_preset_url_$id")
        fun endpoint(id: String) = stringPreferencesKey("model_preset_path_$id")
        fun model(id: String) = stringPreferencesKey("model_preset_name_$id")
        fun ref(id: String) = stringPreferencesKey("model_preset_ref_$id")
        fun temperature(id: String) = doublePreferencesKey("model_preset_temp_$id")
        fun tokens(id: String) = intPreferencesKey("model_preset_tokens_$id")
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

    private fun supportedPresetAddress(url: String): Boolean = EndpointSecurity.validate(url) == null &&
        runCatching { java.net.URI(url).let { it.rawUserInfo == null && it.rawQuery == null && it.rawFragment == null } }
            .getOrDefault(false)

    private data class SavedModel(
        val url: String, val endpoint: String, val model: String, val ref: String,
        val temperature: Double, val tokens: Int,
    )

    private fun readPreset(prefs: Preferences, id: String): SavedModel? {
        return SavedModel(
            prefs[Keys.address(id)] ?: return null,
            prefs[Keys.endpoint(id)] ?: return null,
            prefs[Keys.model(id)] ?: return null,
            prefs[Keys.ref(id)] ?: return null,
            prefs[Keys.temperature(id)] ?: return null,
            prefs[Keys.tokens(id)] ?: return null,
        )
    }

    private fun selected(prefs: Preferences, ref: String): SavedModel = SavedModel(
        prefs[Keys.BASE_URL].orEmpty(), prefs[Keys.ENDPOINT] ?: "/chat/completions",
        prefs[Keys.MODEL].orEmpty(), ref, prefs[Keys.TEMPERATURE] ?: 0.3, prefs[Keys.MAX_TOKENS] ?: 2048,
    )

    suspend fun modelPresets(): List<ModelPreset> {
        val prefs = dataStore.data.first()
        val active = prefs[Keys.API_KEY_REF]?.let { selected(prefs, it) }
        return prefs[Keys.PRESET_IDS].orEmpty().mapNotNull { id ->
            readPreset(prefs, id)?.let { ModelPreset(id, it.model, it.url, it == active) }
        }.sortedWith(compareByDescending<ModelPreset> { it.current }.thenBy { it.model }.thenBy { it.baseUrl })
    }

    suspend fun taskModelSelections(): Map<ModelTask, String> {
        val prefs = dataStore.data.first()
        return ModelTask.entries.mapNotNull { task -> prefs[Keys.taskPreset(task)]?.let { task to it } }.toMap()
    }

    suspend fun selectTaskModel(task: ModelTask, id: String?): String? = withContext(Dispatchers.IO) {
        credentialWrites.withLock {
            val prefs = dataStore.data.first()
            if (id != null && configForPreset(prefs, id) == null) return@withLock "这组配置不可用，任务线路未切换"
            dataStore.edit {
                if (id == null) it.remove(Keys.taskPreset(task))
                else it[Keys.taskPreset(task)] = id
            }
            null
        }
    }

    private fun configForPreset(prefs: Preferences, id: String): ApiConfig? {
        val preset = if (id in prefs[Keys.PRESET_IDS].orEmpty()) readPreset(prefs, id) else null
        if (preset == null || preset.model.isBlank() || preset.tokens <= 0 || !supportedPresetAddress(preset.url)) return null
        val secret = credentials.resolve(preset.ref, preset.url, preset.url) ?: return null
        return ApiConfig(preset.url, preset.endpoint, secret, preset.model, preset.temperature, preset.tokens)
    }

    /** Bookmarks the saved configuration, never the unsubmitted UI fields. */
    suspend fun saveCurrentPreset(): String? = withContext(Dispatchers.IO) {
        credentialWrites.withLock {
            val prefs = dataStore.data.first()
            val ids = prefs[Keys.PRESET_IDS].orEmpty()
            val url = prefs[Keys.BASE_URL].orEmpty()
            val oldRef = prefs[Keys.API_KEY_REF]
            val secret = credentials.resolve(oldRef, url, url)
            if (secret.isNullOrBlank() || prefs[Keys.MODEL].isNullOrBlank() || !supportedPresetAddress(url)) {
                return@withLock "请先保存可用的模型设置；预设地址不支持含凭据或查询参数的链接"
            }
            if (oldRef != null && ids.any { readPreset(prefs, it) == selected(prefs, oldRef) }) return@withLock null
            if (ids.size >= 8) return@withLock "最多保存 8 组模型配置，请先移除不用的配置"
            val id = java.util.UUID.randomUUID().toString()
            suspend fun bookmark(ref: String) {
                val preset = selected(prefs, ref)
                dataStore.edit {
                    it[Keys.PRESET_IDS] = ids + id
                    it[Keys.address(id)] = preset.url
                    it[Keys.endpoint(id)] = preset.endpoint
                    it[Keys.model(id)] = preset.model
                    it[Keys.ref(id)] = preset.ref
                    it[Keys.temperature(id)] = preset.temperature
                    it[Keys.tokens(id)] = preset.tokens
                    if (oldRef == null) it[Keys.API_KEY_REF] = ref
                }
            }
            if (oldRef != null) bookmark(oldRef)
            else if (!credentials.replace(url, secret, ::bookmark)) return@withLock "无法安全保存模型配置"
            null
        }
    }

    /** One explicit switch; there is no queueing, retry routing, probing or failover here. */
    suspend fun selectPreset(id: String): String? = withContext(Dispatchers.IO) {
        credentialWrites.withLock {
            val prefs = dataStore.data.first()
            val preset = if (id in prefs[Keys.PRESET_IDS].orEmpty()) readPreset(prefs, id) else null
            if (preset == null || preset.model.isBlank() || preset.tokens <= 0 ||
                !supportedPresetAddress(preset.url) ||
                credentials.resolve(preset.ref, preset.url, preset.url).isNullOrBlank()
            ) return@withLock "这组配置不可用，当前模型没有切换"
            dataStore.edit {
                it[Keys.BASE_URL] = preset.url
                it[Keys.ENDPOINT] = preset.endpoint
                it[Keys.MODEL] = preset.model
                it[Keys.API_KEY_REF] = preset.ref
                it[Keys.TEMPERATURE] = preset.temperature
                it[Keys.MAX_TOKENS] = preset.tokens
            }
            null
        }
    }

    /** Drop the bookmark only; an active dispatch or another bookmark may still use its encrypted slot. */
    suspend fun forgetPreset(id: String): Unit = withContext(Dispatchers.IO) {
        credentialWrites.withLock {
            dataStore.edit {
                if (id !in it[Keys.PRESET_IDS].orEmpty()) return@edit
                it[Keys.PRESET_IDS] = it[Keys.PRESET_IDS].orEmpty() - id
                it.remove(Keys.address(id))
                it.remove(Keys.endpoint(id))
                it.remove(Keys.model(id))
                it.remove(Keys.ref(id))
                it.remove(Keys.temperature(id))
                it.remove(Keys.tokens(id))
            }
        }
    }

    /** 供流水线使用；缺 key/地址/模型时返回 null */
    suspend fun config(task: ModelTask? = null): ApiConfig? {
        val prefs = dataStore.data.first()
        if (task != null) {
            // A broken or forgotten explicit override is NOT permission to send to the default.
            prefs[Keys.taskPreset(task)]?.let { return configForPreset(prefs, it) }
        }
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
