package com.infoagent.capture

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CaptureDiagnosticsTest {
    @Test fun quietConnectedListenerIsNotReportedAsDisconnected() {
        assertEquals("系统通知监听已连接", CaptureDiagnostics(true, true, null, null).headline)
        assertEquals("系统通知监听已连接", CaptureDiagnostics(true, true, 1L, 2L).headline)
        assertEquals("已授权，系统监听当前未连接", CaptureDiagnostics(true, false, 1L, null).headline)
        assertEquals("通知使用权未开启", CaptureDiagnostics(false, true, 1L, null).headline)
    }

    @Test fun processingFailureAndSuccessfulIngestRemainIndependentAndOnlyPersistTimes() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val state = NotifyCaptureService.state(context)
        assertTrue(state.edit().clear().commit())
        assertNull(CaptureDiagnostics.read(context).lastFailureAt)
        assertTrue(state.edit().putLong(NotifyCaptureService.KEY_LAST_INGEST_AT, 100L).commit())
        CaptureDiagnostics.recordFailure(context, 200L)
        assertEquals(100L, CaptureDiagnostics.read(context).lastIngestAt)
        assertEquals(200L, CaptureDiagnostics.read(context).lastFailureAt)
        assertEquals(setOf(100L, 200L), state.all.values.toSet())
        assertTrue(state.edit().putLong(NotifyCaptureService.KEY_LAST_INGEST_AT, 300L).commit())
        assertEquals(200L, CaptureDiagnostics.read(context).lastFailureAt)
        assertEquals(300L, CaptureDiagnostics.read(context).lastIngestAt)
    }
}
