package com.infoagent.ui.nav

/** Legacy "memo" notices only had an ambiguous entity_id and must never guess the originating table. */
internal fun memoNotificationRoute(target: String?, id: Long): String =
    if (id > 0L && (target == "item" || target == "reminder")) "memo/details/$target/$id"
    else "memos"
