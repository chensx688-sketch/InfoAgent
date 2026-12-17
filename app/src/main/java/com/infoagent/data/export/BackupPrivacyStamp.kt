package com.infoagent.data.export

import com.infoagent.data.db.InfoAgentDatabase

/** Export-only observation, read atomically without visiting any message bodies. */
internal data class BackupPrivacyStamp(val clearEpoch: Long, val revision: Long) {
    companion object {
        fun capture(db: InfoAgentDatabase): BackupPrivacyStamp =
            db.openHelper.readableDatabase.query(
                "SELECT generation, backup_revision FROM stored_content_epoch WHERE id = 1",
            ).use { cursor ->
                if (cursor.moveToFirst()) BackupPrivacyStamp(cursor.getLong(0), cursor.getLong(1))
                else BackupPrivacyStamp(0L, 0L)
            }
    }
}
