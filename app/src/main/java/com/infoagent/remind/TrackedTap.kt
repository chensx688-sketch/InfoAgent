package com.infoagent.remind

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.room.withTransaction
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.ui.memos.TrackedReminderActivity
import java.util.UUID

/** Position is only an index: fresh database occurrence, generation, revision and random token must all match. */
internal data class TrackedTap(val id: Long, val epoch: Long, val revision: Long, val token: String) {
    private val uri get() = "infoagent://tracked-reminder/$id/$epoch/$revision/$token"

    fun open(context: Context): PendingIntent {
        val intent = Intent(context, TrackedReminderActivity::class.java)
            .setAction(Intent.ACTION_VIEW).setData(Uri.parse(uri))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE)
    }

    companion object {
        private val pattern = Regex("infoagent://tracked-reminder/([1-9][0-9]{0,18})/(0|[1-9][0-9]{0,18})/(0|[1-9][0-9]{0,18})/([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})")

        fun from(intent: Intent?): TrackedTap? {
            if (intent?.action != Intent.ACTION_VIEW || intent.extras != null) return null
            val parts = pattern.matchEntire(intent.dataString ?: return null)?.groupValues ?: return null
            return TrackedTap(parts[1].toLongOrNull() ?: return null, parts[2].toLongOrNull() ?: return null,
                parts[3].toLongOrNull() ?: return null, parts[4])
        }

        suspend fun issue(db: InfoAgentDatabase, id: Long, claim: Long): TrackedTap? = db.withTransaction {
            val dao = db.scheduleDao()
            val row = dao.trackedMemoAttention(id)?.takeIf { it.claimedAt == claim && claim >= it.fireAt }
                ?: return@withTransaction null
            val token = UUID.randomUUID().toString()
            if (dao.bindTrackedTap(id, claim, token) != 1) return@withTransaction null
            TrackedTap(id, row.epoch, row.updatedAt, token)
        }
    }
}
