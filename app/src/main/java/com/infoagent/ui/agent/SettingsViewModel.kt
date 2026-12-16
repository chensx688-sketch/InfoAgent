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

    private val _saving = MutableStateFlow(false)
    val saving: StateFlow<Boolean> = _saving.asStateFlow()

    fun saveSettings(address: String, model: String, path: String,
                     temperature: Double, tokens: Int, apiKey: String) {
        if (_loading.value || !_saving.compareAndSet(false, true)) return
        _toast.value = null
        viewModelScope.launch {
            try {
                val err = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    settings.saveApi(address, path, model, temperature, tokens, apiKey)
                }
                if (err == null) {
                    // Publish only the settings that the repository has accepted and normalized.
                    _draft.value = AgentSettingsDraft(
                        baseUrl = address.trim().trimEnd('/'),
                        endpoint = path.trim().ifBlank { "/chat/completions" },
                        model = model.trim(), temperature = temperature, maxTokens = tokens,
                        apiKeyPresent = true,
                    )
                }
                _toast.value = err ?: "已保存"
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                _toast.value = "设置保存失败，请检查本机存储后重试"
            } finally {
                _saving.value = false
            }
        }
    }

    fun clearToast() {
        _toast.value = null
    }
}