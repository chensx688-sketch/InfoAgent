package com.infoagent.ui.today

import com.infoagent.capture.Attention
import com.infoagent.data.repo.AgendaItem

internal data class TodayAgendaGroup(val title: String, val items: List<AgendaItem>)
internal data class TodayAgendaSections(
    val lead: AgendaItem?, val next: List<AgendaItem>, val remaining: List<TodayAgendaGroup>,
)

/** Keep database ranking as the source of priority; only group content below the first three items. */
internal fun splitTodayAgenda(rank: List<AgendaItem>): TodayAgendaSections {
    val remaining = rank.drop(3).groupBy {
        when (it) {
            is AgendaItem.Task -> if (it.memo.kind == "DAILY") "每日必做" else "其他待办"
            is AgendaItem.Note -> if (it.receipt.kind == Attention.Kind.REPLY) "可能等你回复" else "值得看"
        }
    }
    val order = listOf("其他待办", "可能等你回复", "值得看", "每日必做")
    return TodayAgendaSections(rank.firstOrNull(), rank.drop(1).take(2),
        order.mapNotNull { key -> remaining[key]?.let { TodayAgendaGroup(key, it) } })
}
