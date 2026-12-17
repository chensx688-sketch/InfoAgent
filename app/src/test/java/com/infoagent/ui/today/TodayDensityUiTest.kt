package com.infoagent.ui.today

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import com.infoagent.InfoAgentAppUi
import com.infoagent.data.db.ConversationEntity
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.MemoItemEntity
import com.infoagent.data.db.WechatMessageEntity
import com.infoagent.data.util.DayBoundary
import com.infoagent.ui.theme.InfoAgentTheme
import kotlinx.coroutines.runBlocking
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
