package com.infoagent.ui.messages

import android.app.Application
import android.app.NotificationManager
import android.content.ComponentName
import android.os.Looper
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.infoagent.capture.CaptureRecovery
import com.infoagent.capture.NotificationAccess
import com.infoagent.capture.NotifyCaptureService
import com.infoagent.data.db.InfoAgentDatabase
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class CaptureFeedbackStateTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()

    private fun liveVm(run: (MessagesViewModel) -> Unit) {
        InfoAgentDatabase.resetSingletonForTest()
        app.deleteDatabase("info_agent.db")
        val db = InfoAgentDatabase.get(app)
        runBlocking {
            assertEquals(0L, db.messageDao().countAll())
            assertTrue(CaptureRecovery.setEnabled(app, false)) // do not run automatic work in this UI scenario
        }
        val manager = requireNotNull(app.getSystemService(NotificationManager::class.java))
        shadowOf(manager).setNotificationListenerAccessGranted(ComponentName(app, NotifyCaptureService::class.java), true)
        assertTrue(NotificationAccess.isGranted(app))
        val store = ViewModelStore()
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = MessagesViewModel(app, db, {}) as T
        }
        try {
            val vm = ViewModelProvider(store, factory)[MessagesViewModel::class.java]
            vm.refreshCaptureState()
            waitFor(vm) { it.checked && it.permission }
            run(vm)
        } finally {
            store.clear()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun waitFor(vm: MessagesViewModel, condition: (CaptureUiState) -> Boolean): CaptureUiState {
        val expires = System.nanoTime() + 8_000_000_000L
        while (System.nanoTime() < expires) {
            shadowOf(Looper.getMainLooper()).idle()
            val now = vm.capture.value
            if (condition(now)) return now
            Thread.sleep(12)
        }
        error("Expected capture state did not arrive: ${vm.capture.value}")
    }

    @Test fun confirmedFrameworkCallbackFeedbackIsRemovedByActualSameInstanceDisconnect() = liveVm { vm ->
        val service = Robolectric.buildService(NotifyCaptureService::class.java).create()
        try {
            service.get().onListenerConnected()
            waitFor(vm) { it.serviceBound }
            vm.rebindCapture() // same action used by the "立即重连" button
            waitFor(vm) { it.serviceBound && it.message == "监听已经连上" && !it.rebinding }
            service.get().onListenerDisconnected()
            val after = waitFor(vm) { it.permission && !it.serviceBound }
            assertNull(after.message)
            val visible = captureStatusSubtitle(after.serviceBound, after.rebinding, after.message)
            assertTrue(visible.orEmpty().contains("系统尚未连接"))
            assertFalse(visible.orEmpty().contains("已经连上"))
        } finally {
            service.destroy()
        }
    }

    @Test fun permissionWithoutCallbackIsNeutralAndPreservesRealTimeoutFeedbackUntilConnection() = liveVm { vm ->
        val initial = waitFor(vm) { it.permission && !it.serviceBound }
        val initialSubtitle = captureStatusSubtitle(initial.serviceBound, initial.rebinding, initial.message)
        assertTrue(initialSubtitle.orEmpty().contains("系统尚未连接"))
        assertFalse(initialSubtitle.orEmpty().contains("回收"))
        vm.rebindCapture()
        val unresolved = waitFor(vm) { !it.rebinding && it.message?.startsWith("系统还没有连上") == true }
        assertFalse(unresolved.serviceBound)
        assertNotNull(unresolved.message)
        vm.refreshCaptureState()
        val preserved = waitFor(vm) { it.message == unresolved.message }
        assertEquals(unresolved.message, captureStatusSubtitle(preserved.serviceBound, false, preserved.message))
        val service = Robolectric.buildService(NotifyCaptureService::class.java).create()
        try {
            service.get().onListenerConnected()
            assertNull(waitFor(vm) { it.serviceBound }.message)
        } finally {
            service.destroy()
        }
    }
}
