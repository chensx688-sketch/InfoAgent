package com.infoagent.data.db

/** Deadline remains independent of notification consent and reminder timing. */
internal object MemoScheduleTime {
    fun at(deadline: Long?, lead: Int): Long? = when (lead) {
        0 -> deadline
        15 -> deadline?.minus(900_000L)
        else -> null
    }

    fun at(memo: MemoItemEntity): Long? =
        if (memo.done != 0L) null else at(memo.assignedTime, memo.reminderLeadMinutes)

    fun decode(value: Int) = if (value in setOf(-1, 0, 15)) value else -1
}
