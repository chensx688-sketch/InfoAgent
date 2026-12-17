package com.infoagent.ui.memos

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.infoagent.data.db.MemoItemEntity
import com.infoagent.ui.theme.InfoAgentTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "w360dp-h640dp-xhdpi")
class MemoSecondaryUiTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun narrowScaledRowKeepsTouchTargetsAndActionsDistinct() {
        var source = 0
        var edit = 0
        var order = 0
        val memo = MemoItemEntity(id = 12, kind = "TEMP", text = "交实训报告", sortOrder = 2,
            cycleDate = "2026-12-16", origin = "AI", sourceApp = "qq",
            sourceConv = "测量实训通知超长群名称", sourceMsgId = 42L, createdAt = 1L, updatedAt = 1L)
        compose.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, 1.25f)) {
                InfoAgentTheme(darkTheme = false) {
                    Box(Modifier.width(284.dp)) {
                        MemoRow(memo, onToggle = {}, onEdit = { edit++ }, onDelete = {},
                            onMoveUp = {}, onMoveDown = {}, onUpgrade = null,
                            onSource = { source++ }, timeLabel = "2026-12-20 14:30",
                            onDragStep = { order += it })
                    }
                }
            }
        }
        compose.onNodeWithTag("memo-drag-12", useUnmergedTree = true)
            .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
            .performTouchInput { swipeUp(startY = centerY, endY = centerY - 176f) }
        compose.onNodeWithContentDescription("更多备忘操作")
            .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).assertHasClickAction()
        compose.onNodeWithText("QQ · 测量实训通知超长群名称").assertIsDisplayed().performClick()
        assertEquals(1, source)
        assertEquals(0, edit)
        assertEquals(-1, order)
    }

    @Test
    fun narrowAiEditorShowsDateKeepsSaveVisibleAndClearsTimeOnlyOnRequest() {
        var saved: Pair<String, String>? = null
        compose.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, 1.25f)) {
                InfoAgentTheme(darkTheme = true) {
                    Box(Modifier.width(284.dp).height(420.dp)) {
                        MemoEditorForm("编辑备忘", "交实训报告", "14:30", {}, { t, h -> saved = t to h },
                            aiDeadline = true, dateLabel = "2026-12-20")
                    }
                }
            }
        }
        compose.onNodeWithText("日期 · 2026-12-20").assertIsDisplayed()
        compose.onNodeWithText("截止时间（不自动提醒）：14:30").assertIsDisplayed()
        compose.onNodeWithText("保存").assertIsDisplayed().performClick()
        assertEquals("交实训报告" to "14:30", saved)
        compose.onNodeWithText("清除").performClick()
        compose.onNodeWithText("日期 · 2026-12-20").assertDoesNotExist()
        compose.onNodeWithText("保存").assertIsDisplayed().performClick()
        assertEquals("交实训报告" to "", saved)
    }

    private val emptyTitle = SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(""))

    @Test
    fun verifiedSourceIsAReadOnlyPreviewAndEmptyTitleDefaultsOnSave() {
        val access = mutableStateOf(SourceDraftAccess.Checking)
        val original = "合成原话：确认明天集合"
        var received: String? = null
        compose.setContent {
            InfoAgentTheme(darkTheme = true) {
                MemoEditorForm(
                    title = "整理为备忘", text = original, time = "", onDismiss = {},
                    onConfirm = { title, _ -> received = title }, showTime = false, sourceDraftAccess = access.value,
                )
            }
        }
        val input = compose.onNodeWithTag("memo-draft")
        val preview = compose.onNodeWithTag("memo-source-preview")
        input.assert(emptyTitle)
        preview.assertDoesNotExist()
        compose.onNodeWithText("保存").assertIsNotEnabled()
        compose.runOnIdle { access.value = SourceDraftAccess.Available }
        preview.assertTextContains(original)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsActions.SetText))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsActions.CopyText))
        input.assert(emptyTitle).assert(!hasText(original, substring = true))
        compose.onNodeWithText("保存").assertIsEnabled().performClick()
        assertEquals("", received)
        input.performTextInput("我的标题")
        compose.onNodeWithText("保存").performClick()
        assertEquals("我的标题", received)
    }

    @Test
    fun accessibilityReplayHasOnlyEditableOwnTextAndRecallHidesThePreview() {
        val access = mutableStateOf(SourceDraftAccess.Available)
        val original = "前秘密原话后"
        val manual = "我另外写的标题"
        compose.setContent {
            InfoAgentTheme(darkTheme = false) {
                MemoEditorForm(
                    title = "整理为备忘", text = original, time = "", onDismiss = {},
                    onConfirm = { _, _ -> error("revoked draft must not save") },
                    showTime = false, sourceDraftAccess = access.value,
                )
            }
        }
        val input = compose.onNodeWithTag("memo-draft")
        val preview = compose.onNodeWithTag("memo-source-preview")
        val previousEditable = input.assert(emptyTitle).fetchSemanticsNode()
            .config[SemanticsProperties.EditableText].text
        preview.assertTextContains(original)
        input.performTextInput(manual)
        val typedEditable = input.fetchSemanticsNode().config[SemanticsProperties.EditableText].text
        input.performTextClearance()
        // Resend whole old editor buffers. The App never inserted the source there.
        input.performTextReplacement(previousEditable)
        input.performTextReplacement(typedEditable)
        compose.runOnIdle { access.value = SourceDraftAccess.Unavailable }
        preview.assertDoesNotExist()
        input.assertTextContains(manual).assert(!hasText("秘密原话", substring = true))
        compose.onNodeWithText("保存").assertIsNotEnabled()
        compose.runOnIdle { access.value = SourceDraftAccess.Available }
        preview.assertDoesNotExist()
        input.assertTextContains(manual)
        compose.onNodeWithText("保存").assertIsNotEnabled()
    }
}
