package com.infoagent.enrich

import android.content.Context
import android.content.SharedPreferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.flow.first

private val Context.enrichDataStore by preferencesDataStore(name = "info_agent_enrich")

/**
 * 外部接口配置读写：key 进 Keystore 加密区（不随导出/备份外流），host/端点/常住城市进 DataStore。
 */
class EnrichSettings(private val context: Context) {

    private val store = context.enrichDataStore

    private val secure: SharedPreferences by lazy {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            context,
            "info_agent_enrich_secure",
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    private object Keys {
        val SEARCH_ENDPOINT = stringPreferencesKey("search_endpoint")
    }

    private companion object {
        const val SECURE_SEARCH = "search_key"
        const val DEFAULT_SEARCH = "https://api.tavily.com/search"
    }


    private fun searchKey(): String = runCatching { secure.getString(SECURE_SEARCH, "") }.getOrNull().orEmpty()

    suspend fun load(): EnrichConfig {
        val p = store.data.first()
        return EnrichConfig(
            searchKey = searchKey(),
            searchEndpoint = p[Keys.SEARCH_ENDPOINT]?.trim().orEmpty().ifBlank { DEFAULT_SEARCH },
        )
    }

    suspend fun save(
        searchKey: String?,
        searchEndpoint: String,
    ) {
        if (!searchKey.isNullOrBlank()) secure.edit().putString(SECURE_SEARCH, searchKey.trim()).apply()
        store.edit { p ->
            p[Keys.SEARCH_ENDPOINT] = searchEndpoint.trim()
        }
    }

    suspend fun clearSearchKey() {
        secure.edit().remove(SECURE_SEARCH).apply()
    }
}