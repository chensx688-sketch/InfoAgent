package com.infoagent.ui.agent

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.infoagent.data.settings.SettingsRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * 设置专用 ViewModel：只负责 draft / 保存 / 加载态，不碰简报、指标、用量。
 *
 * 由 AppNavHost 创建一次（Activity 作用域）后传给设置首页与各二级页，
 * 避免每个 NavBackStackEntry 都新建一个 VM 导致 draft 首帧为空、编辑丢失。
 */
class SettingsViewModel(app: Application) : AndroidViewModel(app) {

    private val settings = SettingsRepository(app)

    private val _draft = MutableStateFlow(AgentSettingsDraft())
    val draft: StateFlow<AgentSettingsDraft> = _draft.asStateFlow()

    private val _loading = MutableStateFlow(true)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()

    private val _toast = MutableStateFlow<String?>(null)
    val toast: StateFlow<String?> = _toast.asStateFlow()

    init {
        viewModelScope.launch {
            val snap = runCatching { settings.snapshot() }.getOrNull()
            if (snap != null) {
                _draft.value = AgentSettingsDraft(
                    baseUrl = snap.baseUrl,
                    endpoint = snap.endpoint,
                    model = snap.model,
                    temperature = snap.temperature,
                    maxTokens = snap.maxTokens,
                    apiKeyPresent = snap.apiKeyPresent,
                )
            }
            _loading.value = false
        }
    }

    fun updateDraft(
        baseUrl: String? = null,
        model: String? = null,
        endpoint: String? = null,
        temperature: Double? = null,
        maxTokens: Int? = null,
    ) {
        _draft.value = _draft.value.copy(
            baseUrl = baseUrl ?: _draft.value.baseUrl,
            model = model ?: _draft.value.model,
            endpoint = endpoint ?: _draft.value.endpoint,
            temperature = temperature ?: _draft.value.temperature,
            maxTokens = maxTokens ?: _draft.value.maxTokens,
        )
    }

    fun saveSettings(apiKey: String) {
        viewModelScope.launch {
            val d = _draft.value
            val err = try {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    settings.saveApi(d.baseUrl, d.endpoint, d.model, d.temperature, d.maxTokens, apiKey)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                "设置保存失败，请检查本机存储后重试"
            }
            _toast.value = err ?: "已保存"
            if (err == null) {
                _draft.value = _draft.value.copy(apiKeyPresent = !settings.apiKey().isNullOrBlank())
            }
        }
    }

    fun clearToast() {
        _toast.value = null
    }
}