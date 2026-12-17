package com.infoagent.data.db

import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Local-only, monotonic export fence with no row identities or plain text.
 * Separate from the clear epoch so a single recall doesn't cancel unrelated jobs.
 */
internal object BackupPrivacyRevision {
    private const val ENSURE_ROW = "INSERT INTO stored_content_epoch(id,generation) " +
        "SELECT 1,0 WHERE NOT EXISTS (SELECT 1 FROM stored_content_epoch WHERE id=1)"
    private const val ADVANCE = "UPDATE stored_content_epoch SET backup_revision=backup_revision+1 WHERE id=1"
    private const val CHECK_LIMIT = "SELECT CASE WHEN backup_revision=9223372036854775807 " +
        "THEN RAISE(ABORT,'backup privacy revision exhausted') END FROM stored_content_epoch WHERE id=1"

    /** Caller owns the same transaction as the restore or clear. */
    fun advance(db: SupportSQLiteDatabase) {
        db.execSQL(ENSURE_ROW)
        val next = db.query("SELECT backup_revision FROM stored_content_epoch WHERE id=1").use {
            check(it.moveToFirst())
            Math.addExact(it.getLong(0), 1L)
        }
        db.execSQL("UPDATE stored_content_epoch SET backup_revision=? WHERE id=1", arrayOf(next))
    }

    fun install(db: SupportSQLiteDatabase) {
        fun trigger(name: String, event: String, whenSql: String = "") {
            db.execSQL("CREATE TRIGGER IF NOT EXISTS $name AFTER $event ON wechat_message $whenSql " +
                "BEGIN $ENSURE_ROW; $CHECK_LIMIT; $ADVANCE; END")
        }
        // Row-level triggers cover direct-SQL paths as well as Room. Deletion may remove
        // the tombstone itself and must never make a previously observed revision reappear.
        trigger("backup_privacy_recall", "UPDATE OF recalled", "WHEN OLD.recalled <> NEW.recalled")
        trigger("backup_privacy_remove_message", "DELETE")
        trigger("backup_privacy_restore_recall", "INSERT", "WHEN NEW.recalled <> 0")
    }
}
