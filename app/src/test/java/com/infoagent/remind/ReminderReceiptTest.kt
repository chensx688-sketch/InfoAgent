package com.infoagent.remind

import android.Manifest
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class ReminderReceiptTest {
    @Test fun keyTimeIsDistinctFromBriefAndAppPermission() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val manager = app.getSystemService(NotificationManager::class.java)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        manager.createNotificationChannel(NotificationChannel(NotificationChannels.BRIEFING, "brief", NotificationManager.IMPORTANCE_HIGH))
        manager.createNotificationChannel(NotificationChannel(NotificationChannels.KEY_TIME, "time", NotificationManager.IMPORTANCE_NONE))
        NotificationChannels.ensure(app)
        assertEquals(ReminderChannel.CHANNEL_BLOCKED, keyTimeChannel(app))
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        assertEquals(ReminderChannel.APP_BLOCKED, keyTimeChannel(app))
    }

    @Test fun savedConsentDoesNotPretendDispatchSucceeded() {
        val noSchedule = ReminderReceipt(true, ReminderSchedule.NOT_ACCEPTED, ReminderChannel.PERMITTED)
        assertTrue(noSchedule.feedback.contains("未确认安排"))
        assertTrue(noSchedule.feedback.contains("可重试"))
        assertTrue(ReminderReceipt(true, ReminderSchedule.EXACT_ACCEPTED, ReminderChannel.CHANNEL_BLOCKED)
            .feedback.contains("渠道关闭"))
        assertTrue(ReminderReceipt(true, ReminderSchedule.WORK_ACCEPTED, ReminderChannel.PERMITTED)
            .feedback.contains("可能延迟"))
        assertFalse(ReminderReceipt(true, ReminderSchedule.EXACT_ACCEPTED, ReminderChannel.PERMITTED)
            .feedback.contains("已送达"))
    }

    @Test fun schedulingFailuresRemainRetryableAndFallbackOnlyRunsWhenNeeded() = kotlinx.coroutines.runBlocking {
        val calls = mutableListOf<String>()
        suspend fun attempt(exact: Boolean, inexact: Boolean, work: Boolean) = attemptReminderSchedule(
            exact = { calls += "exact"; exact },
            inexact = { calls += "inexact"; inexact },
            work = { calls += "work"; work },
        )
        assertEquals(ReminderSchedule.NOT_ACCEPTED, attempt(false, false, false))
        assertEquals(listOf("exact", "inexact", "work"), calls)
        calls.clear()
        assertEquals(ReminderSchedule.INEXACT_ACCEPTED, attempt(false, true, true))
        assertEquals(listOf("exact", "inexact"), calls)
        calls.clear()
        assertEquals(ReminderSchedule.WORK_ACCEPTED, attempt(false, false, true))
        assertEquals(listOf("exact", "inexact", "work"), calls)
        calls.clear()
        assertEquals(ReminderSchedule.EXACT_ACCEPTED, attempt(true, true, true))
        assertEquals(listOf("exact"), calls)
    }
}
