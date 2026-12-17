package com.infoagent.ui.agent

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performScrollToNode
import com.infoagent.agent.MemoryExtractionConsent
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.MemoItemEntity
import com.infoagent.data.db.MemoSourceEntity
import com.infoagent.data.util.DayBoundary
import com.infoagent.testing.DERIVED_NIGHTLY_MEMO
import com.infoagent.testing.RESTORED_NIGHTLY_MEMO
import com.infoagent.testing.WEEKLY_NIGHTLY_MEMO
import com.infoagent.testing.nightlyNonHandwritten
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.robolectric.annotation.SQLiteMode
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.assertHeightIsAtLeast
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
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "w320dp-h740dp-xhdpi")
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class MemoryTabUiTest {
    @get:Rule val compose = createComposeRule()

    @Before fun resetSyntheticDatabase() {
        InfoAgentDatabase.resetSingletonForTest()
    }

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
        var deleted: Long? = null
        compose.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, 1.35f)) {
            InfoAgentTheme(darkTheme = true) {
                Box {
                    MemoryTab(
                        facts = listOf(active, active.copy(id = 12L, status = "DISMISSED", factText = "旧偏好")),
                        message = null,
                        onDismiss = { disabled = it },
                        onDelete = { deleted = it },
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
        compose.onNodeWithText("编辑").assertHeightIsAtLeast(48.dp)
        compose.onNodeWithText("停用").assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithText("停用后这条记忆不再生效，原记录仍在历史记录中。").assertIsDisplayed()
        assertEquals(null, disabled)
        compose.onNodeWithText("取消").performClick()
        assertEquals(null, disabled)
        compose.onNodeWithText("停用").performClick()
        compose.onNodeWithText("确认停用").assertHeightIsAtLeast(48.dp).performClick()
        assertEquals(11L, disabled ?: -1L)
        compose.onNodeWithTag("memory-delete:11").assertHeightIsAtLeast(48.dp).performClick()
        assertEquals(null, deleted)
        compose.onNodeWithText("取消").performClick()
        assertEquals(null, deleted)
        compose.onNodeWithTag("memory-delete:11").performClick()
        compose.onNodeWithText("永久删除").performClick()
        assertEquals(11L, deleted ?: -1L)
    }
    @Test
    fun openRealConsentChooseOneLocalMemoAndTurnItBackOff() {
        // The Android test application and its Room database are isolated from any real phone.
        val context = ApplicationProvider.getApplicationContext<Application>()
        val db = InfoAgentDatabase.get(context)
        val consent = MemoryExtractionConsent(context, db)
        val mine = runBlocking {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { db.clearAllTables() }
            consent.setEnabled(false)
            val date = DayBoundary.today()
            nightlyNonHandwritten(context, db, date)
            val memo = MemoItemEntity(kind = "TEMP", text = "合成备忘：我喜欢简短摘要", cycleDate = date,
                sortOrder = 1, createdAt = 1, updatedAt = 1)
            val mineId = db.memoDao().insert(memo)
            val linked = db.memoDao().insert(memo.copy(text = "合成消息转备忘，不显示", sortOrder = 2))
            db.memoDao().insertSource(MemoSourceEntity(memoId = linked, msgId = 99))
            requireNotNull(db.memoDao().byId(mineId))
        }
        compose.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, 1.35f)) {
                InfoAgentTheme(darkTheme = false) {
                    MemoryTab(emptyList(), null, {}, { _, _ -> }, {}, {})
                }
            }
        }
        val list = compose.onNodeWithTag("memory-list")
        list.performScrollToNode(hasText("夜间提炼"))
        compose.onNodeWithText("夜间提炼").performClick()
        list.performScrollToNode(hasContentDescription("夜间提炼已关闭"))
        compose.onNodeWithContentDescription("夜间提炼已关闭").assertIsOff().performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasContentDescription("夜间提炼已开启")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription("夜间提炼已开启").assertIsOn()
        val generation = requireNotNull(consent.current())
        assertFalse(runBlocking { consent.permits(generation, mine) })
        list.performScrollToNode(hasText("选择允许提炼的备忘"))
        compose.onNodeWithText("选择允许提炼的备忘").performClick()
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasText(mine.text)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("合成消息转备忘，不显示").assertDoesNotExist()
        compose.onNodeWithText(RESTORED_NIGHTLY_MEMO).assertDoesNotExist()
        compose.onNodeWithText(DERIVED_NIGHTLY_MEMO).assertDoesNotExist()
        compose.onNodeWithText(WEEKLY_NIGHTLY_MEMO).assertDoesNotExist()
        list.performScrollToNode(hasContentDescription("允许提炼此备忘"))
        compose.onNodeWithContentDescription("允许提炼此备忘").assertIsOff()
            .performSemanticsAction(SemanticsActions.OnClick) { assertTrue(it.invoke()) }
        compose.waitUntil(10_000) { runBlocking { consent.permits(generation, mine) } }
        list.performScrollToNode(hasContentDescription("允许已开启：此备忘"))
        compose.onNodeWithContentDescription("允许已开启：此备忘").assertIsOn()
        assertTrue(runBlocking { consent.permits(generation, mine) })
        list.performScrollToNode(hasContentDescription("夜间提炼已开启"))
        compose.onNodeWithContentDescription("夜间提炼已开启").performClick()
        compose.waitUntil(10_000) { consent.current() == null }
        assertFalse(runBlocking { consent.permits(generation, mine) })
    }

}
