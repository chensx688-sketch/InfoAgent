package com.infoagent.enrich

import android.content.Context
import android.content.SharedPreferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.withLock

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
        val lock = kotlinx.coroutines.sync.Mutex()
        const val SECURE_SEARCH_ORIGIN = "search_key_origin"
        const val SECURE_SEARCH = "search_key"
        const val DEFAULT_SEARCH = "https://api.tavily.com/search"
    }


    private fun searchKey(): String = runCatching { secure.getString(SECURE_SEARCH, "") }.getOrNull().orEmpty()

    suspend fun load(): EnrichConfig = lock.withLock { loadLocked() }

    private suspend fun loadLocked(): EnrichConfig {
        val p = store.data.first()
        return EnrichConfig(
            searchKey = searchKey(),
            searchKeyOrigin = runCatching { secure.getString(SECURE_SEARCH_ORIGIN, null) }.getOrNull(),
            searchEndpoint = p[Keys.SEARCH_ENDPOINT]?.trim().orEmpty().ifBlank { DEFAULT_SEARCH },
        )
    }

    suspend fun save(
        searchKey: String?,
        searchEndpoint: String,
    ): Boolean = lock.withLock {
        val bound = SearchCredentialPolicy.bind(loadLocked(), searchEndpoint, searchKey) ?: return@withLock false
        if (!searchKey.isNullOrBlank() &&
            !secure.edit().putString(SECURE_SEARCH, bound.searchKey)
                .putString(SECURE_SEARCH_ORIGIN, bound.searchKeyOrigin).commit()) return@withLock false
        // If endpoint persistence fails, the saved origin still fences any outgoing request.
        store.edit { it[Keys.SEARCH_ENDPOINT] = bound.searchEndpoint }
        true
    }

    suspend fun clearSearchKey(): Boolean = lock.withLock {
        secure.edit().remove(SECURE_SEARCH).remove(SECURE_SEARCH_ORIGIN).commit()
    }
}