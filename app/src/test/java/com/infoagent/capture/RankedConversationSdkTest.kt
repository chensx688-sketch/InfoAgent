package com.infoagent.capture

import android.app.Application
import android.app.Notification
import android.app.Person
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.os.Build
import android.os.UserHandle
import android.service.notification.NotificationListenerService
import android.service.notification.NotificationListenerService.Ranking
import android.service.notification.NotificationListenerService.RankingMap
import android.service.notification.StatusBarNotification
import androidx.test.core.app.ApplicationProvider
import com.infoagent.data.db.AiConversationPrivacy
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.WechatMessageEntity
import com.infoagent.data.util.DedupKeys
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.SQLiteMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowNotificationListenerService
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30, 31], application = Application::class, shadows = [RankedConversationSdkTest.SystemRankingFixture::class])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class RankedConversationSdkTest {
    /** Provide OS ranking metadata instead of Robolectric's default empty ranking map. */
    @Implements(NotificationListenerService::class)
    class SystemRankingFixture : ShadowNotificationListenerService() {
        lateinit var activeRanking: RankingMap
        var reads = 0

        @Implementation
        override fun getCurrentRanking(): RankingMap {
            reads++
            return activeRanking
        }
    }

    @Test fun actualPlatformNotificationStillCollectsWithoutOldApiTrust() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        InfoAgentDatabase.resetSingletonForTest()
        app.deleteDatabase("info_agent.db")
        val controller = Robolectric.buildService(NotifyCaptureService::class.java).create()
        val service = controller.get()
        val systemRanking = Shadow.extract<SystemRankingFixture>(service)
        val db = InfoAgentDatabase.get(app)
        val state = NotifyCaptureService.state(app)
        val timestamp = System.currentTimeMillis()
        val packageName = NotificationParser.WECHAT
        val peerA = "合成会话甲"
        val peerB = "合成会话乙"
        val peerMismatch = "合成归属不一致"
        val sender = Person.Builder().setName("合成发送者").build()
        val local = Person.Builder().setName("合成本机").build()
        val proven = Build.VERSION.SDK_INT == Build.VERSION_CODES.S
        assertTrue(Build.VERSION.SDK_INT in listOf(30, 31))

        fun post(id: Int, peer: String, shortcut: String, actualRankShortcut: String): WechatMessageEntity {
            val message = "合成收到的待办通知$id"
            val notification = Notification.Builder(app, "fixture")
                .setContentTitle(peer)
                .setSmallIcon(android.R.drawable.ic_dialog_email)
                .setShortcutId(shortcut)
                .setStyle(Notification.MessagingStyle(local).setConversationTitle(peer)
                    .setGroupConversation(false).addMessage(message, timestamp - 2000 + id, sender))
                .build()
            val sbn = StatusBarNotification(packageName, packageName, id, "synthetic-$id", 10000, 1, 0,
                notification, UserHandle.getUserHandleForUid(10000), timestamp)
            // Synthetic Android OS metadata, not data or a trusted ID from the app's text.
            val ranking = Ranking()
            ReflectionHelpers.setField(ranking, "mKey", sbn.key)
            ReflectionHelpers.setField(ranking, "mIsConversation", true)
            ReflectionHelpers.setField(ranking, "mShortcutInfo",
                ShortcutInfo.Builder(app, actualRankShortcut).setShortLabel("fixture")
                    .setIntent(Intent(Intent.ACTION_VIEW)).build())
            val rankingMap = ReflectionHelpers.callConstructor(RankingMap::class.java,
                ReflectionHelpers.ClassParameter.from(Array<Ranking>::class.java, arrayOf(ranking)))
            systemRanking.activeRanking = rankingMap
            state.edit().remove(NotifyCaptureService.KEY_LAST_OUTCOME).commit()
            service.onNotificationPosted(sbn)
            val deadline = System.nanoTime() + 8_000_000_000L
            while (state.getString(NotifyCaptureService.KEY_LAST_OUTCOME, null) == null && System.nanoTime() < deadline) {
                Thread.sleep(20)
            }
            assertTrue(state.getString(NotifyCaptureService.KEY_LAST_OUTCOME, "").orEmpty().contains("新增 1"))
            return runBlocking { db.messageDao().messagesAfterId(0, 20).single { it.content == message } }
        }

        try {
            val a = post(1, peerA, "fixture-a", "fixture-a")
            val b = post(2, peerB, "fixture-b", "fixture-b")
            val mismatch = post(3, peerMismatch, "fixture-c", "fixture-not-c")
            assertEquals("notification", a.source)
            assertEquals("notification", b.source)
            assertEquals("notification", mismatch.source)
            assertEquals("合成发送者", a.sender)
            if (proven) {
                assertEquals(DedupKeys.sha256Hex(listOf(packageName, "fixture-a")), a.conversationToken)
                assertEquals(DedupKeys.sha256Hex(listOf(packageName, "fixture-b")), b.conversationToken)
            } else {
                assertNull(a.conversationToken)
                assertNull(b.conversationToken)
            }
            assertNull(mismatch.conversationToken)
            assertEquals(if (proven) 3 else 0, systemRanking.reads)
            runBlocking {
                assertEquals(3, db.ftsStore.search("合成收到的待办通知").size)
                val privacy = AiConversationPrivacy(db)
                assertTrue(privacy.setLocalOnly("wechat", peerA, true, timestamp))
                val policy = privacy.snapshot()
                assertFalse(policy.allows(a))
                assertFalse(policy.allows(mismatch))
                assertEquals(proven, policy.allows(b))
                assertEquals(3L, db.messageDao().countAll())
            }
        } finally {
            controller.destroy()
            InfoAgentDatabase.resetSingletonForTest()
            app.deleteDatabase("info_agent.db")
        }
    }
}
