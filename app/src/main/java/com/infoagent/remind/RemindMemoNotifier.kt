package com.infoagent.remind

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.infoagent.agent.MemoNotifier
import com.infoagent.agent.PreparedMemoReviewCue
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.island.NotificationFactory
import com.infoagent.ui.memos.AiBatchReviewActivity

/** A committed result invites review once on the existing quiet channel, never as a Live Update. */
class RemindMemoNotifier(private val context: Context) : MemoNotifier {
    override suspend fun prepareReviewCue(ticket: String): PreparedMemoReviewCue? {
        val app = context.applicationContext
        val manager = NotificationManagerCompat.from(app)
        val system = app.getSystemService(NotificationManager::class.java) ?: return null
        fun allowed(): Boolean {
            if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(app,
                    Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return false
            if (!manager.areNotificationsEnabled()) return false
            val channel = system.getNotificationChannel(NotificationChannels.AUTO_MEMO) ?: return false
            return channel.importance != NotificationManager.IMPORTANCE_NONE &&
                (Build.VERSION.SDK_INT < 28 || channel.group == null ||
                    system.getNotificationChannelGroup(channel.group)?.isBlocked != true)
        }
        NotificationChannels.ensure(app)
        if (!allowed()) return null
        val intent = AiBatchReviewActivity.pendingOpen(app, ticket)
        val id = NotificationFactory(app, InfoAgentDatabase.get(app)).idFor("automemo:review")
        return PreparedMemoReviewCue { count ->
            if (count <= 0) return@PreparedMemoReviewCue
            val card = Notification.Builder(app, NotificationChannels.AUTO_MEMO)
                .setSmallIcon(android.R.drawable.stat_notify_chat)
                .setContentTitle("AI 新增备忘")
                .setContentText("点开核对本次新增备忘")
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setCategory(Notification.CATEGORY_STATUS)
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(intent).build()
            // The external preflight already checked the app/channel/group. Android
            // itself honors any intervening channel block; keep only the runtime
            // permission check immediately before notify inside the commit fence.
            if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(app,
                    Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                return@PreparedMemoReviewCue
            try {
                manager.notify(REVIEW_TAG, id, card)
            } catch (_: SecurityException) {
                // Consent can change between the final check and Android accepting the card.
            }
        }
    }

    internal companion object {
        const val REVIEW_TAG = "for-you-ai-review"
    }
}
