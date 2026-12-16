package com.infoagent.ui.messages

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.infoagent.data.db.WechatMessageEntity
import com.infoagent.ui.theme.InfoAgentTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "w320dp-h560dp-xhdpi")
class MessageSubpageUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun narrowDarkSearchKeepsNavigationTargetsSeparatedBelowTheField() {
        var prev = 0
        var next = 0
        var minPx = 0f
        compose.setContent {
            val density = LocalDensity.current.density
            minPx = with(Density(density)) { 48.dp.toPx() }
            CompositionLocalProvider(LocalDensity provides Density(density, fontScale = 1.35f)) {
                InfoAgentTheme(darkTheme = true) {
                    val query = remember { mutableStateOf("合成关键词") }
                    ConversationSearchControls(query.value, { query.value = it }, 4, 1, { prev++ }, { next++ })
                }
            }
        }
        val field = compose.onNode(hasSetTextAction()).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val previous = compose.onNodeWithContentDescription("上一条命中").assertIsDisplayed()
        val following = compose.onNodeWithContentDescription("下一条命中").assertIsDisplayed()
        val a = previous.fetchSemanticsNode().boundsInRoot
        val b = following.fetchSemanticsNode().boundsInRoot
        assertTrue(a.top >= field.bottom)
        assertTrue(b.left > a.right)
        assertTrue(a.width >= minPx - 1 && a.height >= minPx - 1)
        assertTrue(b.width >= minPx - 1 && b.height >= minPx - 1)
        previous.performClick()
        following.performClick()
        assertEquals(1, prev)
        assertEquals(1, next)
    }

    @Test fun noSearchHitHidesUnusableNavigationAndKeepsInput() {
        val query = mutableStateOf("")
        compose.setContent {
            InfoAgentTheme(darkTheme = false) {
                ConversationSearchControls(query.value, { query.value = it }, 0, 0, {}, {})
            }
        }
        compose.onNodeWithContentDescription("未找到").assertDoesNotExist()
        compose.onNode(hasSetTextAction()).performTextInput("合成零结果")
        compose.onNodeWithContentDescription("未找到").assertIsDisplayed()
        compose.onNodeWithContentDescription("上一条命中").assertDoesNotExist()
        compose.onNodeWithContentDescription("下一条命中").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w540dp-h320dp-xhdpi")
    fun wideShortViewportKeepsHitControlsBesideInputAndKeepsFieldFocused() {
        val viewportHeight = mutableStateOf(310.dp)
        val query = mutableStateOf("测试")
        compose.setContent {
            InfoAgentTheme(darkTheme = true) {
                Box(Modifier.width(500.dp).height(viewportHeight.value)) {
                    ConversationViewport { compact ->
                        ConversationSearchControls(query.value, { query.value = it }, 3, 1, {}, {}, compactHeight = compact)
                    }
                }
            }
        }
        compose.onNode(hasSetTextAction()).performClick().assertIsFocused()
        compose.runOnIdle { viewportHeight.value = 218.dp }
        val field = compose.onNode(hasSetTextAction()).assertIsDisplayed().assertIsFocused().fetchSemanticsNode().boundsInRoot
        val following = compose.onNodeWithContentDescription("下一条命中").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(following.top >= field.top && following.top < field.bottom)
        assertTrue(following.left > field.right)
        compose.onNodeWithContentDescription("第 2 条，共 3 条").assertIsDisplayed()
    }

    @Test fun recalledOriginalDoesNotExposeCopyAndKeepsTheConversationAction() {
        var opened = false
        compose.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, fontScale = 1.3f)) {
                InfoAgentTheme(darkTheme = false) {
                    OriginalMessageDialog(
                        WechatMessageEntity(
                            peerId = "测例", peerName = "测例群", sender = "成员甲", direction = "IN",
                            msgType = "text", content = "已撤回合成原话", ts = 10L, firstTs = 10L, lastTs = 10L,
                            dedupKey = "test", recalled = 1L,
                        ),
                        onDismiss = {}, onOpenConversation = { opened = true }, onCopy = {},
                    )
                }
            }
        }
        compose.onNodeWithText("已撤回合成原话").assertDoesNotExist()
        compose.onNodeWithText("复制").assertDoesNotExist()
        compose.onNodeWithText("打开会话").assertIsDisplayed().performClick()
        assertTrue(opened)
    }
}
