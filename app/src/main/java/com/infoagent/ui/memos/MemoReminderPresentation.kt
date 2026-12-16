package com.infoagent.ui.memos

import com.infoagent.data.db.MemoItemEntity

internal fun isAiMemo(origin: String): Boolean = origin == "AI" || origin == "AI_CONFIRMED"

/** UI hint only. The scheduler rechecks persisted state and decides whether a reminder can be set. */
internal fun canOfferAiReminder(item: MemoItemEntity, now: Long): Boolean =
    item.origin == "AI" && item.done == 0L && item.sourceMsgId != null &&
        item.assignedTime?.let { it > now } == true

/** Previously confirmed future entries may ask the OS to arrange that same reminder again. */
internal fun canRequestAiReminder(item: MemoItemEntity, now: Long): Boolean =
    canOfferAiReminder(item, now) ||
        (item.origin == "AI_CONFIRMED" && item.done == 0L && item.assignedTime?.let { it > now } == true)
