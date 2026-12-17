package com.infoagent.ui.design

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Home
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.infoagent.ui.theme.InfoAgentTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w320dp-h720dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DockLocalFrostUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val items = listOf(
        DockItem("today", "今日", Icons.Outlined.Home),
        DockItem("messages", "消息", Icons.Outlined.ChatBubbleOutline),
        DockItem("agent", "简报", Icons.Outlined.AutoAwesome),
    )

    @Test fun localGlassDrawsATrueOpaqueReadableBodyOverBlackAndWhite() = materialDoesNotReadThrough(DockFrostMode.Local, false)
    @Test fun lightFallbackDoesNotDuplicateDarkTextOverHighContrastContent() =
        materialDoesNotReadThrough(DockFrostMode.Lightweight, true)

    @Test fun darkGlassAlsoKeepsItsBodyFreeOfUnderlyingText() {
        materialDoesNotReadThrough(DockFrostMode.Local, true)
    }

    @Test fun brightFallbackKeepsTheSameIsolation() = materialDoesNotReadThrough(DockFrostMode.Lightweight, false)

    @Test fun acceptedReleasePulsesOnceAndASecondTouchWithoutReleaseCannotReplayIt() {
        val event = mutableStateOf(0 to false)
        var frame: State<Float>? = null
        compose.setContent {
            val (release, held) = event.value
            val pulse = rememberFrostPulse(true, release, held)
            SideEffect { frame = pulse }
            Box(Modifier.height(64.dp))
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        try {
            compose.runOnUiThread { event.value = 1 to false }
            val samples = List(16) {
                compose.mainClock.advanceTimeByFrame()
                var value = 0f
                compose.runOnUiThread { value = frame!!.value }
                value
            }
            assertTrue("accepted release should have one visible pulse; samples=$samples", samples.max() > .12f)
            compose.mainClock.advanceTimeBy(168L)
            compose.runOnUiThread { assertEquals(0f, frame!!.value, .001f) }
            compose.runOnUiThread { event.value = 1 to true }
            compose.mainClock.advanceTimeBy(64L)
            compose.runOnUiThread { event.value = 1 to false }
            compose.mainClock.advanceTimeBy(80L)
            compose.runOnUiThread { assertEquals("cancel must not replay a previous pulse", 0f, frame!!.value, .001f) }
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    @Test fun changingOnlyTheReleaseToggleNeverReplaysAPreviousAcceptedRelease() {
        val enable = mutableStateOf(true)
        val accepted = mutableIntStateOf(0)
        var frame: State<Float>? = null
        compose.setContent {
            val pulse = rememberFrostPulse(enable.value, accepted.intValue, false)
            SideEffect { frame = pulse }
            Box(Modifier.height(64.dp))
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        try {
            fun sampleFrame(): Float {
                compose.mainClock.advanceTimeByFrame()
                var captured = 0f
                compose.runOnUiThread { captured = frame!!.value }
                return captured
            }
            compose.runOnUiThread { accepted.intValue++ }
            // The effect can start a frame or two after the accepted event. Disable while a
            // positive frame is actually observed instead of guessing the frame wall time.
            val initial = mutableListOf<Float>()
            for (index in 0 until 16) {
                initial += sampleFrame()
                if (initial.last() > .12f) break
            }
            assertTrue("the control must start a real pulse before disabling: $initial", initial.last() > .12f)
            compose.runOnUiThread { enable.value = false }
            assertTrue("disabled material must stay still", List(12) { sampleFrame() }.all { it < .001f })
            compose.runOnUiThread { accepted.intValue++ }
            assertTrue("disabled release must not start a pulse", List(12) { sampleFrame() }.all { it < .001f })
            compose.runOnUiThread { enable.value = true }
            assertTrue("turning rebound back on must not replay", List(12) { sampleFrame() }.all { it < .001f })
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    private fun materialDoesNotReadThrough(mode: DockFrostMode, dark: Boolean) {
        fun pixelFrame(underlay: Color) = ImageBitmap(260, 108).also { frame ->
            CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(frame), Size(260f, 108f)) {
                drawRect(underlay)
                inset(horizontal = 12f, vertical = 23f) {
                    val paint = dockFrostDrawing(size, 4f, .68f, dark, false, mode, 3)
                    paint(1.33f, .65f, 0f)
                }
            }
        }.toPixelMap()
        val first = pixelFrame(Color.Black)
        val second = pixelFrame(Color.White)
        assertNotEquals("underlay really changed", first[1, 1], second[1, 1])
        for (x in listOf(0.17f, .5f, .72f)) {
            for (y in listOf(.40f, .5f, .60f)) {
                val col = (first.width * x).toInt()
                val row = (first.height * y).toInt()
                assertEquals("no scene bleed at $x/$y", first[col, row], second[col, row])
                assertNotEquals(first[1, 1], first[col, row])
            }
        }
    }

    @Test fun localGlassKeepsRealDragReleaseAndCancelAt320DpWithLargeText() =
        exerciseGestures(DockFrostMode.Local, false)

    @Test fun lightweightGlassKeepsTheSameHitBoxesAndGesturesInDark() =
        exerciseGestures(DockFrostMode.Lightweight, true)

    @Test fun fastDarkDragStillCommitsOnlyOnRelease() {
        exerciseGestures(DockFrostMode.Local, true, firstMoveMillis = 16L)
    }

    private fun exerciseGestures(
        mode: DockFrostMode, dark: Boolean, firstMoveMillis: Long = 200L,
    ) {
        val picks = mutableListOf<String>()
        val previews = mutableListOf<DockTabPreview>()
        compose.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(
                LocalDensity provides Density(density, 1.5f),
                LocalDockFrostMode provides mode,
            ) {
                InfoAgentTheme(darkTheme = dark) {
                    var active by remember { mutableIntStateOf(0) }
                    FloatingGlassDock(items, currentRoute = items[active].route,
                        onSelect = { picks += it.route; active = items.indexOf(it) },
                        onTabPreview = { it?.let(previews::add) })
                }
            }
        }
        val dock = compose.onNodeWithTag("liquid-dock")
        compose.onNodeWithTag("liquid-dock-frost-rail").assertIsDisplayed()
        compose.onNodeWithTag("liquid-dock-lens").assertDoesNotExist()
        for (item in items) compose.onNodeWithText(item.label).assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        dock.performTouchInput {
            down(Offset(width * .16f, height * .5f))
            moveTo(Offset(width * .84f, height * .5f), delayMillis = firstMoveMillis)
        }
        compose.runOnIdle { assertTrue(picks.isEmpty()); assertTrue(previews.isNotEmpty()) }
        compose.onNodeWithText("今日").assertIsSelected()
        dock.performTouchInput { up() }
        compose.onNodeWithText("简报").assertIsSelected()
        compose.runOnIdle { assertEquals(listOf("agent"), picks) }
        dock.performTouchInput {
            down(Offset(width * .84f, height * .5f))
            moveTo(Offset(width * .50f, height * .5f))
            moveTo(Offset(width * .50f, -height.toFloat()))
            up()
        }
        compose.onNodeWithText("简报").assertIsSelected()
        compose.runOnIdle { assertEquals(listOf("agent"), picks) }
        dock.performTouchInput {
            down(Offset(width * .50f, height * .5f))
            up()
        }
        compose.onNodeWithText("消息").assertIsSelected()
        compose.runOnIdle { assertEquals(listOf("agent", "messages"), picks) }
    }
}
