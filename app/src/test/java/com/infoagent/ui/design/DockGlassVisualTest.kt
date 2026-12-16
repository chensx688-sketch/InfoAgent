package com.infoagent.ui.design

import androidx.activity.ComponentActivity
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.infoagent.ui.theme.InfoAgentTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
// Robolectric 4.14 uses Android S native graphics through SDK 34; child shader.eval needs the SDK 35 native backend.
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DockGlassVisualTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun android35NativeSkiaCompilesTheActualRefractionShader() {
        val shader = RuntimeShader(DOCK_REFRACTION_SHADER)
        shader.setFloatUniform("bounds", 194f, 108f)
        shader.setFloatUniform("strength", 1f)
        shader.setFloatUniform("darkMode", 1f)
        assertNotNull(RenderEffect.createRuntimeShaderEffect(shader, "scene"))
    }

    @Test fun fallbackIsExplicitAndNeverPretendsToRefract() {
        assertEquals(DockOptics.Translucent, dockOptics(30, true))
        assertEquals(DockOptics.Translucent, dockOptics(34, false))
        assertEquals(DockOptics.Registered, dockOptics(31, true))
        assertEquals(DockOptics.Registered, dockOptics(32, true))
        assertEquals(DockOptics.Refracted, dockOptics(33, true))
        assertEquals(0f, dockLensPosition(0f, 360f, 4f, 3))
        assertEquals(1f, dockLensPosition(180f, 360f, 4f, 3))
        assertEquals(2f, dockLensPosition(360f, 360f, 4f, 3))
    }

    @Test fun darkModeLiveUnderlayDragThroughAllTabs() = exercise(true)
    @Test fun lightModeLiveUnderlayDragThroughAllTabs() = exercise(false)

    private val items = listOf(
        DockItem("today", "今日", Icons.Outlined.Home),
        DockItem("messages", "消息", Icons.Outlined.ChatBubbleOutline),
        DockItem("agent", "简报", Icons.Outlined.AutoAwesome),
    )
    private val titles = listOf("今日计划", "消息收录", "晚间简报")
    private val examples = listOf(
        listOf("20:30 前交实训手簿", "可能待回复 · 阿杰", "把今天的测量数据发给小林"),
        listOf("工程测量班 · 19:58", "实训地点改到二号楼 302", "阿杰 · 明天 8 点在实训楼门口"),
        listOf("明天实训换教室", "两个人可能在等回复", "先核对 20:30 的提交提醒"),
    )

    private fun exercise(dark: Boolean) {
        val picks = mutableListOf<String>()
        compose.setContent {
            InfoAgentTheme(darkTheme = dark) {
                var page by remember { mutableIntStateOf(0) }
                val scene = rememberGraphicsLayer()
                val backdrop = remember(scene) { DockBackdrop(scene) }
                Box(
                    Modifier.fillMaxSize()
                        .background(MaterialTheme.colorScheme.background)
                        .testTag("review-frame"),
                ) {
                    ReviewFixture(page, backdrop)
                    FloatingGlassDock(
                        items, items[page].route, onSelect = { target ->
                            picks.add(target.route)
                            page = items.indexOf(target).coerceAtLeast(0)
                        },
                        modifier = Modifier.align(Alignment.BottomCenter), backdrop = backdrop,
                    )
                }
            }
        }
        val dock = compose.onNodeWithTag("liquid-dock")
        val lens = compose.onNodeWithTag("liquid-dock-lens", useUnmergedTree = true)
        fun bounds() = lens.fetchSemanticsNode().boundsInRoot
        for (from in 0..2) {
            val to = (from + 1) % 3
            compose.onNodeWithText(titles[from]).assertIsDisplayed()
            val idle = bounds()
            dock.performTouchInput {
                down(centerLeft + Offset(width * (from + 0.5f) / 3f, 0f))
                moveTo(centerLeft + Offset(width * (to + 0.5f) / 3f, 0f))
            }
            compose.waitForIdle()
            val held = bounds()
            assertTrue("lens should grow at dark=$dark/$from: idle=$idle held=$held", held.width > idle.width * 1.20f)
            assertTrue("lens should follow the finger at dark=$dark/$from", kotlin.math.abs(held.center.x - idle.center.x) > 30f)
            assertEquals("drag is only a preview", from, picks.size)
            items.forEach { compose.onNodeWithText(it.label).assertIsDisplayed() }
            dock.performTouchInput { up() }
            compose.waitForIdle()
            assertEquals(items[to].route, picks.last())
            compose.onNodeWithText(titles[to]).assertIsDisplayed()
            assertEquals("lens settles back to idle width", idle.width, bounds().width, 3f)
        }
    }

    @Composable
    private fun ReviewFixture(page: Int, backdrop: DockBackdrop) {
        // Normal opaque cards, thin separations and text deliberately continue behind the rail.
        Column(
            Modifier.fillMaxSize().recordBackdrop(backdrop).padding(horizontal = 19.dp),
            verticalArrangement = Arrangement.Bottom,
        ) {
            Text(titles[page], style = MaterialTheme.typography.displaySmall)
            Spacer(Modifier.height(14.dp))
            examples[page].forEachIndexed { index, text ->
                Box(
                    Modifier.fillMaxWidth().padding(bottom = 3.dp)
                        .background(MaterialTheme.colorScheme.surfaceContainerLow, RoundedCornerShape(14.dp))
                        .padding(start = 12.dp + (index * 6).dp, top = 17.dp, bottom = 17.dp),
                ) {
                    Text(text, color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.bodyMedium)
                }
            }
            Text("工程测量班 · 微信 ／ QQ", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 9.dp))
        }
    }
}
