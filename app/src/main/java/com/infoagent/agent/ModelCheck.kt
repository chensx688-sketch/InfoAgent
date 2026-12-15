package com.infoagent.agent

import android.content.Context
import com.infoagent.data.settings.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** 仅在用户点击时，用固定测试消息检查当前表单。既不保存草稿，也不读取消息表。 */
object ModelCheck {
    suspend fun test(context: Context, address: String, path: String, model: String, enteredKey: String): String =
        withContext(Dispatchers.IO) {
            EndpointSecurity.validate(address)?.let { return@withContext it }
            if (model.isBlank()) return@withContext "请先填写模型名"
            try {
                val settings = SettingsRepository(context)
                val key = enteredKey.trim().ifBlank {
                    val saved = settings.snapshot().baseUrl
                    if (!settings.sameServer(saved, address)) {
                        return@withContext "请为当前服务输入 API Key"
                    }
                    settings.keyForAddress(address, saved).orEmpty()
                }
                if (key.isBlank()) return@withContext "请先填写 API Key"
                val config = ApiConfig(address.trim(), path.trim().ifBlank { "/chat/completions" },
                    key, model.trim(), maxTokens = 64)
                val message = ChatMessage("user", "仅返回一个 JSON 对象，包含 ok 字段。")
                val result = withTimeoutOrNull(20_000) {
                    OpenAiCompatibleClient().complete(config, listOf(message))
                } ?: return@withContext "连接超时，请检查网络或接口地址"
                if (result.content.isBlank()) "已连接，但模型未返回正文" else "连接成功，模型已响应"
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiHttpException) {
                when (e.code) {
                    401, 403 -> "验证失败，请检查密钥和模型访问权限"
                    404 -> "未找到接口，请核对地址、路径和模型名"
                    429 -> "请求受限，请检查额度或稍后重试"
                    else -> "接口返回 HTTP ${e.code}，请检查配置"
                }
            } catch (_: Exception) {
                "连接失败，请检查网络和接口配置"
            }
        }
}
