package com.infoagent.ui.today

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.unit.Density
import com.infoagent.InfoAgentAppUi
import com.infoagent.data.db.ConversationEntity
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.MemoItemEntity
import com.infoagent.data.db.WechatMessageEntity
import com.infoagent.data.util.DayBoundary
import com.infoagent.ui.theme.InfoAgentTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h914dp-xhdpi")
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class TodayDensityUiTest : TodayDensityFixture() {
    @Test fun lightShowsSignalsAndActionsAtOnePointTwoFive() = exercise(false)
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h914dp-xhdpi")
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class TodayDarkDensityUiTest : TodayDensityFixture() {
    @Test fun darkShowsTheSameSignalsAndActionsAtOnePointTwoFive() = exercise(true)
}

/** Separate classes intentionally fork the Windows native SQLite worker and its singleton. */
abstract class TodayDensityFixture {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    protected fun exercise(dark: Boolean) {
        val context = compose.activity.applicationContext
        InfoAgentDatabase.resetSingletonForTest()
        context.deleteDatabase("info_agent.db")
        val db = InfoAgentDatabase.get(context)
        val day = DayBoundary.today()
        val now = System.currentTimeMillis()
        val important = "实训地点改到二号楼 302，记得带尺子。"
        val evidence = "QQ synthetic source: submit the fieldwork notebook"
        runBlocking {
            val anchor = db.messageDao().insert(WechatMessageEntity(peerId = "fixture-qq", peerName = "QQ fixture",
                direction = "IN", msgType = "text", content = evidence, appSource = "qq", ts = now,
                firstTs = now, lastTs = now, dedupKey = "fixture-qq-original"))
            db.memoDao().insert(MemoItemEntity(kind = "TEMP", cycleDate = day, text = "提交实训测量手簿",
                sortOrder = 0, assignedTime = now, sourceApp = "qq", sourceMsgId = anchor,
                origin = "AI", createdAt = now, updatedAt = now))
            repeat(8) { i ->
                db.memoDao().insert(MemoItemEntity(kind = "TEMP", cycleDate = day, text = "稍后待办 $i",
                    sortOrder = i + 1L, createdAt = now, updatedAt = now))
            }
            listOf("明天早上 8 点到实训楼门口，可以吗？", "能不能把今天的测量数据发我一份？", important)
                .forEachIndexed { index, text ->
                    val peer = "fixture-$index"
                    val timestamp = now - index
                    db.messageDao().insertConversationIgnore(ConversationEntity(peerId = peer,
                        name = "合成会话 $index", priority = if (index == 2) 1 else 0, lastTs = timestamp))
                    db.messageDao().insert(WechatMessageEntity(peerId = peer, peerName = "合成会话 $index",
                        direction = "IN", msgType = "text", content = text, ts = timestamp,
                        firstTs = timestamp, lastTs = timestamp, dedupKey = peer))
                }
        }
        compose.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, 1.25f)) {
                InfoAgentTheme(darkTheme = dark) { InfoAgentAppUi() }
            }
        }
        compose.waitUntil(15_000) { compose.onAllNodes(hasText("提交实训测量手簿")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("全部备忘").assertIsDisplayed()
        compose.onNodeWithContentDescription("添加待办").assertIsDisplayed()
        compose.onNodeWithText("AI 整理 · QQ · 查看原话").assertIsDisplayed()
        compose.onNodeWithText(important).assertIsDisplayed()
        compose.onNodeWithText("AI 整理 · QQ · 查看原话").performClick()
        compose.waitUntil(15_000) { compose.onAllNodes(hasText(evidence)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(evidence).assertIsDisplayed()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w320dp-h640dp-xhdpi")
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class TodayLightSmallDensityUiTest : TodaySmallDensityFixture() {
    @Test fun upperPriorityIsUniqueAndRealActionsFitAtOnePointThree() = exercise(false, 1.3f)
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w320dp-h640dp-xhdpi")
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class TodayDarkSmallDensityUiTest : TodaySmallDensityFixture() {
    @Test fun upperPriorityIsUniqueAndRealActionsFitAtOnePointFive() = exercise(true, 1.5f)
}

abstract class TodaySmallDensityFixture {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    protected fun exercise(dark: Boolean, font: Float) {
        val context = compose.activity.applicationContext
        InfoAgentDatabase.resetSingletonForTest()
        context.deleteDatabase("info_agent.db")
        val db = InfoAgentDatabase.get(context)
        val day = DayBoundary.today()
        val now = System.currentTimeMillis()
        val first = "合成重点：交实训测量手簿"
        val second = "合成普通：对照两组记录"
        runBlocking {
            db.memoDao().insert(MemoItemEntity(kind = "TEMP", cycleDate = day, text = first,
                sortOrder = 0, assignedTime = now, createdAt = now, updatedAt = now))
            db.memoDao().insert(MemoItemEntity(kind = "TEMP", cycleDate = day, text = second,
                sortOrder = 1, createdAt = now, updatedAt = now))
        }
        compose.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, font)) {
                InfoAgentTheme(darkTheme = dark) { InfoAgentAppUi() }
            }
        }
        compose.waitUntil(15_000) {
            compose.onAllNodes(hasText(first), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        val hero = hasTestTag("today-primary-agenda")
        val allMemos = compose.onNodeWithText("全部备忘")
        val add = compose.onNodeWithContentDescription("添加待办")
        compose.onNodeWithTag("today-primary-agenda").assertIsDisplayed()
        compose.onNode(hasText(first) and hasAnyAncestor(hero), useUnmergedTree = true).assertIsDisplayed()
        compose.onNode(hasText(second) and !hasAnyAncestor(hero), useUnmergedTree = true).assertExists()
        allMemos.assertIsDisplayed().assertHasClickAction()
        add.assertIsDisplayed().assertHasClickAction()
        val minTargets = 48f * compose.activity.resources.displayMetrics.density - 0.6f
        val completion = compose.onNode(hasContentDescription("完成待办") and hasAnyAncestor(hero))
        for (action in listOf(add, allMemos, completion)) {
            val visible = action.assertHasClickAction().fetchSemanticsNode().boundsInRoot
            assertTrue("48dp target: $visible", visible.width >= minTargets && visible.height >= minTargets)
        }
        compose.onNode(hasText(first)).performClick()
        compose.waitUntil(15_000) {
            compose.onAllNodes(hasText("待办详情")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("待办详情").assertIsDisplayed()
        compose.onNodeWithText(first).assertIsDisplayed()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w320dp-h640dp-xhdpi")
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class TodayLongGroupMetadataUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun enoughRoomForClockWhileLongGroupAloneEllipsizes() {
        val context = compose.activity.applicationContext
        InfoAgentDatabase.resetSingletonForTest()
        context.deleteDatabase("info_agent.db")
        val db = InfoAgentDatabase.get(context)
        val now = System.currentTimeMillis()
        val peer = "合成实训超长群名" + "WideSurveyMeasurementGroup".repeat(10) + "分组"
        val content = "合成通知：全组务必确认实训楼集合时间"
        val id = runBlocking {
            db.messageDao().insertConversationIgnore(ConversationEntity(peerId = "long-group",
                name = peer, priority = 1, isGroup = 1L, lastTs = now))
            db.messageDao().insert(WechatMessageEntity(peerId = "long-group", peerName = peer,
                sender = "合成同学", direction = "IN", msgType = "text", content = content,
                appSource = "qq", ts = now, firstTs = now, lastTs = now, flagged = 1L,
                dedupKey = "today-synthetic-long-name"))
        }
        compose.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, 1.5f)) {
                InfoAgentTheme(darkTheme = true) { InfoAgentAppUi() }
            }
        }
        compose.waitUntil(15_000) {
            compose.onAllNodes(hasText(content), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        val group = compose.onNodeWithTag("today-note-peer-$id", useUnmergedTree = true)
        val clock = compose.onNodeWithTag("today-note-time-$id", useUnmergedTree = true)
        try {
            group.assertIsDisplayed()
            clock.assertIsDisplayed()
        } catch (e: AssertionError) {
            val roots = compose.onAllNodes(isRoot(), useUnmergedTree = true)
            throw AssertionError(roots.fetchSemanticsNodes().indices.joinToString("\n") {
                roots[it].printToString(maxDepth = 16)
            }, e)
        }
        val groupText = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        val timeText = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        group.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult) {
            assertTrue(it(groupText))
        }
        clock.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult) {
            assertTrue(it(timeText))
        }
        org.junit.Assert.assertEquals(peer, groupText.single().layoutInput.text.text)
        org.junit.Assert.assertEquals(com.infoagent.ui.util.TimeFormat.clock(now), timeText.single().layoutInput.text.text)
        val groupInput = groupText.single().layoutInput
        val clockInput = timeText.single().layoutInput
        assertTrue("Only the constrained name may ellipsize",
            groupInput.overflow == androidx.compose.ui.text.style.TextOverflow.Ellipsis &&
                groupInput.maxLines == 1 && groupInput.constraints.hasBoundedWidth)
        // The headless font backend reports synthetic glyph widths (6 px for HH:mm).
        // Check that the separately measured label gets useful room, independent of the
        // truncated name; native AVD text rendering is checked separately.
        val usableTimeWidth = (72f * compose.activity.resources.displayMetrics.density).toInt()
        assertTrue("Clock receives enough independent width: ${clockInput.constraints}",
            clockInput.overflow != androidx.compose.ui.text.style.TextOverflow.Ellipsis &&
                clockInput.constraints.maxWidth >= usableTimeWidth)
        val groupBounds = group.fetchSemanticsNode().boundsInRoot
        val timeBounds = clock.fetchSemanticsNode().boundsInRoot
        assertTrue("Clock occupies its own visible end of the same line",
            groupBounds.right <= timeBounds.left && timeBounds.width > 0f &&
                kotlin.math.abs(groupBounds.center.y-timeBounds.center.y) < 2f)
    }
}
