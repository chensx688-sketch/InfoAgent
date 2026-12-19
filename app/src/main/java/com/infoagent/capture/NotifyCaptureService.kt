package com.infoagent.capture

import androidx.room.withTransaction
import com.infoagent.data.db.ContentDispatchBoundary
import android.app.Notification
import android.app.Person
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.repo.IncomingMessage
import com.infoagent.data.repo.MessageRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 微信/QQ 通知采集（FR-01，§8.8）：静默入库、不弹本应用通知。
 * - 不再跳过「组摘要」通知（微信折叠后只有摘要，跳过等于丢消息）；
 * - 记录连接/入库时间，供看门狗与消息页状态卡展示；
 * - 断连时写状态并安排看门狗重绑（HyperOS 冻结后自愈）。
 */
class NotifyCaptureService : NotificationListenerService() {

    companion object {
        private const val TAG = "InfoAgentCapture"
        const val PREFS = "capture_state"
        const val KEY_CONNECTED_AT = "connected_at"
        const val KEY_LAST_INGEST_AT = "last_ingest_at"
        const val KEY_LAST_OUTCOME = "last_outcome"

        val isConnected: Boolean get() = CaptureRecovery.isConnected

        fun state(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        internal fun clearStoredSummary(context: Context) {
            state(context).edit().remove(KEY_LAST_INGEST_AT).remove(KEY_LAST_OUTCOME)
                .remove(CaptureDiagnostics.LAST_FAILURE_AT).apply()
        }

        /** Explicit UI request; acceptance is known only when the system calls back. */
        fun requestRebind(context: Context) = CaptureRecovery.requestManually(context)
    }

    private val owner = CaptureRecovery.nextOwner()
    @Volatile private var destroyed = false
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO +
            kotlinx.coroutines.CoroutineExceptionHandler { _, e -> Log.e(TAG, "capture coroutine failed", e) },
    )

    override fun onListenerConnected() {
        super.onListenerConnected()
        if (!destroyed && CaptureRecovery.onConnected(this, owner)) {
            state(this).edit().putLong(KEY_CONNECTED_AT, System.currentTimeMillis()).apply()
        }
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        if (CaptureRecovery.onDisconnected(this, owner)) state(this).edit().putLong(KEY_CONNECTED_AT, 0L).apply()
    }

    override fun onDestroy() {
        destroyed = true
        if (CaptureRecovery.onDestroyed(this, owner)) state(this).edit().putLong(KEY_CONNECTED_AT, 0L).apply()
        // System may destroy the connection while an already accepted receipt waits for
        // the Room dispatch gate. Its existing data-generation fence still owns the write.
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (destroyed || !NotificationParser.isSupported(sbn.packageName)) return
        val receipt = ContentDispatchBoundary.receipt()
        try {
            handlePosted(sbn, receipt)
        } catch (e: Exception) {
            scope.launch { ContentDispatchBoundary.accept(receipt) { CaptureDiagnostics.recordFailure(applicationContext) } }
            // C1：单条通知解析/入库失败只记日志，绝不让通知回调把进程带崩
            Log.e(TAG, "handle notification failed", e)
        }
    }

    private fun handlePosted(sbn: StatusBarNotification, receipt: Any) {
        val n = sbn.notification ?: return
        val extras = n.extras ?: return

        val isSummary = n.flags and Notification.FLAG_GROUP_SUMMARY != 0
        // MessagingStyle 语义：CONVERSATION_TITLE 才是会话名，TITLE 可能是最后发言人/应用名
        val conversationTitle = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)
            ?.toString()?.takeIf { it.isNotBlank() }
        val platformMessaging = extras.getString(Notification.EXTRA_TEMPLATE) == Notification.MessagingStyle::class.java.name
        val explicitGroup = if (Build.VERSION.SDK_INT >= 28 && platformMessaging &&
            extras.containsKey(Notification.EXTRA_IS_GROUP_CONVERSATION)
        ) extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION) else null
        val structured = runCatching { readMessages(extras, sbn.postTime, platformMessaging) }.getOrDefault(emptyList())
        val raw = RawNotification(
            packageName = sbn.packageName,
            title = conversationTitle ?: extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
            text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
            bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString(),
            tag = sbn.tag,
            category = n.category,
            postTime = sbn.postTime,
            messages = structured,
            isGroupConversation = conversationTitle != null,
            explicitGroupConversation = explicitGroup,
            platformMessaging = platformMessaging,
            // Ranking conversation identity is public from S; earlier versions still collect with no token.
            conversationToken = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && platformMessaging) runCatching {
                val rank = Ranking()
                val shortcut = n.shortcutId
                if (!shortcut.isNullOrBlank() && currentRanking?.getRanking(sbn.key, rank) == true &&
                    rank.isConversation && rank.conversationShortcutInfo?.id == shortcut) {
                    com.infoagent.data.util.DedupKeys.sha256Hex(listOf(sbn.packageName, shortcut))
                } else null
            }.getOrNull() else null,
            hasStructuredPayload = platformMessaging || extras.containsKey(Notification.EXTRA_MESSAGES) ||
                extras.containsKey(Notification.EXTRA_HISTORIC_MESSAGES),
        )

        // A displayed peer name is not a stable thread ID. Its legacy DB record and
        // old inferred sender labels may even belong to the other messaging app.
        // Parse only this notification's fields; preserve ambiguity rather than
        // feeding cached guesses back into capture.
        scope.launch {
            ContentDispatchBoundary.accept(receipt) {
                try {
                    val db = InfoAgentDatabase.get(applicationContext)
                    val epoch = db.storedContentGenerationDao().state()
                    val eligible = CaptureReplayWindow.afterClear(raw, epoch?.captureCutoff ?: 0L)
                    if (eligible == null) {
                        writeOutcome("ignored:clear-window")
                        return@accept
                    }
                    when (val outcome = NotificationParser.parse(eligible)) {
                        is ParseOutcome.Messages -> {
                            Log.i(TAG, "posted ${sbn.packageName} summary=$isSummary lines=${outcome.messages.size}")
                            ingestAll(outcome.messages)
                        }
                        is ParseOutcome.Withdraw -> {
                            Log.i(TAG, "posted withdraw")
                            InfoAgentDatabase.get(applicationContext).withTransaction {
                                handleWithdraw(outcome, sbn.postTime, raw.packageName)
                            }
                            writeOutcome("withdraw")
                        }
                        is ParseOutcome.Folded -> {
                            Log.i(TAG, "posted folded count=${outcome.count}")
                            writeOutcome("folded:${outcome.count}")
                            ingestFolded(outcome, raw.packageName)
                        }
                        ParseOutcome.Ignored -> {
                            Log.d(TAG, "ignored ${sbn.packageName} summary=$isSummary")
                            writeOutcome("ignored")
                        }
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    CaptureDiagnostics.recordFailure(applicationContext)
                    throw e
                }
            }
        }
    }

    /**
     * 读取 MessagingStyle 的结构化消息（text / sender / time）。
     * API 28+ 发送者在 sender_person；老 ROM / QQ 可能只有 sender 字符串，读不到就回退文本解析。
     */
    @Suppress("DEPRECATION")
    private fun readMessages(extras: Bundle, fallbackTs: Long, platformMessaging: Boolean): List<RawMessage> {
        val arr = extras.getParcelableArray(Notification.EXTRA_MESSAGES) ?: return emptyList()
        return arr.mapNotNull { item ->
            val b = item as? Bundle ?: return@mapNotNull null
            val text = b.getCharSequence("text")?.toString()?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            // sender_person（Person）是 API 28 才有的；老系统只有 sender 字符串。
            // 单独抽成带 @RequiresApi 的函数，lint 才能确认调用点确实做了版本判断。
            val person = if (Build.VERSION.SDK_INT >= 28) readPlatformSender(b) else null
            val legacySender = b.getCharSequence("sender")
            val sender = person?.name?.takeIf { it.isNotBlank() }
                ?: legacySender?.toString()?.takeIf { it.isNotBlank() }
            val reportedTime = b.getLong("time", 0L).takeIf { it > 0L }
            // Android's own MessagingStyle defines absent Person/sender as the current user.
            // Do not assume this for vendor-shaped extras or blank names.
            val self = platformMessaging && person == null && legacySender == null
            RawMessage(
                sender = sender, text = text, time = reportedTime ?: fallbackTs,
                isSelf = self, hasReportedTime = reportedTime != null,
            )
        }.sortedBy { it.time }
    }

    // Carry presence as well as the name: a Person with no usable name is not the sender-less
    // "my own copy" sentinel. Don't leak android.app.Person to a pre-28 call site.
    private data class PlatformSender(val name: String?)

    @androidx.annotation.RequiresApi(28)
    @Suppress("DEPRECATION")
    private fun readPlatformSender(b: Bundle): PlatformSender? =
        (b.getParcelable("sender_person") as? Person)?.let { PlatformSender(it.name?.toString()) }

    private fun writeOutcome(outcome: String) {
        state(this).edit().putString(KEY_LAST_OUTCOME, outcome).apply()
    }

    private suspend fun ingestAll(messages: List<IncomingMessage>) {
        val repo = MessageRepository(InfoAgentDatabase.get(applicationContext))
        var inserted = 0
        var duplicate = 0
        var muted = 0
        var failed = 0
        for (line in messages) {
            try {
                when (repo.ingest(line)) {
                    is com.infoagent.data.repo.IngestResult.Created -> inserted++
                    is com.infoagent.data.repo.IngestResult.Duplicate -> duplicate++
                    com.infoagent.data.repo.IngestResult.Muted -> muted++
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                failed++
            }
        }
        if (failed > 0) CaptureDiagnostics.recordFailure(applicationContext)
        writeOutcome("新增 $inserted · 重复 $duplicate · 已静音 $muted · 失败 $failed")
        if (inserted > 0) {
            state(this).edit().putLong(KEY_LAST_INGEST_AT, System.currentTimeMillis()).apply()
            com.infoagent.agent.AutoMemoWorker.scheduleDebounced(applicationContext)
        }
    }

    private suspend fun ingestFolded(outcome: ParseOutcome.Folded, packageName: String) {
        if (outcome.count <= 0) return
        val db = InfoAgentDatabase.get(applicationContext)
        val app = if (packageName == NotificationParser.QQ) "QQ" else "微信"
        val result = MessageRepository(db).ingest(
            IncomingMessage(
                appSource = if (packageName == NotificationParser.QQ) "qq" else "wechat",
                peerId = outcome.peerName,
                peerName = outcome.peerName,
                sender = outcome.peerName,
                direction = "IN",
                msgType = "folded",
                content = "${outcome.count} 条新消息（需打开${app}查看）",
                ts = System.currentTimeMillis(),
                notificationKey = "folded",
            ),
        )
        if (result is com.infoagent.data.repo.IngestResult.Created) {
            state(this).edit().putLong(KEY_LAST_INGEST_AT, System.currentTimeMillis()).apply()
        }
    }

    /** D07：撤回匹配失败只记系统行，不猜原消息 */
    private suspend fun handleWithdraw(outcome: ParseOutcome.Withdraw, postTime: Long, packageName: String) {
        val db = InfoAgentDatabase.get(applicationContext)
        val dao = db.messageDao()
        val source = if (packageName == NotificationParser.QQ) "qq" else "wechat"
        val candidates = dao.withdrawCandidates(
            appSource = source,
            peerId = outcome.peerName,
            sender = outcome.sender,
            from = postTime - 120_000L,
            to = postTime + 5_000L,
        )
        val matching = candidates.firstOrNull()
        if (matching != null) {
            dao.updateRecalled(matching.id, 1)
            return
        }
        MessageRepository(db).ingest(
            IncomingMessage(
                appSource = if (packageName == NotificationParser.QQ) "qq" else "wechat",
                peerId = outcome.peerName,
                peerName = outcome.peerName,
                sender = outcome.sender,
                direction = "IN",
                msgType = "system",
                content = "某消息已撤回",
                ts = postTime,
                notificationKey = "withdraw",
                isGroup = outcome.isGroup,
            ),
        )
    }
}
