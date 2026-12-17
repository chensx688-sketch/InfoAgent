package com.infoagent.remind

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ReminderEpochTest {
    @Test fun acceptsLegacyOnlyUntilFirstClear() {
        assertTrue(ReminderScheduler.acceptsGeneration(null, 0))
        assertFalse(ReminderScheduler.acceptsGeneration(null, 1))
        assertFalse(ReminderScheduler.acceptsGeneration(-1, 0))
        assertFalse(ReminderScheduler.acceptsGeneration(1, 2))
        assertTrue(ReminderScheduler.acceptsGeneration(2, 2))
    }

    @Test fun numericCollisionHasDistinctPendingIntentAndWorkIdentity() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val legacy = ReminderScheduler.alarmIntent(app, 17, 0)
        val first = ReminderScheduler.alarmIntent(app, 17, 1)
        assertNotNull(first)
        assertNotEquals(legacy, first)
        assertNotEquals(first, ReminderScheduler.alarmIntent(app, 17, 2))
        assertNotEquals(first, ReminderScheduler.alarmIntent(app, 17 + (1L shl 32), 1))
        assertEquals(first, ReminderScheduler.alarmIntent(app, 17, 1, existingOnly = true))
        assertNull(ReminderScheduler.alarmIntent(app, 17, 3, existingOnly = true))
        assertNotEquals(ReminderScheduler.workName(17, 1), ReminderScheduler.workName(17, 2))
    }
}
