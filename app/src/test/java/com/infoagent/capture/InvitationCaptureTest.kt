package com.infoagent.capture

import android.app.Application
import android.app.Notification
import android.app.Person
import android.os.UserHandle
import android.service.notification.StatusBarNotification
import androidx.test.core.app.ApplicationProvider
import com.infoagent.data.db.InfoAgentDatabase
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class InvitationCaptureTest {
    @Test fun frameworkCapturesOrdinaryInvitationLocallyButNeverAsAutomaticInput() {
        InfoAgentDatabase.resetSingletonForTest()
        val app = ApplicationProvider.getApplicationContext<Application>()
        val controller = Robolectric.buildService(NotifyCaptureService::class.java).create()
        val service = controller.get()
        val db = InfoAgentDatabase.get(app)
        val prefs = NotifyCaptureService.state(app)
        val now = System.currentTimeMillis()
        val user = Person.Builder().setName("本机合成用户").build()
        val sender = Person.Builder().setName("合成联系人").build()
        val unnamed = Person.Builder().setKey("name-missing-in-fixture").build()
        val invite = "我想邀请你参加明天下午三点的实训会议，麻烦你今晚确认出席。"
        val group = "班长说他邀请你下周参加活动，大家在聊上次开会。"
        val actionable = "请提交测量手簿"

        fun notify(peer: String, body: String) = Notification.Builder(app, "synthetic")
            .setSmallIcon(android.R.drawable.ic_dialog_email)
            .setContentTitle(peer).setContentText(body).build()

        fun structured(peer: String, group: Boolean, body: String, from: Person?) =
            Notification.Builder(app, "synthetic").setSmallIcon(android.R.drawable.ic_dialog_email)
                .setContentText(body)
                .setStyle(Notification.MessagingStyle(user).setConversationTitle(peer)
                    .setGroupConversation(group).addMessage(body, now, from))
                .build()

        fun post(index: Int, expected: String, payload: Notification, source: String = NotificationParser.WECHAT) {
            prefs.edit().remove(NotifyCaptureService.KEY_LAST_OUTCOME).commit()
            service.onNotificationPosted(StatusBarNotification(source, source, index, "invite-$index", 10000, 1, 0,
                payload, UserHandle.getUserHandleForUid(10000), now))
            val deadline = System.nanoTime() + 8_000_000_000L
            var result = prefs.getString(NotifyCaptureService.KEY_LAST_OUTCOME, null)
            while (result == null && System.nanoTime() < deadline) {
                Thread.sleep(20)
                result = prefs.getString(NotifyCaptureService.KEY_LAST_OUTCOME, null)
            }
            assertTrue("notification outcome expected $expected, got $result", result?.contains(expected) == true)
        }

        try {
            post(1, "ignored", notify("系统群入口", "“合成发起人”邀请你加入群聊"))
            post(2, "ignored", structured("系统群入口2", false, "邀请你加入群聊", sender))
            post(3, "新增 1", notify("私人合成会话", invite))
            post(4, "新增 1", structured("另一私人合成会话", false, invite, sender))
            post(5, "新增 1", structured("合成班级群", true, group, sender), NotificationParser.QQ)
            post(6, "新增 1", structured("未知昵称合成会话", true, invite, unnamed))
            post(7, "ignored", structured("本人测试", false, invite, null))
            post(8, "folded:0", notify("空内容", "  "))
            post(9, "新增 1", structured("原有自动处理会话", false, actionable, sender))
            runBlocking {
                // Existing mute remains in the actual persistence path.
                db.messageDao().setConversationMuted("私人合成会话", 1L)
            }
            post(10, "已静音 1", notify("私人合成会话", "${invite}请带资料。"))

            runBlocking {
                val stored = db.messageDao().messagesAfterId(0L, 50)
                assertEquals(5, stored.size)
                assertEquals(3, stored.count { it.content == invite })
                assertEquals(1, stored.count { it.content == group })
                stored.forEach { row ->
                    val isGroup = db.messageDao().conversation(row.peerId)?.isGroup == 1L
                    val eligibility = NotificationRelevance.evaluate(row, isGroup)
                    if (row.content == actionable) {
                        assertTrue(eligibility.autoMemoEligible)
                    } else {
                        assertEquals(NotificationRelevance.Kind.LOCAL_ONLY, eligibility)
                        assertFalse(eligibility.scheduledEligible)
                        assertFalse(eligibility.autoMemoEligible)
                    }
                }
            }
        } finally {
            controller.destroy()
            InfoAgentDatabase.resetSingletonForTest()
        }
    }
}
