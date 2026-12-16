package com.infoagent.ui.agent

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.zIndex
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import com.infoagent.data.db.MemoryFactEntity
import com.infoagent.ui.theme.InfoAgentTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class MemoryTabUiTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun tappedAddEditAndDisableCrossTheRealMemoryTabCallbacks() {
        val active = MemoryFactEntity(
            id = 11L, category = "PREFERENCE", factText = "突出实训安排",
            status = "ACTIVE", confidence = 100, evidenceCount = 1,
            sourceRefs = "user", createdAt = 1, updatedAt = 1,
        )
        var added: String? = null
        var edited: Pair<Long, String>? = null
        var disabled: Long? = null
        compose.setContent {
            InfoAgentTheme(darkTheme = true) {
                Box {
                    MemoryTab(
                        facts = listOf(active, active.copy(id = 12L, status = "DISMISSED", factText = "旧偏好")),
                        message = null,
                        onDismiss = { disabled = it },
                        onEdit = { id, value -> edited = id to value },
                        onRemember = { added = it },
                        onClearMessage = {},
                        // Robolectric/Espresso cannot synchronize the separate Android dialog Window
                        // here. Render the same actual fields and action callbacks in this Compose root.
                        editorHost = { _, title, body, confirm, cancel ->
                            Column(Modifier.fillMaxSize().zIndex(1f)) {
                                title()
                                body()
                                confirm()
                                cancel()
                            }
                        },
                    )
                }
            }
        }
        compose.onNodeWithText("突出实训安排").assertIsDisplayed()
        compose.onNodeWithContentDescription("添加偏好").performClick()
        compose.onNodeWithTag("memory-add-input").performTextReplacement("优先老师消息")
        compose.onNodeWithText("记住").performClick()
        assertEquals("优先老师消息", added)
        compose.onNodeWithText("编辑").performClick()
        compose.onNodeWithTag("memory-edit-input").performTextReplacement("提前看实训进度")
        compose.onNodeWithText("保存").performClick()
        assertEquals(11L to "提前看实训进度", edited)
        compose.onNodeWithText("停用").performClick()
        assertEquals(11L, disabled ?: -1L)
    }
}
