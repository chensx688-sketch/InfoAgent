package com.infoagent.agent

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.settings.SettingsRepository
import java.util.concurrent.TimeUnit

/**
 * 自动整理 Worker（FR-06 / §8.2）：消息到达后防抖 5 分钟触发；
 * 简报生成前也会同步跑一次（阶段 8 接入）。
 */
class AutoMemoWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val db = InfoAgentDatabase.get(applicationContext)
        val settings = SettingsRepository(applicationContext)
        runCatching { MemoNotifierHolder.current?.ensureChannels() }
        val pipeline = AutoMemoPipeline(db, OpenAiCompatibleClient(), { settings.config() })
        val outcome = pipeline.run()
        // KEEP 会合并运行中到达的调度。完成一批后若仍有未处理的消息，接力下一批。
        if (outcome is AutoMemoPipeline.Outcome.Created || outcome is AutoMemoPipeline.Outcome.Nothing) {
            val cursor = db.agentDao().autoMemoProgress() ?: 0L
            if ((db.messageDao().maxMessageId() ?: 0L) > cursor) {
                enqueue(applicationContext, 1, ExistingWorkPolicy.APPEND_OR_REPLACE)
            }
        }
        return when (outcome) {
            AutoMemoPipeline.Outcome.Busy -> Result.retry()
            is AutoMemoPipeline.Outcome.Created -> {
                runCatching {
                    val tempMemos = db.memoDao().list(
                        com.infoagent.data.util.DayBoundary.today(),
                        "TEMP",
                    )
                    val createdIds = outcome.memoIds.toSet()
                    tempMemos.filter { it.id in createdIds && it.assignedTime != null }.forEach { m ->
                        try {
                            MemoNotifierHolder.current?.scheduleReminder(m.id, m.text, m.assignedTime!!)
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            // 此条稍后由提醒对账补齐，继续设置本批的下一条。
                        }
                    }
                    val memo = tempMemos.lastOrNull { it.id == outcome.memoIds.first() }
                    val conv = memo?.sourceConv ?: "微信"
                    // 展示细节（渠道/通知/岛）交给外层实现，agent 不再依赖 island/remind
                    MemoNotifierHolder.current?.onMemoCreated(
                        memoId = outcome.memoIds.first(),
                        count = outcome.count,
                        conversation = conv,
                    )
                }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
                Result.success()
            }
            is AutoMemoPipeline.Outcome.Nothing -> Result.success()
            is AutoMemoPipeline.Outcome.Skipped -> Result.success()
            is AutoMemoPipeline.Outcome.Failed -> Result.retry()
        }
    }

    companion object {
        private const val UNIQUE = "auto_memo_debounce"

        /** 死信重试：立刻跑一次，排在想排队批次之后。 */
        fun retryNow(context: Context) {
            enqueue(context, 0, ExistingWorkPolicy.REPLACE)
        }

        /** 从第一条消息开始计时，后续消息合并到同一次任务。 */
        fun scheduleDebounced(context: Context, delayMinutes: Long = 5) {
            enqueue(context, delayMinutes, ExistingWorkPolicy.KEEP)
        }

        private fun enqueue(context: Context, delayMinutes: Long, policy: ExistingWorkPolicy) {
            runCatching {
                val request = OneTimeWorkRequestBuilder<AutoMemoWorker>()
                    .setInitialDelay(delayMinutes, TimeUnit.MINUTES)
                    .build()
                // B3：首次消息起最多 5 分钟就必跑一次；用 KEEP 不再被后续消息无限重置
                WorkManager.getInstance(context).enqueueUniqueWork(
                    UNIQUE,
                    policy,
                    request,
                )
            }
        }
    }
}


