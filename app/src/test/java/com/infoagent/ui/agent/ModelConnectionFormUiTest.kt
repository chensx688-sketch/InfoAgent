package com.infoagent.ui.agent

import android.app.Application
import android.app.TimePickerDialog
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertTrue
import org.robolectric.shadows.ShadowDialog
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
    fun narrowLargeTextSeparatesSaveAndTestWithoutChangingDraftValues() {
        val draft = AgentSettingsDraft(baseUrl = "https://fixture.invalid", model = "fixture")
        var saved: String? = null
        var densityValue = 0f
        compose.setContent {
            val density = LocalDensity.current.density
            densityValue = density
            CompositionLocalProvider(LocalDensity provides Density(density, fontScale = 1.5f)) {
                InfoAgentTheme(darkTheme = true) {
                    Box(Modifier.width(320.dp).verticalScroll(rememberScrollState())) {
                        ModelConnectionForm(draft, null, { _, model, _, _, _, _ -> saved = model },
                            { _, _, _, _ -> "连接成功，模型已响应" }, {})
                    }
                }
            }
        }
        val save = compose.onNode(hasClickAction() and hasText("保存设置")).performScrollTo().assertIsDisplayed()
        val test = compose.onNode(hasClickAction() and hasText("测试连接"))
        val a = save.fetchSemanticsNode().boundsInRoot
        val b = test.fetchSemanticsNode().boundsInRoot
        assertTrue(b.top - a.bottom >= 7 * densityValue)
        assertTrue(a.width >= 295 * densityValue)
        assertTrue(a.height >= 51 * densityValue)
        save.performClick()
        assertEquals("fixture", saved)
        test.performScrollTo().performClick()
        compose.onNodeWithText("连接成功，模型已响应").assertExists()
    }

    @Test
    fun scheduleTimesUseSeparateFullWidthRowsAndStillOpenTheSystemPicker() {
        var densityValue = 0f
        compose.setContent {
            val density = LocalDensity.current.density
            densityValue = density
            CompositionLocalProvider(LocalDensity provides Density(density, fontScale = 1.5f)) {
                InfoAgentTheme(darkTheme = false) {
                    Box(Modifier.width(320.dp)) {
                        BriefTimeScheduleFields("08:30", {}, "13:15", {}, "20:30", {})
                    }
                }
            }
        }
        val first = compose.onNode(hasClickAction() and hasText("上午")).assertIsDisplayed()
        val second = compose.onNode(hasClickAction() and hasText("下午")).assertIsDisplayed()
        val last = compose.onNode(hasClickAction() and hasText("晚间")).assertIsDisplayed()
        val bounds = listOf(first, second, last).map { it.fetchSemanticsNode().boundsInRoot }
        assertTrue(bounds.all { it.width >= 295 * densityValue && it.height >= 51 * densityValue })
        assertTrue(bounds.zipWithNext().all { (a, b) -> b.top - a.bottom >= 7 * densityValue })
        first.performClick()
        assertTrue(ShadowDialog.getLatestDialog() is TimePickerDialog)
    }

    @Test
    fun connectionMessagesClassifySuccessPartialAndFailureConservatively() {
        assertEquals(ConnectionFeedbackTone.Success, modelCheckFeedbackTone("连接成功，模型已响应"))
        assertEquals(ConnectionFeedbackTone.Warning, modelCheckFeedbackTone("已连接，但模型未返回正文"))
        assertEquals(ConnectionFeedbackTone.Error, modelCheckFeedbackTone("验证失败，请检查密钥和模型访问权限"))
        assertEquals(ConnectionFeedbackTone.Error, modelCheckFeedbackTone("未知状态"))
    }
}
