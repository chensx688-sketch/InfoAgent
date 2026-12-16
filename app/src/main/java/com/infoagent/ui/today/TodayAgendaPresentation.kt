package com.infoagent.ui.today

import com.infoagent.capture.Attention
import com.infoagent.data.repo.AgendaItem

internal data class TodayAgendaGroup(val title: String, val items: List<AgendaItem>)
internal data class TodayAgendaSections(
    val lead: AgendaItem?, val next: List<AgendaItem>, val remaining: List<TodayAgendaGroup>,
)

/** Keep database ranking as the source of priority; only group content below the first three items. */
internal fun splitTodayAgenda(rank: List<AgendaItem>, compact: Boolean = false): TodayAgendaSections {
    val base = rank.drop(1).take(2)
    val backlog = rank.drop(3)
    // Keep every urgent item ahead, then show one later task and noteworthy messages
    // before exposing a potentially long backlog. Do not change the stored agenda rank.
    val extra = if (!compact) emptyList() else buildList {
        addAll(backlog.filter { it.order == 0 })
        if ((listOfNotNull(rank.firstOrNull()) + base).none { it is AgendaItem.Task && it.order == 2 }) {
            backlog.firstOrNull { it is AgendaItem.Task && it.order == 2 }?.let { add(it) }
        }
        addAll(backlog.filterIsInstance<AgendaItem.Note>().take(2))
    }
    val promoted = extra.mapTo(hashSetOf()) { it.key }
    val remaining = backlog.filterNot { it.key in promoted }.groupBy {
        when (it) {
            is AgendaItem.Task -> if (it.memo.kind == "DAILY") "每日必做" else "其他待办"
            is AgendaItem.Note -> if (it.receipt.kind == Attention.Kind.REPLY) "可能等你回复" else "值得看"
        }
    }
    val order = listOf("其他待办", "可能等你回复", "值得看", "每日必做")
    return TodayAgendaSections(rank.firstOrNull(), base + extra,
        order.mapNotNull { key -> remaining[key]?.let { TodayAgendaGroup(key, it) } })
}
