package com.infoagent.capture

import android.app.Application
import android.app.Notification
import android.app.Person
import android.os.UserHandle
import android.service.notification.StatusBarNotification
import androidx.test.core.app.ApplicationProvider
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.StoredContentClear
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
class ClearReplayThroughServiceTest {
    @Test fun frameworkMixedHistoryUsesPersistentCutoffAcrossServiceAndDatabaseReopen() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        InfoAgentDatabase.resetSingletonForTest()
        var controller = Robolectric.buildService(NotifyCaptureService::class.java).create()
        var db = InfoAgentDatabase.get(app)
        val prefs = NotifyCaptureService.state(app)
        val cutoff = 1_780_000_000_000L
        val counterpart = Person.Builder().setName("合成同学").build()
        val self = Person.Builder().setName("合成本机").build()
        val old = "历史原文"
        val current = "新的课程安排"
        fun builder() = Notification.Builder(app, "synthetic")
            .setSmallIcon(android.R.drawable.ic_dialog_email)
        fun structured(vararg rows: Pair<String, Long>): Notification {
            val style = Notification.MessagingStyle(self).setConversationTitle("合成联系人")
                .setGroupConversation(false)
            rows.forEach { (text, at) -> style.addMessage(text, at, counterpart) }
            return builder().setContentText(old).setStyle(style).build()
        }
        fun post(notification: Notification, time: Long, outcome: String) {
            prefs.edit().remove(NotifyCaptureService.KEY_LAST_OUTCOME).commit()
            controller.get().onNotificationPosted(StatusBarNotification(
                NotificationParser.WECHAT, NotificationParser.WECHAT, 1, "fixture", 10000, 1, 0,
                notification, UserHandle.getUserHandleForUid(10000), time,
            ))
            val deadline = System.nanoTime() + 8_000_000_000L
            while (!prefs.contains(NotifyCaptureService.KEY_LAST_OUTCOME) && System.nanoTime() < deadline) {
                Thread.sleep(20)
            }
            val observed = prefs.getString(NotifyCaptureService.KEY_LAST_OUTCOME, "")
            assertTrue("Expected ${outcome}, got ${observed}", observed.orEmpty().contains(outcome))
        }
        try {
            post(structured(old to cutoff - 1L, "旧版无结构时间" to 0L), cutoff - 1L, "新增 2")
            runBlocking { StoredContentClear.run(db, clock = { cutoff }) }
            post(structured(old to cutoff - 1L, "缺逐条时间" to 0L, current to cutoff + 1L),
                cutoff + 2L, "新增 1")
            runBlocking {
                assertEquals(listOf(current), db.messageDao().messagesAfterId(0, 100).map { it.content })
                assertEquals(emptyList<Long>(), db.ftsStore.search(old))
            }
            post(structured(old to cutoff - 1L, "缺逐条时间" to 0L), cutoff + 3L, "ignored:clear-window")
            runBlocking { assertEquals(1L, db.messageDao().countAll()) }
            controller.destroy()
            InfoAgentDatabase.resetSingletonForTest()
            db = InfoAgentDatabase.get(app)
            controller = Robolectric.buildService(NotifyCaptureService::class.java).create()
            controller.get().onListenerConnected()
            runBlocking {
                assertEquals(cutoff, db.storedContentGenerationDao().state()?.captureCutoff)
                // A repeat clear after the wall clock rolled backwards must not lower the fence.
                StoredContentClear.run(db, clock = { cutoff - 100L })
                assertEquals(cutoff, db.storedContentGenerationDao().state()?.captureCutoff)
                assertEquals(2L, db.storedContentGenerationDao().state()?.generation)
            }
            post(structured(old to cutoff - 10L), cutoff - 1L, "ignored:clear-window")
            post(structured(old to cutoff - 10L), cutoff + 5L, "ignored:clear-window")
            val plain = "清理后普通通知"
            post(builder().setContentTitle("合成联系人").setContentText(plain).build(), cutoff + 6L, "新增 1")
            runBlocking { assertEquals(listOf(plain), db.messageDao().messagesAfterId(0, 100).map { it.content }) }
        } finally {
            controller.destroy()
            InfoAgentDatabase.resetSingletonForTest()
        }
    }
}
