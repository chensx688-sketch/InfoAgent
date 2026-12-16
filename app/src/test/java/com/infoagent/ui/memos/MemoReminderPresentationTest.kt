package com.infoagent.ui.memos

import com.infoagent.data.db.MemoItemEntity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoReminderPresentationTest {
    @Test fun confirmationIsOfferedOnlyForLinkedFuturePendingAiCandidate() {
        val proposal = MemoItemEntity(kind = "TEMP", text = "Fixture", sortOrder = 1,
            cycleDate = "2026-11-04", origin = "AI", sourceMsgId = 12L, assignedTime = 200L,
            createdAt = 1L, updatedAt = 1L)
        assertTrue(canOfferAiReminder(proposal, 100L))
        assertFalse(canOfferAiReminder(proposal, 200L))
        assertFalse(canOfferAiReminder(proposal.copy(sourceMsgId = null), 100L))
        assertFalse(canOfferAiReminder(proposal.copy(assignedTime = null), 100L))
        assertFalse(canOfferAiReminder(proposal.copy(done = 1L), 100L))
        assertFalse(canOfferAiReminder(proposal.copy(origin = "MANUAL"), 100L))
        assertFalse(canOfferAiReminder(proposal.copy(origin = "AI_CONFIRMED"), 100L))
        assertTrue(isAiMemo("AI_CONFIRMED"))
    }
}
