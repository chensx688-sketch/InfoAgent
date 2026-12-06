package com.infoagent.remind

import android.content.Context
import androidx.core.app.NotificationManagerCompat
import com.infoagent.agent.MemoNotifier
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.island.IslandIntents
import com.infoagent.island.IslandPayload
import com.infoagent.island.IslandRouter
import com.infoagent.island.NotificationFactory

/**
 * MemoNotifier 的展示层实现：通知渠道 + 通知工厂 + 厂商岛适配都留在这里，
 * agent 只负责产出结果。
 */
class RemindMemoNotifier(private val context: Context) : MemoNotifier {

    override fun ensureChannels() {
        NotificationChannels.ensure(context)
    }

    override suspend fun onMemoCreated(memoId: Long, count: Int, conversation: String) {
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return
        val db = InfoAgentDatabase.get(context)
        val factory = NotificationFactory(context, db.scheduleDao())
        val (id, builder) = factory.buildAutoMemo(memoId, count, conversation)
        IslandRouter.decorate(
            context,
            builder,
            IslandPayload(
                key = "automemo-$memoId",
                title = "✦ AI 待办",
                content = "从「$conversation」整理出 $count 条",
                deepLink = IslandIntents.openApp(context, "memo"),
            ),
        )
        NotificationManagerCompat.from(context).notify(id, builder.build())
    }

    override suspend fun scheduleReminder(memoId: Long, title: String, fireAt: Long) {
        ReminderScheduler.schedule(context, memoId, title, fireAt)
    }
}
