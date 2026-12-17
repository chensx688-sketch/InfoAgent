package com.infoagent.capture

import com.infoagent.data.db.ConversationEntity

internal data class CaptureScopePage(
    val records: List<ConversationEntity>, val current: Int, val last: Int, val matches: Int,
) {
    companion object {
        const val SIZE = 30

        fun select(all: List<ConversationEntity>, query: String, requested: Int): CaptureScopePage {
            val term = query.trim()
            val found = all.filter { it.name.contains(term, true) || it.peerId.contains(term, true) }
                .sortedWith(compareByDescending<ConversationEntity> { it.pinned }
                    .thenByDescending { it.lastTs ?: 0L }.thenBy { it.peerId })
            val last = ((found.size - 1).coerceAtLeast(0)) / SIZE
            val current = requested.coerceIn(0, last)
            return CaptureScopePage(found.drop(current * SIZE).take(SIZE), current, last, found.size)
        }
    }
}
