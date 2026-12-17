package com.infoagent.island

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationManagerCompat
import androidx.test.core.app.ApplicationProvider
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.remind.NotificationChannels
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@org.robolectric.annotation.SQLiteMode(org.robolectric.annotation.SQLiteMode.Mode.NATIVE)
class NotificationSingleTest {
    @org.junit.Before
    fun resetTestDatabase() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        InfoAgentDatabase.resetSingletonForTest()
        app.deleteDatabase("info_agent.db")
    }

    private val app: Context get() = ApplicationProvider.getApplicationContext()

    @Test fun formerIslandPreferenceDoesNotDecorateOrDuplicateBusinessNotifications() = runBlocking {
        val prefs = app.getSharedPreferences("ui_state", Context.MODE_PRIVATE)
        assertTrue(prefs.edit().putBoolean("island_enabled", true).commit())
        val db = InfoAgentDatabase.get(app)
        NotificationChannels.ensure(app)
        val factory = NotificationFactory(app, db)
        val (id, reminder) = factory.buildReminder(4242L, "喝水", "09:00")
        assertEquals(id, factory.buildReminder(4242L, "喝水", "09:00").first)
        NotificationManagerCompat.from(app).notify(id, reminder.build())
        val shadow = shadowOf(app.getSystemService(NotificationManager::class.java))
        assertEquals(1, shadow.size())
        val posted = shadow.allNotifications.single()
        assertEquals(NotificationChannels.KEY_TIME, posted.channelId)
        assertEquals(0L, timeoutAfterOf(posted))
        val reminderIntent = shadowOf(requireNotNull(posted.contentIntent)).savedIntent
        assertEquals("memo", reminderIntent.getStringExtra("open"))
        assertEquals(4242L, reminderIntent.getLongExtra("entity_id", -1L))
        val (_, builder) = factory.buildBriefing(18L, "2026-12-16", "待办摘要", "正文", false)
        val brief = builder.build()
        val briefIntent = shadowOf(requireNotNull(brief.contentIntent)).savedIntent
        assertEquals("agent", briefIntent.getStringExtra("open"))
        assertEquals(18L, briefIntent.getLongExtra("entity_id", -1L))
        assertEquals("2026-12-16", briefIntent.getStringExtra("biz_date"))
        val memo = factory.buildAutoMemo(17L, 1, "实训").second.build()
        assertEquals(NotificationChannels.AUTO_MEMO, memo.channelId)
        for (n in listOf(posted, brief, memo)) {
            assertTrue(n.extras.keySet().none { it.startsWith("miui.") || it.contains("oplus") })
        }
        assertTrue("Retired preference remains available for rollback", prefs.getBoolean("island_enabled", false))
    }

    private fun timeoutAfterOf(n: Notification): Long = runCatching {
        val f = Notification::class.java.getDeclaredField("timeoutAfter").apply { isAccessible = true }
        f.getLong(n)
    }.getOrElse {
        runCatching {
            Notification::class.java.getMethod("getTimeoutAfter").invoke(n) as? Long ?: 0L
        }.getOrDefault(0L)
    }
}