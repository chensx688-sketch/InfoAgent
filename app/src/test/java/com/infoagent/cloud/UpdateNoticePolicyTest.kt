package com.infoagent.cloud

import com.infoagent.settingsEntryRoute
import org.junit.Assert.assertEquals
import org.junit.Test

class UpdateNoticePolicyTest {
    @Test fun rejectedOrFailedDispatchDoesNotPoisonRetry() {
        val writes = mutableListOf<Int>()
        recordOnlyDeliveredUpdate(61, 60, deliver = { false }, record = { writes += it })
        recordOnlyDeliveredUpdate(61, 60, deliver = { throw SecurityException() }, record = { writes += it })
        assertEquals(emptyList<Int>(), writes)
        recordOnlyDeliveredUpdate(61, 60, deliver = { true }, record = { writes += it })
        recordOnlyDeliveredUpdate(61, 61, deliver = { error("must deduplicate") }, record = { writes += it })
        assertEquals(listOf(61), writes)
    }

    @Test fun notificationAliasesResolveOnlyToTheAllowedUpdateSection() {
        assertEquals("settings/cloud", settingsEntryRoute("update"))
        assertEquals("settings/cloud", settingsEntryRoute("cloud"))
        assertEquals("settings", settingsEntryRoute("capture"))
        assertEquals("settings", settingsEntryRoute(null))
    }
}
