package com.infoagent.ui.memos

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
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
}
