package com.infoagent.ui.today

import com.infoagent.capture.Attention
import com.infoagent.data.db.MemoItemEntity
import com.infoagent.data.db.WechatMessageEntity
import com.infoagent.data.repo.Receipt
import com.infoagent.data.repo.TodayAgenda
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TodayAgendaPresentationTest {
    private val now = 1_791_000_000_000L

    private fun memo(id: Long, due: Long? = null, kind: String = "TEMP", source: Long? = null) =
        MemoItemEntity(id = id, text = "task $id", kind = kind, sortOrder = id, cycleDate = "2026-11-04",
            assignedTime = due, sourceMsgId = source, origin = if (source == null) "MANUAL" else "AI",
            createdAt = now, updatedAt = now)

    private fun receipt(id: Long, kind: Attention.Kind) = Receipt(
        WechatMessageEntity(id = id, peerId = "fixture", peerName = "Fixture", sender = "Fixture",
            direction = "IN", msgType = "text", content = "message $id", ts = now - id,
            firstTs = now - id, lastTs = now - id, dedupKey = "fixture-$id"),
        kind,
    )

    @Test fun leadAndTwoNextItemsUseRealRankWithoutDuplicatingLinkedAiSource() {
        val memos = listOf(memo(1, now + 500, source = 8), memo(2, now + 5_000_000),
            memo(3, kind = "DAILY"), memo(4))
        val receipts = listOf(receipt(8, Attention.Kind.IMPORTANT), receipt(9, Attention.Kind.REPLY),
            receipt(10, Attention.Kind.IMPORTANT))
        val ranked = TodayAgenda.rank(receipts, memos, now)
        val layout = splitTodayAgenda(ranked)
        assertEquals("memo-1", layout.lead?.key)
        assertEquals(listOf("msg-9", "memo-2"), layout.next.map { it.key })
        assertEquals(setOf("msg-10", "memo-3", "memo-4"), layout.remaining.flatMap { it.items }.map { it.key }.toSet())
        assertTrue(ranked.none { it.key == "msg-8" })
        val completed = memos.map { if (it.id == 1L) it.copy(done = 1L) else it }
        val after = splitTodayAgenda(TodayAgenda.rank(receipts, completed, now))
        assertEquals("msg-9", after.lead?.key)
        assertTrue(after.remaining.flatMap { it.items }.none { it.key == "msg-8" })
        assertEquals("memo-1", splitTodayAgenda(TodayAgenda.rank(receipts, memos, now)).lead?.key)
    }

    @Test fun emptyAndShortAgendasHaveNoPlaceholderSections() {
        assertNull(splitTodayAgenda(emptyList()).lead)
        val rank = TodayAgenda.rank(emptyList(), listOf(memo(1)), now)
        val layout = splitTodayAgenda(rank)
        assertEquals(rank.single(), layout.lead)
        assertTrue(layout.next.isEmpty())
        assertTrue(layout.remaining.isEmpty())
    }

    @Test fun compactPreviewShowsReadingBeforeTaskBacklogWithoutLosingItems() {
        val tasks = listOf(memo(1, now + 2), memo(2, now + 5_000_000), memo(3, now + 6_000_000),
            memo(4, now + 7_000_000), memo(5, kind = "DAILY"))
        val ranked = TodayAgenda.rank(listOf(receipt(1, Attention.Kind.REPLY),
            receipt(2, Attention.Kind.REPLY), receipt(3, Attention.Kind.IMPORTANT)), tasks, now)
        val compact = splitTodayAgenda(ranked, compact = true)
        assertEquals("memo-1", compact.lead?.key)
        assertEquals(listOf("msg-1", "msg-2", "memo-2", "msg-3"), compact.next.map { it.key })
        val shown = listOfNotNull(compact.lead) + compact.next + compact.remaining.flatMap { it.items }
        assertEquals(ranked.map { it.key }.toSet(), shown.map { it.key }.toSet())
        assertEquals(ranked.size, shown.size)
    }
}
