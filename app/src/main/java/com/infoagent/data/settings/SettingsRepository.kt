package com.infoagent.data.settings

import android.content.Context
import android.content.SharedPreferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStore
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.infoagent.core.ApiConfig
import kotlinx.coroutines.flow.first

private val Context.settingsDataStore by preferencesDataStore(name = "info_agent_settings")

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
        val ONBOARDED = androidx.datastore.preferences.core.booleanPreferencesKey("onboarded")
        val ISLAND = androidx.datastore.preferences.core.booleanPreferencesKey("island_enabled")
    }

    private val credentials = CredentialPointer(
        read = { secure.getString(it, null) },
        stage = { ref, address, secret ->
            secure.edit().putString(CredentialPointer.key(ref), secret)
                .putString(CredentialPointer.origin(ref), address).commit()
        },
    )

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

    private val modelSettings = ModelCredentialStore(dataStore, credentials)

    suspend fun storedKeyFor(address: String): String? = modelSettings.storedKeyFor(address)
    suspend fun snapshot(): SettingsSnapshot = modelSettings.snapshot()

    suspend fun saveApi(
        baseUrl: String, endpoint: String, model: String,
        temperature: Double, maxTokens: Int, apiKey: String?,
    ): String? = modelSettings.saveApi(baseUrl, endpoint, model, temperature, maxTokens, apiKey)

    internal suspend fun modelPresets() = modelSettings.modelPresets()
    internal suspend fun saveCurrentPreset() = modelSettings.saveCurrentPreset()
    internal suspend fun selectPreset(id: String) = modelSettings.selectPreset(id)
    internal suspend fun forgetPreset(id: String) = modelSettings.forgetPreset(id)

    internal suspend fun taskModelSelections() = modelSettings.taskModelSelections()
    internal suspend fun selectTaskModel(task: ModelTask, id: String?) = modelSettings.selectTaskModel(task, id)
    internal suspend fun config(task: ModelTask) = modelSettings.config(task)

    suspend fun config(): ApiConfig? = modelSettings.config()
}
