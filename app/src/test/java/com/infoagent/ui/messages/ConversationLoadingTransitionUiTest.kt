package com.infoagent.ui.messages

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.viewModelScope
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.repo.IncomingMessage
import com.infoagent.data.repo.IngestResult
import com.infoagent.data.repo.MessageRepository
import com.infoagent.ui.nav.AppNavHost
import com.infoagent.ui.nav.LocalWorkspacePaneActive
import com.infoagent.ui.theme.InfoAgentTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w320dp-h740dp-xhdpi")
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class ConversationLoadingTransitionUiTest {
    @org.junit.Before
    fun resetTestDatabase() {
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<Application>()
        InfoAgentDatabase.resetSingletonForTest()
        app.deleteDatabase("info_agent.db")
    }

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private var ownDb: InfoAgentDatabase? = null
    private var ownVm: MessagesViewModel? = null

    @After fun close() {
        ownVm?.viewModelScope?.cancel()
        ownDb?.close()
    }

    private suspend fun seed(db: InfoAgentDatabase, label: String): Long =
        (MessageRepository(db).ingest(IncomingMessage(
            "wechat", label, label, "合成老师", "IN", "text",
            "请把测量验收记录发给我", System.currentTimeMillis(),
        )) as IngestResult.Created).id

    private fun await(text: String) = compose.waitUntil(15_000) {
        compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
    }

    @Test fun gatedRoomReadAndOutgoingPaneNeverRenderFalseEmptyButConfirmedEmptyDoes() {
        val app = compose.activity.application
        val db = InfoAgentDatabase.build(app, "workspace-message-pending-room.db").also { ownDb = it }
        val label = "冷启动合成会话"
        val messageId = runBlocking { seed(db, label) }
        val entered = CompletableDeferred<Unit>()
        val allowRead = CompletableDeferred<Unit>()
        val vm = MessagesViewModel(app, db) {
            entered.complete(Unit)
            allowRead.await()
        }.also { ownVm = it }
        val active = mutableStateOf(true)
        compose.setContent {
            InfoAgentTheme(darkTheme = true) {
                // The deck's inactive semantics conceal descendants by design.
                // This host exposes the actual composable's outgoing branch for assertion.
                CompositionLocalProvider(LocalWorkspacePaneActive provides active.value) { MessagesScreen(vm) }
            }
        }
        compose.waitUntil(15_000) { entered.isCompleted }
        compose.onNodeWithText("正在读取本机消息…").assertIsDisplayed()
        compose.onNodeWithTag("messages-confirmed-empty").assertDoesNotExist()
        compose.runOnIdle { active.value = false }
        compose.onNodeWithTag("messages-confirmed-empty").assertDoesNotExist()
        allowRead.complete(Unit)
        await(label)
        compose.onNodeWithText(label).assertIsDisplayed()
        compose.onNodeWithTag("messages-confirmed-empty").assertDoesNotExist()

        compose.runOnIdle { active.value = true }
        compose.onNodeWithText(label).assertIsDisplayed()
        runBlocking { assertTrue(MessageRepository(db).deleteMessage(messageId)) }
        compose.waitUntil(15_000) {
            compose.onAllNodes(androidx.compose.ui.test.hasTestTag("messages-confirmed-empty"))
                .fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("messages-confirmed-empty").assertIsDisplayed()
        compose.runOnIdle { active.value = false }
        compose.onNodeWithTag("messages-confirmed-empty").assertDoesNotExist()
        compose.runOnIdle { active.value = true }
        compose.onNodeWithTag("messages-confirmed-empty").assertIsDisplayed()
    }

    @Test fun realDockCanQuicklyTapDragCancelAndReturnToTheSameNonemptyMessages() {
        val db = InfoAgentDatabase.get(compose.activity.applicationContext)
        val label = "快速切页合成会话"
        runBlocking { seed(db, label) }
        compose.setContent { InfoAgentTheme(darkTheme = false) { AppNavHost(startRoute = "messages") } }
        await(label)
        fun tab(title: String) = compose.onNode(hasText(title) and hasClickAction() and hasAnyAncestor(hasTestTag("liquid-dock")))
        fun checkMessages() {
            tab("消息").assertIsSelected()
            compose.onNodeWithText(label).assertIsDisplayed()
            compose.onNodeWithTag("messages-confirmed-empty").assertDoesNotExist()
        }
        fun tap(title: String) {
            tab(title).performClick()
            tab(title).assertIsSelected()
            compose.onNodeWithTag("messages-confirmed-empty").assertDoesNotExist()
        }
        checkMessages()
        tap("今日")
        tap("简报")
        tap("消息")
        checkMessages()
        val dock = compose.onNodeWithTag("liquid-dock")
        dock.performTouchInput {
            down(centerLeft + Offset(width * .50f, 0f))
            moveTo(centerLeft + Offset(width * .83f, 0f))
        }
        tab("消息").assertIsSelected()
        dock.performTouchInput { cancel() }
        checkMessages()
        dock.performTouchInput {
            down(centerLeft + Offset(width * .50f, 0f))
            moveTo(centerLeft + Offset(width * .83f, 0f))
            up()
        }
        tab("简报").assertIsSelected()
        compose.onNodeWithTag("messages-confirmed-empty").assertDoesNotExist()
        tap("消息")
        checkMessages()
    }
}