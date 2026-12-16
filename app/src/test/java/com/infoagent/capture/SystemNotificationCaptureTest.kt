package com.infoagent.capture

import android.app.Application
import android.app.Notification
import android.app.Person
import android.os.UserHandle
import android.service.notification.StatusBarNotification
import androidx.test.core.app.ApplicationProvider
import com.infoagent.data.db.InfoAgentDatabase
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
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
        } finally {
            controller.destroy()
        }
    }
}
