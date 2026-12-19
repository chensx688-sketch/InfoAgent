package com.infoagent.data.db

import androidx.room.withTransaction

/** Clear content and revoke old local writes atomically; does not recall already delivered data. */
internal object StoredContentClear {
    internal val retained = setOf(
        "conversation", "watch_rule", "provider_config", "model_route", "budget_counter",
        "ai_conversation_rule", "memory_forget_marker", "agent_lock", "notification_id_map", "stored_content_epoch",
    )

    internal val removed = listOf(
        "brief_memo_link", "attach_item", "memo_source", "reply_disposition", "wechat_message", "memo_item", "memo_archive", "repeat_rule", "manual_weekly_memo",
        "auto_memo_job", "auto_memo_progress", "followup_chat", "brief_followup_saved", "agent_trace", "brief_feedback",
        "agent_run", "scheduled_run", "reminder", "memory_fact", "memory_memo_approval", "streak",
        "recycle", "message_archive", "brief_slice", "brief_overflow", "enrich_cache",
    )

    suspend fun run(
        db: InfoAgentDatabase,
        clock: () -> Long = System::currentTimeMillis,
        clearTrackedNotifications: (List<Int>) -> Unit = {},
        clearCaptureSummary: () -> Unit = {},
    ) = ContentDispatchBoundary.reset {
        val previouslyTracked = db.withTransaction {
            val tracked = db.scheduleDao().trackedReminderNotificationIds().map(Long::toInt)
            val sql = db.openHelper.writableDatabase
            val next = Math.addExact(StoredContentEpoch.current(db), 1L)
            sql.execSQL("INSERT OR IGNORE INTO stored_content_epoch (id, generation) VALUES (1, 0)")
            sql.execSQL(
                "UPDATE stored_content_epoch SET generation = ?, capture_cutoff = MAX(capture_cutoff, ?) WHERE id = 1",
                arrayOf(next, clock().coerceAtLeast(1L)),
            )
            BackupPrivacyRevision.advance(sql)
            removed.forEach { sql.execSQL("DELETE FROM $it") }
            // Preserve explicit preferences instead of reopening collection from muted chats.
            sql.execSQL("DELETE FROM conversation WHERE muted=0 AND priority=0 AND pinned=0 AND " +
                "NOT EXISTS(SELECT 1 FROM ai_conversation_rule WHERE ai_conversation_rule.peer_id = conversation.peer_id)")
            sql.execSQL("UPDATE conversation SET last_ts=NULL WHERE last_ts IS NOT NULL")
            sql.execSQL("DELETE FROM ${MessageFtsStore.TABLE}")
            tracked
        }
        // Under the same dispatch fence: cancel only the app's previous owned notification IDs.
        runCatching { clearTrackedNotifications(previouslyTracked) }
        // Diagnostics are advisory; neither their failure nor cancellation can undo the commit.
        runCatching(clearCaptureSummary)
        Unit
    }
}
