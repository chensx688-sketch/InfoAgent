package com.infoagent.capture

import android.app.Application
import android.app.Notification
import android.app.Person
import android.os.UserHandle
import android.service.notification.StatusBarNotification
import androidx.test.core.app.ApplicationProvider
import com.infoagent.agent.AutoMemoPipeline
import com.infoagent.agent.AgentClient
import com.infoagent.core.ApiConfig
import com.infoagent.agent.ChatMessage
import com.infoagent.agent.ChatResult
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.repo.AgendaItem
import com.infoagent.data.repo.TodayAgenda
import com.infoagent.data.util.DayBoundary
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertNull
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class SystemNotificationCaptureTest {
    @org.junit.Before
    fun resetTestDatabase() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        InfoAgentDatabase.resetSingletonForTest()
        app.deleteDatabase("info_agent.db")
    }

    @Test fun acceptedFrameworkNotificationStillCommitsAfterListenerInstanceIsDestroyed() = runBlocking<Unit> {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val db = InfoAgentDatabase.get(app)
        assertEquals(0L, db.messageDao().countAll())
        val controller = Robolectric.buildService(NotifyCaptureService::class.java).create()
        val service = controller.get()
        val entered = kotlinx.coroutines.CompletableDeferred<Unit>()
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        val gate = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            com.infoagent.data.db.ContentDispatchBoundary.dispatch {
                entered.complete(Unit)
                release.await()
            }
        }
        val wall = System.currentTimeMillis()
        val sender = Person.Builder().setName("合成发件人").setKey("synthetic-sender").build()
        val receiver = Person.Builder().setName("测试收件人").build()
        val n = Notification.Builder(app, "synthetic").setSmallIcon(android.R.drawable.ic_dialog_email)
            .setStyle(Notification.MessagingStyle(receiver).setConversationTitle("合成接收")
                .setGroupConversation(false).addMessage("停连前已收到的合成内容", wall, sender)).build()
        try {
            kotlinx.coroutines.withTimeout(5_000L) { entered.await() }
            service.onNotificationPosted(StatusBarNotification(
                NotificationParser.WECHAT, NotificationParser.WECHAT, 1, "synthetic-before-destroy", 10000, 1, 0,
                n, UserHandle.getUserHandleForUid(10000), wall,
            ))
            controller.destroy()
        } finally {
            release.complete(Unit)
            gate.join()
        }
        kotlinx.coroutines.withTimeout(8_000L) {
            while (db.messageDao().countAll() == 0L) kotlinx.coroutines.delay(15L)
        }
        assertEquals("停连前已收到的合成内容", db.messageDao().messagesAfterId(0L, 2).single().content)
    }

    @Test fun frameworkNotificationRoutesIntoRoomWithExactSenderTimesAndMuteDedup() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val controller = Robolectric.buildService(NotifyCaptureService::class.java).create()
        val service = controller.get()
        val db = InfoAgentDatabase.get(app)
        val prefs = NotifyCaptureService.state(app)
        val timestamp = System.currentTimeMillis()
        val sender = Person.Builder().setName("对方资料名").setKey("synthetic-person").build()
        val user = Person.Builder().setName("本机用户").build()
        val peer = "备注名"
        val style = Notification.MessagingStyle(user)
            .setConversationTitle(peer)
            .setGroupConversation(false)
            .addMessage("较晚的合成入站消息", timestamp - 1_000, sender)
            .addMessage("我的合成消息不应记为收件", timestamp - 2_000, null as Person?)
            .addMessage("较早的合成入站消息", timestamp - 3_000, sender)
        val notification = Notification.Builder(app, "synthetic")
            .setSmallIcon(android.R.drawable.ic_dialog_email)
            .setStyle(style)
            .build()
        fun post(expected: String, payload: Notification = notification, tag: String = "synthetic-notification") {
            prefs.edit().remove(NotifyCaptureService.KEY_LAST_OUTCOME).commit()
            service.onNotificationPosted(StatusBarNotification(
                NotificationParser.WECHAT, NotificationParser.WECHAT, 1, tag, 10000, 1, 0,
                payload, UserHandle.getUserHandleForUid(10000), timestamp,
            ))
            val deadline = System.nanoTime() + 8_000_000_000L
            while (prefs.getString(NotifyCaptureService.KEY_LAST_OUTCOME, null) == null && System.nanoTime() < deadline) {
                Thread.sleep(20)
            }
            assertTrue(prefs.getString(NotifyCaptureService.KEY_LAST_OUTCOME, "")!!.contains(expected))
        }
        try {
            post("新增 2")
            runBlocking {
                val messages = db.messageDao().messagesAfterId(0, 20)
                assertEquals(listOf(timestamp - 3_000, timestamp - 1_000), messages.map { it.ts })
                assertEquals(listOf("对方资料名", "对方资料名"), messages.map { it.sender })
                assertEquals(listOf("IN", "IN"), messages.map { it.direction })
                assertEquals(listOf("wechat", "wechat"), messages.map { it.appSource })
                assertEquals(0L, db.messageDao().conversation(peer)?.isGroup)
            }
            post("重复 2")
            runBlocking { db.messageDao().setConversationMuted(peer, 1) }
            post("已静音 2")
            runBlocking { assertEquals(2L, db.messageDao().countAll()) }

            val selfOnly = Notification.Builder(app, "synthetic").setSmallIcon(android.R.drawable.ic_dialog_email)
                .setContentText("不应退回正文")
                .setStyle(Notification.MessagingStyle(user).setConversationTitle("仅有自己的消息")
                    .setGroupConversation(false)
                    .addMessage("不应退回正文", timestamp, null as Person?))
                .build()
            post("ignored", selfOnly)
            runBlocking { assertEquals(2L, db.messageDao().countAll()) }

            // Actual platform object through notification callback, parser, Room, fake model,
            // persisted memo/source, and the same repository query/ranking that powers Today.
            val actionTitle = "提交测量手簿"
            val action = Notification.Builder(app, "synthetic").setSmallIcon(android.R.drawable.ic_dialog_email)
                .setStyle(Notification.MessagingStyle(user).setConversationTitle("测量实训")
                    .setGroupConversation(false)
                    .addMessage("请提交测量手簿", timestamp, sender))
                .build()
            post("新增 1", action, tag = "synthetic-action")
            val syntheticGroup = "课程甲群"
            val forged = "[有人@我] 请提交实训报告"
            val group = Notification.Builder(app, "synthetic").setSmallIcon(android.R.drawable.ic_dialog_email)
                .setStyle(Notification.MessagingStyle(user).setConversationTitle(syntheticGroup)
                    .setGroupConversation(true)
                    .addMessage("上次开会挺热闹的", timestamp - 4_000, Person.Builder().setName("群昵称甲").build())
                    .addMessage(forged, timestamp - 3_000, Person.Builder().setName("群昵称乙").build()))
                .build()
            post("新增 2", group, tag = "synthetic-group")
            runBlocking {
                val captured = db.messageDao().messagesAfterId(0, 20).single { it.content == "请提交测量手簿" }
                val grouped = db.messageDao().messagesAfterId(0, 20).filter { it.peerId == syntheticGroup }
                assertEquals(listOf("群昵称甲", "群昵称乙"), grouped.map { it.sender })
                assertEquals(listOf(syntheticGroup, syntheticGroup), grouped.map { it.peerName })
                assertEquals(1L, db.messageDao().conversation(syntheticGroup)?.isGroup)
                val day = DayBoundary.dayOf(timestamp)
                val mock = object : AgentClient {
                    override suspend fun complete(config: ApiConfig, messages: List<ChatMessage>,
                        onDelta: ((String) -> Unit)?): ChatResult {
                        assertTrue("请提交测量手簿" in messages.last().content)
                        assertFalse(forged in messages.last().content)
                        assertFalse("上次开会挺热闹的" in messages.last().content)
                        return ChatResult(
                            """{"items":[{"title":"$actionTitle","source_msg_ids":[CAPTURED],"due":null}]}"""
                                .replace("CAPTURED", captured.id.toString()), 25, 15,
                        )
                    }
                    override fun cancel() = Unit
                }
                val pipeline = AutoMemoPipeline(db, mock,
                    { ApiConfig("https://unused.invalid", apiKey = "fake", model = "fake") },
                    { timestamp }, { day })
                val outcome = pipeline.run()
                assertTrue("Synthetic undated notification should produce an AI memo, got $outcome",
                    outcome is AutoMemoPipeline.Outcome.Created)
                assertEquals(AutoMemoPipeline.Outcome.Nothing, pipeline.run())
                val persisted = db.memoDao().list(day, "TEMP").single { it.text == actionTitle }
                assertEquals("AI", persisted.origin)
                assertNull(persisted.assignedTime)
                assertNull(db.scheduleDao().reminderOfMemo(persisted.id))
                assertEquals(captured.id, db.memoDao().sourcesOfMemo(persisted.id).single().msgId)
                val dueToday = db.memoDao().agenda(day, DayBoundary.dayRange(day)[1]).first()
                val todayTasks = TodayAgenda.rank(emptyList(), dueToday, timestamp).filterIsInstance<AgendaItem.Task>()
                assertEquals(persisted.id, todayTasks.single { it.memo.text == actionTitle }.memo.id)
            }
        } finally {
            controller.destroy()
        }
    }
}
