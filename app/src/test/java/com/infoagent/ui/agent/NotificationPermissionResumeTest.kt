package com.infoagent.ui.agent

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.infoagent.remind.ReminderChannel
import org.junit.Assert.assertEquals
import org.junit.Test

class NotificationPermissionResumeTest {
    @Test fun readsOnEachResumeAcrossExternalSettingsWithoutMutatingPermissions() {
        val owner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry.createUnsafe(this)
        }
        var external = ReminderPermissionSnapshot(ReminderChannel.PERMITTED, true)
        var reads = 0
        val values = mutableListOf<ReminderPermissionSnapshot>()
        val stop = observePermissionOnResume(owner.lifecycle, { reads++; external }) { values += it }
        owner.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        owner.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_START)
        assertEquals(0, reads)
        owner.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        owner.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        external = ReminderPermissionSnapshot(ReminderChannel.CHANNEL_BLOCKED, false)
        assertEquals(1, reads)
        owner.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        owner.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        external = ReminderPermissionSnapshot(ReminderChannel.PERMITTED, true)
        owner.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        assertEquals(listOf(true, false, true), values.map { it.exact })
        assertEquals(listOf(ReminderChannel.PERMITTED, ReminderChannel.CHANNEL_BLOCKED, ReminderChannel.PERMITTED), values.map { it.channel })
        assertEquals(MemoAlertSetting.ChannelBlocked, values[1].channel.memoAlertSetting())
        assertEquals("备忘精确提醒：未授权，提醒可能延后", exactReminderLabel(false))
        stop()
        owner.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        owner.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        assertEquals(3, reads)
    }
}
