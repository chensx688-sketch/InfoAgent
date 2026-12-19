package com.infoagent.capture

import android.app.Application
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkManager
import androidx.work.impl.WorkManagerImpl
import java.time.Duration
import java.util.concurrent.Executors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode
import org.robolectric.shadows.ShadowSystemClock

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class CaptureBootstrapTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val notification = app.getSystemService(NotificationManager::class.java)
    private val listener = ComponentName(app, NotifyCaptureService::class.java)
    private fun allow(value: Boolean) = shadowOf(notification).setNotificationListenerAccessGranted(listener, value)

    @Test fun unapprovedButtonDoesNotClaimConnection() = runBlocking {
        allow(false)
        assertFalse(NotificationAccess.isGranted(app))
        assertEquals(CaptureBootstrap.Outcome.NeedPermission, CaptureBootstrap.ensureConnected(app))
        assertFalse(NotifyCaptureService.isConnected)
    }

    @Test fun anOlderInstanceCannotBecomeCurrentAfterTheNewerListenerDisconnects() {
        val state = CaptureBinding()
        assertFalse(state.connected(1L, false))
        assertTrue(state.connected(1L, true))
        assertTrue(state.connected(2L, true))
        assertFalse(state.disconnected(1L))
        assertTrue(state.disconnected(2L))
        assertFalse(state.connected(1L, true))
        assertEquals(null, state.value.owner)
        assertTrue(state.connected(2L, true))
        assertEquals(2L, state.value.owner)
        assertTrue(state.destroyed(2L))
        assertFalse(state.connected(2L, true))
        assertTrue(state.connected(3L, true))
    }

    @Test @Suppress("RestrictedApi")
    fun handedOffRecoveryHasOneDurableDelayedOpportunityAndOldConsentCannotReplay() = runBlocking {
        // Native framework startup may decompress Robolectric resources; do not put this in the WorkSpec deadline.
        withContext(Dispatchers.IO) {
            SQLiteDatabase.create(null).use { db ->
                db.rawQuery("SELECT 1", null).use { cursor -> assertTrue(cursor.moveToFirst()) }
            }
        }
        runCatching { WorkManager.getInstance(app) }.getOrElse {
            val pool = Executors.newFixedThreadPool(2) { action -> Thread(action, "capture-fixture").apply { isDaemon = true } }
            WorkManager.initialize(app, Configuration.Builder().setExecutor(pool).setTaskExecutor(pool).build())
        }
        val manager = WorkManagerImpl.getInstance(app)
        val prefs = app.getSharedPreferences(CaptureRecovery.PREFS, Context.MODE_PRIVATE)
        allow(false)
        CaptureRecovery.inspect(app) { error("No platform call while unapproved") }
        allow(true)
        val requests = mutableListOf<Int>()
        suspend fun inspect(delayed: String? = null) = CaptureRecovery.inspect(app, visible = true, delayed = delayed) {
            requests.add(requests.size + 1)
        }

        CaptureRecovery.inspect(app, registerRetry = { _, _, _ ->
            throw IllegalStateException("synthetic enqueue unavailable")
        }, request = { requests.add(1) })
        assertEquals(listOf(1), requests)
        assertFalse(NotifyCaptureService.isConnected)
        val old = requireNotNull(prefs.getString("owner", null))
        inspect() // repair only the same durable delayed receipt, never the first Binder attempt.
        assertEquals(old, prefs.getString("owner", null))
        assertEquals(listOf(1), requests)
        var work = emptyList<androidx.work.WorkInfo>()
        withTimeout(5_000L) {
            while (work.isEmpty()) {
                val future = manager.getWorkInfosForUniqueWork(CaptureRecovery.retryName(old))
                while (!future.isDone) {
                    shadowOf(Looper.getMainLooper()).idle()
                    delay(10)
                }
                work = future.get()
                if (work.isEmpty()) delay(20)
            }
        }
        val spec = withContext(Dispatchers.IO) {
            manager.workDatabase.workSpecDao().getWorkSpec(work.single().id.toString())
        }
        assertNotNull(spec)
        assertTrue(spec!!.initialDelay in 1L..30_000L)
        assertEquals(old, spec.input.getString(CaptureRecovery.RETRY_TOKEN))
        ShadowSystemClock.advanceBy(Duration.ofSeconds(29L))
        inspect() // repeated foreground does not spend a second Binder call
        inspect(old) // a prematurely dispatched worker also cannot consume the attempt
        assertEquals(listOf(1), requests)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(1L))
        inspect(spec.input.getString(CaptureRecovery.RETRY_TOKEN))
        inspect()
        inspect(old)
        assertEquals(listOf(1, 2), requests)

        // The old episode must not cross a real permission edge; regrant is a distinct episode.
        allow(false)
        inspect()
        allow(true)
        inspect(old)
        assertEquals(listOf(1, 2), requests)
        inspect()
        assertEquals(listOf(1, 2, 3), requests)
        assertNotEquals(old, prefs.getString("owner", null))
        val priorConsent = requireNotNull(prefs.getString("owner", null))
        assertTrue(CaptureRecovery.setEnabled(app, false))
        inspect(priorConsent)
        assertEquals(listOf(1, 2, 3), requests)
        assertFalse(NotifyCaptureService.isConnected)
        assertTrue(NotificationAccess.isGranted(app)) // app opt-out did not change Android authorization

        val ctrl = Robolectric.buildService(NotifyCaptureService::class.java).create()
        try {
            ctrl.get().onListenerConnected()
            assertTrue(NotifyCaptureService.isConnected)
            assertEquals(CaptureBootstrap.Outcome.AlreadyConnected, CaptureBootstrap.ensureConnected(app))
            assertEquals(listOf(1, 2, 3), requests)
        } finally {
            ctrl.destroy()
        }
    }
}
