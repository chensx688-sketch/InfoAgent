package com.infoagent.capture

import androidx.room.invalidationTrackerFlow
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import com.infoagent.data.db.InfoAgentDatabase
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** A guard on the legacy shared switch, not an app-specific identity or a migration. */
internal class CaptureScopeGuard(private val db: InfoAgentDatabase) {
    enum class Source(val databaseValue: String, val label: String) {
        WECHAT("wechat", "微信"), QQ("qq", "QQ")
    }

    enum class Mutation { APPLIED, SOURCE_CHANGED }

    private fun sources(sql: SupportSQLiteDatabase, peers: List<String>): Map<String, Set<Source>> {
        if (peers.isEmpty()) return emptyMap()
        val placeholders = peers.joinToString(",") { "?" }
        // For this legacy capture setting only, recognize app attribution from a
        // restored notification too; it does not prove live delivery or allow AI use.
        // Pasted text and folded/system placeholder rows never grant a source.
        val select =
            "SELECT DISTINCT peer_id, app_source FROM wechat_message WHERE peer_id IN ($placeholders) " +
                "AND source IN ('notification','backup_notification') AND app_source IN ('wechat','qq') " +
                "AND msg_type NOT IN ('folded','system')"
        val result = mutableMapOf<String, MutableSet<Source>>()
        sql.query(select, peers.toTypedArray()).use { cursor ->
            while (cursor.moveToNext()) {
                val source = Source.entries.first { it.databaseValue == cursor.getString(1) }
                result.getOrPut(cursor.getString(0)) { mutableSetOf() }.add(source)
            }
        }
        return result
    }

    fun observe(peers: List<String>) = db.invalidationTrackerFlow("wechat_message")
        .map { db.withTransaction { sources(db.openHelper.writableDatabase, peers) } }
        .distinctUntilChanged()

    /** For the explicit "resume both" confirmation only; this never grants AI use. */
    suspend fun resumeKnownShared(peer: String): Mutation = db.withTransaction {
        val dao = db.messageDao()
        if (dao.conversation(peer)?.muted != 1L ||
            sources(db.openHelper.writableDatabase, listOf(peer))[peer] != setOf(Source.WECHAT, Source.QQ)) {
            Mutation.SOURCE_CHANGED
        } else {
            dao.setConversationMuted(peer, 0L)
            Mutation.APPLIED
        }
    }

    /** Guard and actual change share a transaction with capture, restore and message deletion. */
    suspend fun change(peer: String, expectedSource: Source, muted: Boolean): Mutation =
        db.withTransaction {
            val dao = db.messageDao()
            if (dao.conversation(peer) == null ||
                sources(db.openHelper.writableDatabase, listOf(peer))[peer] != setOf(expectedSource)
            ) {
                Mutation.SOURCE_CHANGED
            } else {
                dao.setConversationMuted(peer, if (muted) 1L else 0L)
                Mutation.APPLIED
            }
        }
}
