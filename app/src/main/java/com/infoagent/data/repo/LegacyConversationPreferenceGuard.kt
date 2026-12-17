package com.infoagent.data.repo

import androidx.room.withTransaction
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.MessageDao

/** Do not apply a menu's old scope to an ambiguous shared-name preference. */
internal class LegacyConversationPreferenceGuard(private val db: InfoAgentDatabase) {
    suspend fun <T : Any> update(peer: String, app: String, origin: String, write: suspend (MessageDao) -> T): T? = try {
        db.withTransaction {
            if (app !in setOf("qq", "wechat") || origin !in setOf("notification", "paste")) return@withTransaction null
            val dao = db.messageDao()
            if (dao.conversation(peer) == null) return@withTransaction null
            val unique = db.openHelper.writableDatabase.query(
                "SELECT DISTINCT app_source,source FROM wechat_message WHERE peer_id=? LIMIT 2", arrayOf(peer),
            ).use { it.moveToFirst() && it.getString(0) == app && it.getString(1) == origin && !it.moveToNext() }
            if (unique) write(dao) else null
        }
    } catch (_: android.database.sqlite.SQLiteException) {
        // The transaction already rolled back; don't mutate view state or use stale scope.
        null
    }
}
