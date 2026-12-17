package com.infoagent.ui.memos

import com.infoagent.data.db.MemoItemEntity
import com.infoagent.data.util.DayBoundary

internal data class CrossDayOpenMemos(
    val nearby: List<MemoItemEntity> = emptyList(),
    val olderUndated: List<MemoItemEntity> = emptyList(),
)

/** Dated items retain the existing cross-day and reminder behavior. */
internal fun groupCrossDayOpenMemos(open: List<MemoItemEntity>, today: String): CrossDayOpenMemos {
    val yesterday = DayBoundary.shift(today, -1)
    val (older, nearby) = open.partition { it.assignedTime == null && it.cycleDate < yesterday }
    return CrossDayOpenMemos(nearby, older.sortedWith(
        compareByDescending<MemoItemEntity> { it.cycleDate }.thenBy { it.sortOrder }.thenBy { it.id },
    ))
}
