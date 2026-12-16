package com.infoagent.remind

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class BriefingPrefsPersistenceTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext<Context>()
    private val prefs get() = context.getSharedPreferences("brief_times", Context.MODE_PRIVATE)

    @Test fun originalDefaultsAndLegacySettingsDoNotWriteARevisionOnRead() {
        assertEquals(BriefingPrefs.defaults["MORNING"], BriefingPrefs.time(context, "MORNING"))
        val legacy = BriefingPrefs.snapshot(context)
        assertEquals(legacy, BriefingPrefs.snapshot(context))
        assertTrue(prefs.all.isEmpty())
        assertTrue(prefs.edit().putString("time_MORNING", "08:12").commit())
        assertEquals(8, BriefingPrefs.snapshot(context).slots.first().hour)
        assertEquals(legacy.revision, BriefingPrefs.snapshot(context).revision)
        assertEquals(mapOf("time_MORNING" to "08:12"), prefs.all)
    }

    @Test fun invalidInputDoesNotChangeAnyStoredKey() {
        assertNull(BriefingPrefs.saveTimes(context, "09:00", "14:00", "22:00"))
        val before = prefs.all
        val snapshot = BriefingPrefs.snapshot(context)
        assertNotNull(BriefingPrefs.saveTimes(context, "错误", "13:00", "21:00"))
        assertNotNull(BriefingPrefs.saveTimes(context, "14:00", "13:00", "21:00"))
        assertNotNull(BriefingPrefs.saveTimes(context, "10:00", "11:00", "16:00"))
        assertEquals(before, prefs.all)
        assertEquals(snapshot, BriefingPrefs.snapshot(context))
    }

    @Test fun savedRevisionIsStableForEquivalentInputsAndChangesForABA() {
        assertNull(BriefingPrefs.saveTimes(context, "09:00", "14:00", "22:00"))
        val first = BriefingPrefs.snapshot(context)
        assertEquals(first.revision, prefs.getString("revision", null))
        assertEquals(setOf("time_MORNING", "time_AFTERNOON", "time_EVENING", "revision"), prefs.all.keys)
        java.util.UUID.fromString(first.revision)
        assertNull(BriefingPrefs.saveTimes(context, "9：00", "14:00", "22:00"))
        assertEquals(first, BriefingPrefs.snapshot(context))
        assertNull(BriefingPrefs.saveTimes(context, "08:00", "13:00", "21:00"))
        val second = BriefingPrefs.snapshot(context)
        assertNotEquals(first.revision, second.revision)
        assertNull(BriefingPrefs.saveTimes(context, "09:00", "14:00", "22:00"))
        val last = BriefingPrefs.snapshot(context)
        assertEquals(first.slots, last.slots)
        assertNotEquals(first.revision, last.revision)
        assertNotEquals(second.revision, last.revision)
    }
}
