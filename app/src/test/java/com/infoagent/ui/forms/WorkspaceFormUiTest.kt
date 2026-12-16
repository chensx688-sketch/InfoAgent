package com.infoagent.ui.forms

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.infoagent.ui.memos.MemoEditorForm
import com.infoagent.ui.messages.ImportForm
import com.infoagent.ui.messages.TextImportResult
import com.infoagent.ui.theme.InfoAgentTheme
import org.junit.Assert.assertEquals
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
}
