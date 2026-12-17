package com.infoagent.data.repo

import androidx.room.withTransaction
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.ManualWeeklyMemo
import com.infoagent.data.db.MemoAiOrigin
import com.infoagent.data.db.MemoItemEntity
import com.infoagent.data.util.DayBoundary
import java.time.LocalDate

internal class WeeklyMemoRepository(private val db: InfoAgentDatabase) {
    private val rules get() = db.manualWeeklyMemoDao()
    fun observeEnabled() = rules.observeEnabled()

    suspend fun add(title: String, weekday: Int, today: LocalDate = LocalDate.parse(DayBoundary.today())): Long {
        val clean = title.trim()
        require(clean.isNotEmpty() && clean.length <= 120 && weekday in 1..7)
        return db.withTransaction {
            rules.equivalent(clean, weekday, 0L) ?: rules.insert(
                ManualWeeklyMemo(title = clean, weekday = weekday, startAfter = today.toString(),
                    lastEmitted = null, enabled = true),
            )
        }
    }

    enum class Edit { SAVED, DUPLICATE, UNAVAILABLE }

    suspend fun edit(expected: ManualWeeklyMemo, title: String, weekday: Int,
        today: LocalDate = LocalDate.parse(DayBoundary.today())): Edit = db.withTransaction {
        val clean = title.trim()
        require(clean.isNotEmpty() && clean.length <= 120 && weekday in 1..7)
        val live = rules.enabledRule(expected.id) ?: return@withTransaction Edit.UNAVAILABLE
        if (live.title != expected.title || live.weekday != expected.weekday || live.startAfter != expected.startAfter)
            return@withTransaction Edit.UNAVAILABLE
        if (live.title == clean && live.weekday == weekday) return@withTransaction Edit.SAVED
        if (rules.equivalent(clean, weekday, live.id) != null) return@withTransaction Edit.DUPLICATE
        // Never make today's (or any earlier) date newly eligible, even if the clock moved.
        if (rules.editRule(live.id, clean, weekday, maxOf(live.startAfter, today.toString())) == 1) Edit.SAVED
        else Edit.UNAVAILABLE
    }

    suspend fun disable(id: Long) = rules.disable(id)

    suspend fun emitToday(date: LocalDate, today: () -> String = DayBoundary::today): Int = db.withTransaction {
        val day = date.toString()
        if (day != today()) return@withTransaction 0
        var emitted = 0
        val memos = db.memoDao()
        var position = memos.list(day, "TEMP").maxOfOrNull { it.sortOrder } ?: 0L
        for (rule in rules.due(day, date.dayOfWeek.value)) {
            if (rules.markEmitted(rule.id, day) != 1) continue
            val now = System.currentTimeMillis()
            memos.insert(MemoItemEntity(kind = "TEMP", text = rule.title, sortOrder = ++position,
                cycleDate = day, createdAt = now, updatedAt = now, aiOriginProof = MemoAiOrigin.RECURRING))
            emitted++
        }
        emitted
    }
}
