package com.infoagent.ui.today

import com.infoagent.data.db.MemoItemEntity
import com.infoagent.data.repo.AgendaItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TodayMemoShelfTest {
    private fun memo(id: Long, ai: Boolean, done: Long = 0L) = MemoItemEntity(
        id = id, kind = "TEMP", text = "备忘 $id", sortOrder = id, cycleDate = "2026-12-16",
        origin = if (ai) "AI" else "MANUAL", done = done, createdAt = 100L, updatedAt = 100L,
    )
    @Test fun realKindsAppearTogetherAndSameAiMemoIsNotRepeated() {
        val manual = memo(1, false)
        val secondManual = memo(2, false)
        val ai = memo(3, true)
        val rank = listOf(manual, secondManual, ai).map { AgendaItem.Task(it, 100L) }
        assertEquals(listOf(1L, 3L), todayMemoShelf(rank, listOf(ai), 100L).map { it.memo.id })
        assertTrue(todayMemoShelf(emptyList(), listOf(memo(4, true, done = 1L)), 100L).isEmpty())
        assertEquals(listOf(3L), todayMemoShelf(emptyList(), listOf(ai), 100L).map { it.memo.id })
    }
}
