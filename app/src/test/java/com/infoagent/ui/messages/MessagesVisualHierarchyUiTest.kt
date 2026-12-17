package com.infoagent.ui.messages

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.infoagent.InfoAgentAppUi
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.repo.IncomingMessage
import com.infoagent.data.repo.MessageRepository
import com.infoagent.ui.theme.InfoAgentTheme
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w320dp-h640dp-xhdpi")
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class MessagesVisualHierarchyUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun compactDarkToolbarKeepsControlsAndRealSearchWhileSourceAndAuthorStayReadablyDistinct() {
        val app = compose.activity.applicationContext
        InfoAgentDatabase.resetSingletonForTest()
        app.deleteDatabase("info_agent.db")
        val db = InfoAgentDatabase.get(app)
        val repository = MessageRepository(db)
        val now = System.currentTimeMillis()
        runBlocking {
            repository.ingest(IncomingMessage("qq", "synthetic-group", "合成实训组", "合成组员", "IN", "text",
                "请核对新图纸", now, isGroup = true))
            repository.ingest(IncomingMessage("wechat", "synthetic-same", "合成相同标题", "微信联系人", "IN", "text",
                "合成微信原话", now - 60_000L))
            repository.ingest(IncomingMessage("qq", "synthetic-same", "合成相同标题", "QQ联系人", "IN", "text",
                "合成 QQ 原话", now - 120_000L))
        }
        compose.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, 1.5f)) {
                InfoAgentTheme(darkTheme = true) { InfoAgentAppUi(initialRoute = "messages") }
            }
        }
        val authorBody = "合成组员：请核对新图纸"
        compose.waitUntil(15_000) {
            compose.onAllNodes(hasText(authorBody), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(authorBody, useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("微信通知", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("合成微信原话", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("合成 QQ 原话", useUnmergedTree = true).assertExists()
        val search = compose.onNodeWithContentDescription("搜索聊天原话")
        val more = compose.onNodeWithContentDescription("更多操作")
        val settings = compose.onNodeWithContentDescription("设置")
        for (control in listOf(search, more, settings)) {
            control.assertIsDisplayed().assertHasClickAction().assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
        }
        search.performClick()
        val editable = SemanticsMatcher.keyIsDefined(SemanticsActions.SetText)
        compose.waitUntil(15_000) { compose.onAllNodes(editable).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(editable).assertIsDisplayed()
    }
}
