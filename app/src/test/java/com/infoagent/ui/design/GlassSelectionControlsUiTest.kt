package com.infoagent.ui.design

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.infoagent.ui.theme.InfoAgentTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class GlassSelectionControlsUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun settingsAndMemoTogglesExposeTheirRolesAndCommitOnlyOnce() {
        val switchCalls = mutableListOf<Boolean>()
        val checkCalls = mutableListOf<Boolean>()
        compose.setContent {
            InfoAgentTheme(darkTheme = true) {
                var watched by remember { mutableStateOf(false) }
                var done by remember { mutableStateOf(false) }
                Column {
                    LiquidSwitch(watched, { watched = it; switchCalls.add(it) }, "通知测试开关")
                    LiquidCheckbox(done, { done = it; checkCalls.add(it) }, "备忘测试完成")
                    LiquidSwitch(false, { error("Disabled control ran") }, "禁用测试开关", enabled = false)
                }
            }
        }
        val toggle = compose.onNodeWithContentDescription("通知测试开关")
        val check = compose.onNodeWithContentDescription("备忘测试完成")
        toggle.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch)).assertIsOff()
        check.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox)).assertIsOff()
        toggle.performClick()
        check.performClick()
        toggle.assertIsOn()
        check.assertIsOn()
        compose.onNodeWithContentDescription("禁用测试开关").assertIsNotEnabled()
        assertEquals(listOf(true), switchCalls)
        assertEquals(listOf(true), checkCalls)
    }

    @Test fun themeRadioAndCompactCommandPreserveSeparateActions() {
        val calls = mutableListOf<String>()
        compose.setContent {
            InfoAgentTheme(darkTheme = false) {
                var darkSelected by remember { mutableStateOf(false) }
                Column {
                    Column(Modifier.selectableGroup()) {
                        LiquidRadioRow(!darkSelected, { darkSelected = false; calls.add("light") }) {
                            Text("从不保存的浅色示例")
                        }
                        LiquidRadioRow(darkSelected, { darkSelected = true; calls.add("dark") }) {
                            Text("从不保存的深色示例")
                        }
                    }
                    LiquidMenuItem({ Text("单次菜单动作") }, { calls.add("menu") })
                }
            }
        }
        val dark = compose.onNodeWithText("从不保存的深色示例")
        val light = compose.onNodeWithText("从不保存的浅色示例")
        dark.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)).assertIsNotSelected()
        light.assertIsSelected()
        dark.performClick()
        dark.assertIsSelected()
        light.assertIsNotSelected()
        compose.onNodeWithText("单次菜单动作").performClick()
        assertEquals(listOf("dark", "menu"), calls)
    }
}
