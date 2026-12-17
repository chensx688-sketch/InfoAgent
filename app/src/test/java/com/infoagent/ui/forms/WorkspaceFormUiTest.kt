package com.infoagent.ui.forms

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.infoagent.ui.memos.MemoEditorForm
import com.infoagent.ui.design.WorkspaceForm
import com.infoagent.ui.design.NestedActionGroup
import com.infoagent.ui.design.LiquidButton
import com.infoagent.ui.design.LiquidTextButton
import com.infoagent.ui.messages.ImportForm
import com.infoagent.ui.messages.TextImportResult
import com.infoagent.ui.theme.InfoAgentTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "w360dp-h640dp-xhdpi")
class WorkspaceFormUiTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun memoKeepsActionsVisibleInConstrainedHeightAndPreservesFields() {
        var saved: Pair<String, String>? = null
        var cancelled = false
        compose.setContent {
            InfoAgentTheme(darkTheme = true) {
                Box(Modifier.fillMaxWidth().height(260.dp)) {
                    MemoEditorForm(
                        "编辑备忘", "", "09:30",
                        onDismiss = { cancelled = true },
                        onConfirm = { text, time -> saved = text to time },
                    )
                }
            }
        }
        compose.onNodeWithText("保存").assertIsDisplayed().assertIsNotEnabled()
        val longDraft = (1..14).joinToString("\n") { "第 $it 条任务说明" }
        compose.onNodeWithTag("memo-draft").performTextReplacement("  $longDraft  ")
        compose.onNodeWithText("保存").assertIsDisplayed().performClick()
        assertEquals(longDraft to "09:30", saved)
        compose.onNodeWithText("取消").performClick()
        assertEquals(true, cancelled)
    }

    @Test
    fun messageMemoEditorCancelDoesNotSubmitAndHidesReminderInput() {
        var submitted = 0
        var cancelled = 0
        compose.setContent {
            InfoAgentTheme(darkTheme = false) {
                MemoEditorForm("整理为备忘", "合成原话", "",
                    onDismiss = { cancelled++ }, onConfirm = { _, _ -> submitted++ }, showTime = false)
            }
        }
        compose.onNodeWithTag("memo-draft").performTextReplacement("未保存编辑")
        compose.onNodeWithText("提醒时间").assertDoesNotExist()
        compose.onNodeWithText("取消").assertIsDisplayed().performClick()
        assertEquals(0, submitted)
        assertEquals(1, cancelled)
    }

    @Test
    fun importBlocksBlankAndRepeatedSubmitAndRetainsDraftForRetry() {
        var callCount = 0
        var submitted = ""
        var resultCallback: ((TextImportResult) -> Unit)? = null
        var finished = ""
        compose.setContent {
            InfoAgentTheme(darkTheme = false) {
                Box(Modifier.fillMaxWidth().height(300.dp)) {
                    ImportForm(
                        onDismiss = {},
                        onImport = { text, callback ->
                            callCount++
                            submitted = text
                            resultCallback = callback
                        },
                        onFinished = { finished = it },
                        inProgress = remember { mutableStateOf(false) },
                    )
                }
            }
        }
        compose.onNodeWithText("导入").assertIsDisplayed().assertIsNotEnabled()
        val original = "同学：交实训报告\n妈妈：周末回家"
        compose.onNodeWithTag("import-draft").performTextReplacement(original)
        compose.onNodeWithText("导入").performClick()
        compose.onNodeWithText("导入中…").assertIsDisplayed().assertIsNotEnabled()
        compose.onNodeWithText("取消").assertIsNotEnabled()
        assertEquals(1, callCount)
        assertEquals(original, submitted)
        compose.runOnIdle { resultCallback!!.invoke(TextImportResult("导入中断，可重试", keepEditing = true)) }
        compose.onNodeWithText(original).assertExists()
        compose.onNodeWithText("导入").assertIsEnabled().performClick()
        assertEquals(2, callCount)
        assertEquals(original, submitted)
        compose.runOnIdle { resultCallback!!.invoke(TextImportResult("已导入 2 条新消息")) }
        assertEquals("已导入 2 条新消息", finished)
    }

    @Test fun smallKeyboardSizedWindowKeepsBothDraftAndSaveReachable() {
        var submitted = ""
        compose.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, fontScale = 1.5f)) {
                InfoAgentTheme(darkTheme = true) {
                    Box(Modifier.width(272.dp).height(176.dp)) {
                        val draft = remember { mutableStateOf("") }
                        WorkspaceForm("编辑当前事项", "保存这一条备忘", draft.value.isNotBlank(), {},
                            { submitted = draft.value }) {
                            com.infoagent.ui.design.WorkspaceDraftField(draft.value, { draft.value = it },
                                label = "合成草稿", placeholder = "写下重点")
                            repeat(10) { Text("只用于模拟短窗口的内容 $it") }
                        }
                    }
                }
            }
        }
        compose.onNode(hasSetTextAction()).performScrollTo().performTextReplacement("输入不丢失")
        compose.onNodeWithText("保存这一条备忘").performScrollTo().assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp).performClick()
        assertEquals("输入不丢失", submitted)
    }

    @Test fun narrowLargeButtonsWrapWithSeparateTouchTargets() {
        var chosen = 0
        compose.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, fontScale = 1.5f)) {
                InfoAgentTheme(darkTheme = false) {
                    Box(Modifier.width(240.dp)) {
                        NestedActionGroup {
                            LiquidTextButton(onClick = { chosen = 1 }, modifier = Modifier.widthIn(min = 118.dp)) {
                                Text("取消返回列表")
                            }
                            LiquidButton(onClick = { chosen = 2 }, modifier = Modifier.widthIn(min = 118.dp)) {
                                Text("确认保存整条记录")
                            }
                        }
                    }
                }
            }
        }
        val first = compose.onNodeWithText("取消返回列表").assertHeightIsAtLeast(48.dp)
        val second = compose.onNodeWithText("确认保存整条记录").assertHeightIsAtLeast(48.dp)
        assertTrue(second.fetchSemanticsNode().boundsInRoot.top > first.fetchSemanticsNode().boundsInRoot.bottom)
        first.performClick()
        assertEquals(1, chosen)
        second.performClick()
        assertEquals(2, chosen)
    }

    @Test fun weeklyRulesInShortNarrowViewportHaveDistinctAccessibleStopActions() {
        var stopped = 0
        val firstRule = "每周一 · 合成样本：需要完整阅读的第一条每周规则"
        val secondRule = "每周二 · 第二条规则"
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.5f)) {
                InfoAgentTheme(darkTheme = true) {
                    Box(Modifier.width(280.dp).height(176.dp)) {
                        WorkspaceForm("每周重复", "保存", true, {}, {}) {
                            com.infoagent.ui.memos.WeeklyRuleRow("每周一", firstRule.substringAfter(" · "), false) { stopped = 1 }
                            com.infoagent.ui.memos.WeeklyRuleRow("每周二", secondRule.substringAfter(" · "), false) { stopped = 2 }
                        }
                    }
                }
            }
        }
        val title = compose.onNodeWithText(firstRule).performScrollTo()
        val first = compose.onNodeWithContentDescription("停止重复：$firstRule").performScrollTo()
            .assertIsDisplayed().assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        assertTrue(first.fetchSemanticsNode().boundsInRoot.top >= title.fetchSemanticsNode().boundsInRoot.bottom)
        first.performClick()
        assertEquals(1, stopped)
        compose.onNodeWithContentDescription("停止重复：$secondRule").performScrollTo()
            .assertIsDisplayed().assertHeightIsAtLeast(48.dp).performClick()
        assertEquals(2, stopped)
    }
}
