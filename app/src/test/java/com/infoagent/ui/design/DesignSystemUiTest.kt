package com.infoagent.ui.design

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import com.infoagent.ui.theme.AlertRed
import com.infoagent.ui.theme.InfoAgentTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 设计系统组件的「行为契约」测试（Robolectric + Compose，跑在 JVM 内，不需要真机）。
 *
 * 为什么先测这几个而不是整页：这套 UI 有 1 万行，却一条 UI 测试都没有，
 * 而所有页面都建立在 GlassSurface / AppCard / *Pill / 底部坞 这几个件上——
 * 把它们的「点了有没有回调、文字在不在」钉死，等于给全局加了一层防回归网；
 * 一旦有人把 clickable 挪到错误层级、或者把 Modifier 顺序改坏（内容不再可点），这里会先红。
 *
 * 页面级测试留到后面按 Tab 补：MessagesScreen/MemosScreen 依赖真实 ViewModel 与 Room，
 * 需要先抽出可注入的 UiState，否则测试只能验「不崩」，价值不大。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xhdpi")
class DesignSystemUiTest {

    @get:Rule
    val compose = createComposeRule()

    /** 深色是主场景（1.79 起设计围绕它做），默认在深色下验 */
    private fun dark(content: @androidx.compose.runtime.Composable () -> Unit) {
        compose.setContent {
            InfoAgentTheme(darkTheme = true) { content() }
        }
    }

    @Test
    fun appCard_内容可见() {
        dark {
            AppCard {
                Text("今天要交周报")
            }
        }
        compose.onNodeWithText("今天要交周报").assertIsDisplayed()
    }

    @Test
    fun appCard_点击触发回调() {
        var clicks = 0
        dark {
            AppCard(onClick = { clicks++ }) {
                Text("可点卡片")
            }
        }
        compose.onNodeWithText("可点卡片").performClick()
        assertEquals(1, clicks)
    }

    @Test
    fun appCard_无点击时不拦截() {
        // 没有 onClick 的卡片是纯展示：点它不该有任何副作用，也不该崩
        dark {
            AppCard {
                Text("纯展示")
            }
        }
        compose.onNodeWithText("纯展示").performClick()
        compose.onNodeWithText("纯展示").assertIsDisplayed()
    }

    @Test
    fun primaryPill_点击触发回调() {
        var clicks = 0
        dark { PrimaryPill(text = "生成简报", onClick = { clicks++ }) }
        compose.onNodeWithText("生成简报").performClick()
        assertEquals(1, clicks)
    }

    @Test
    fun ghostPill_点击触发回调() {
        var clicks = 0
        dark { GhostPill(text = "粘贴导入", onClick = { clicks++ }) }
        compose.onNodeWithText("粘贴导入").performClick()
        assertEquals(1, clicks)
    }

    @Test
    fun tintedPill_点击触发回调() {
        var clicks = 0
        dark { TintedPill(text = "启动后台采集", onClick = { clicks++ }) }
        compose.onNodeWithText("启动后台采集").performClick()
        assertEquals(1, clicks)
    }

    @Test
    fun glowActionPill_点击触发回调() {
        var clicks = 0
        dark { GlowActionPill(text = "去开启", color = AlertRed, onClick = { clicks++ }) }
        compose.onNodeWithText("去开启").performClick()
        assertEquals(1, clicks)
    }

    @Test
    fun floatingDock_三档都在且能选中() {
        val items = listOf(
            DockItem("messages", "消息", Icons.Outlined.ChatBubbleOutline),
            DockItem("memos", "备忘", Icons.Outlined.EditNote),
            DockItem("agent", "Agent", Icons.Outlined.AutoAwesome),
        )
        var picked: String? = null
        dark {
            FloatingGlassDock(
                items = items,
                currentRoute = "messages",
                onSelect = { picked = it.route },
            )
        }
        compose.onNodeWithText("消息").assertIsDisplayed()
        compose.onNodeWithText("备忘").assertIsDisplayed()
        compose.onNodeWithText("Agent").assertIsDisplayed()

        compose.onNodeWithText("备忘").performClick()
        assertEquals("memos", picked)
    }

    @Test
    fun floatingDock_dragCommitsOnlyOnReleaseAndOnlyOnce() {
        val items = listOf(
            DockItem("messages", "消息", Icons.Outlined.ChatBubbleOutline),
            DockItem("memos", "备忘", Icons.Outlined.EditNote),
            DockItem("agent", "简报", Icons.Outlined.AutoAwesome),
        )
        val picked = mutableListOf<String>()
        dark { FloatingGlassDock(items = items, currentRoute = "messages", onSelect = { picked += it.route }) }
        val dock = compose.onNodeWithTag("liquid-dock")
        dock.performTouchInput {
            down(centerLeft + Offset(width * 0.17f, 0f))
            moveTo(centerLeft + Offset(width * 0.83f, 0f))
        }
        compose.runOnIdle { assertEquals(emptyList<String>(), picked) }
        dock.performTouchInput { up() }
        compose.runOnIdle { assertEquals(listOf("agent"), picked) }
    }

    @Test
    fun floatingDock_dragOffRailDoesNotSwitchPage() {
        val items = listOf(
            DockItem("messages", "消息", Icons.Outlined.ChatBubbleOutline),
            DockItem("agent", "简报", Icons.Outlined.AutoAwesome),
        )
        val picked = mutableListOf<String>()
        dark { FloatingGlassDock(items = items, currentRoute = "messages", onSelect = { picked += it.route }) }
        compose.onNodeWithTag("liquid-dock").performTouchInput {
            down(centerLeft + Offset(width * 0.25f, 0f))
            moveTo(centerLeft + Offset(width * 0.75f, 0f))
            moveTo(centerLeft + Offset(width * 0.75f, -height.toFloat()))
            up()
        }
        compose.runOnIdle { assertEquals(emptyList<String>(), picked) }
    }

    @Test
    fun glowOrb_空态球体可渲染() {
        // breathe=false 时不创建无限动画：测试里不该被一个永不停的动画拖住
        dark {
            Box(Modifier.size(120.dp)) { GlowOrb(size = 96.dp, breathe = false) }
        }
        compose.waitForIdle()
    }

    @Test
    fun alertGlassCard_标题副标题与操作都在() {
        dark {
            AlertGlassCard(title = "通知使用权已关闭", subtitle = "点右侧去系统设置开启", tone = AlertRed) {
                InlineAction(text = "去开启") {}
            }
        }
        compose.onNodeWithText("通知使用权已关闭").assertIsDisplayed()
        compose.onNodeWithText("点右侧去系统设置开启").assertIsDisplayed()
        compose.onNodeWithText("去开启").assertIsDisplayed()
    }

    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test fun manualTaskRequiresTextAndTrimsWhitespace() {
        var result = ""
        dark {
            com.infoagent.ui.memos.MemoEditorForm("添加今日待办", "", "", {}, { text, _ -> result = text })
        }
        compose.onNodeWithText("提醒时间：未设置").assertIsDisplayed()
        compose.onNodeWithText("保存").assertIsNotEnabled()
        compose.onNode(androidx.compose.ui.test.hasSetTextAction()).performTextInput("  带手簿  ")
        compose.onNodeWithText("保存").performClick()
        assertEquals("带手簿", result)
    }

    @Test fun disabledGlassButtonDoesNotRun() {
        dark { LiquidButton(onClick = { error("disabled") }, enabled = false) { Text("保存中") } }
        compose.onNodeWithText("保存中").assertIsNotEnabled()
    }
    @Test fun sharedWorkspaceActionRetainsAccessibleSizeAndHandler() {
        var count = 0
        dark {
            WorkspaceToolbarAction(label = "返回设置", onClick = { count++ }) {
                Text("‹")
            }
        }
        compose.onNodeWithContentDescription("返回设置")
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        compose.runOnIdle { assertEquals(1, count) }
    }

    @Test fun compactFilterRetainsItsSelectionSemanticsAndHandler() {
        var count = 0
        dark { LiquidFilterChip(selected = true, onClick = { count++ }) { Text("未读") } }
        compose.onNodeWithText("未读").assertIsSelected().assertHeightIsAtLeast(48.dp).performClick()
        compose.runOnIdle { assertEquals(1, count) }
    }
}
