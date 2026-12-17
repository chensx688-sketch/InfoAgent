package com.infoagent.ui.memos

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.MemoItemEntity
import com.infoagent.data.db.ReminderEntity
import com.infoagent.island.NotificationFactory
import com.infoagent.ui.nav.memoNotificationRoute
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class ExactMemoDestinationTest {
    @Test fun threeIdenticalTitlesUseExplicitMemoOrReminderIdentityAndRejectStaleEdits() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = "exact-memo-destinations.db"
        context.deleteDatabase(file)
        val db = InfoAgentDatabase.build(context, file)
        try {
            val memos = db.memoDao()
            val reminders = db.scheduleDao()
            fun item(id: Long) = MemoItemEntity(
                id = id, kind = "TEMP", text = "同标题", sortOrder = id, cycleDate = "2026-12-16",
                createdAt = 10L, updatedAt = 10L, origin = "MANUAL",
            )
            for (id in 41L..43L) memos.insert(item(id))
            reminders.insertReminder(ReminderEntity(id = 42, kind = "MEMO", memoId = 43, title = "同标题", fireAt = 20L))
            assertEquals(42L, memos.observeExactMemo(42).first().single().id)
            assertEquals(43L, memos.observeMemoForReminder(42).first().single().id)
            assertEquals(1, memos.editExactMemo(43, 10L, "只改三号", null, 12L))
            assertEquals(0, memos.finishExactMemo(43, 10L, 1L, 13L))
            assertEquals(0L, memos.byId(43)?.done)
            assertEquals("只改三号", memos.byId(43)?.text)
            assertEquals("同标题", memos.byId(42)?.text)
            assertEquals("同标题", memos.byId(41)?.text)
            memos.delete(43)
            assertTrue(memos.observeMemoForReminder(42).first().isEmpty())
            assertEquals("memos", memoNotificationRoute(null, 42))
            assertEquals("memo/details/item/42", memoNotificationRoute("item", 42))
            assertEquals("memo/details/reminder/42", memoNotificationRoute("reminder", 42))
            assertEquals("memos", memoNotificationRoute("reminder", 0))
        } finally {
            db.close()
            context.deleteDatabase(file)
        }
    }

    @Test fun sameNumberProducesDistinctPendingIntentTargets() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = "exact-notification-targets.db"
        context.deleteDatabase(file)
        val db = InfoAgentDatabase.build(context, file)
        try {
            val factory = NotificationFactory(context, db)
            val reminder = factory.buildReminder(42L, "合成提醒", "09:20").second.build().contentIntent
            val memo = factory.buildAutoMemo(42L, 1, "合成来源").second.build().contentIntent
            assertNotEquals(reminder, memo)
            assertEquals("reminder", shadowOf(reminder).savedIntent.getStringExtra("memo_target"))
            assertEquals("item", shadowOf(memo).savedIntent.getStringExtra("memo_target"))
        } finally {
            db.close()
            context.deleteDatabase(file)
        }
    }
}
