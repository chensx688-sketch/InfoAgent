package com.infoagent.ui.agent

import android.app.Application
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.infoagent.ui.theme.InfoAgentTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class ModelConnectionFormUiTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun advancedFieldsStartHiddenAndBothActionsKeepTheExistingConfiguration() {
        val draft = AgentSettingsDraft(
            baseUrl = "https://fixture.invalid/v1", endpoint = "/existing",
            model = "fixture-model", apiKeyPresent = true, temperature = 0.63, maxTokens = 645,
        )
        val savedFeedback = mutableStateOf<String?>(null)
        var saved: List<Any>? = null
        var checked: List<String>? = null
        compose.setContent {
            InfoAgentTheme(darkTheme = false) {
                ModelConnectionForm(
                    draft, savedFeedback.value,
                    onSave = { address, model, path, temperature, tokens, key ->
                        saved = listOf(address, model, path, temperature, tokens, key)
                        savedFeedback.value = "设置保存失败，请检查本机存储后重试"
                    },
                    onCheck = { address, path, model, key ->
                        checked = listOf(address, path, model, key)
                        "已连接，但模型未返回正文"
                    },
                    onClearSaveFeedback = { savedFeedback.value = null },
                )
            }
        }
        compose.onNodeWithText("接口地址").assertExists()
        compose.onNodeWithText("模型名").assertExists()
        compose.onNodeWithText("API 密钥").assertExists()
        compose.onNodeWithText("接口路径").assertDoesNotExist()
        compose.onNodeWithText("输出上限（Token）").assertDoesNotExist()
        compose.onNodeWithText("测试连接").performClick()
        compose.onNodeWithText("请留意").assertExists()
        assertEquals(listOf(draft.baseUrl, draft.endpoint, draft.model, ""), checked)
        compose.onNodeWithText("保存设置").performClick()
        compose.onNodeWithText("未完成").assertExists()
        compose.onNodeWithText("成功").assertDoesNotExist()
        assertEquals(listOf(draft.baseUrl, draft.model, draft.endpoint, draft.temperature, draft.maxTokens, ""), saved)
        compose.onNodeWithText("知道了").performClick()
        compose.onNodeWithText("进阶设置").performClick()
        compose.onNodeWithText("接口路径").assertExists()
        compose.onNodeWithText("输出上限（Token）").assertExists()
        compose.onNodeWithText("收起进阶设置").performClick()
        compose.onNodeWithText("接口路径").assertDoesNotExist()
    }

    @Test
    fun connectionMessagesClassifySuccessPartialAndFailureConservatively() {
        assertEquals(ConnectionFeedbackTone.Success, modelCheckFeedbackTone("连接成功，模型已响应"))
        assertEquals(ConnectionFeedbackTone.Warning, modelCheckFeedbackTone("已连接，但模型未返回正文"))
        assertEquals(ConnectionFeedbackTone.Error, modelCheckFeedbackTone("验证失败，请检查密钥和模型访问权限"))
        assertEquals(ConnectionFeedbackTone.Error, modelCheckFeedbackTone("未知状态"))
    }
}
