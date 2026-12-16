package com.infoagent.agent

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.settings.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * 自动整理 Worker（FR-06 / §8.2）：消息到达后防抖 5 分钟触发；
 * 简报生成前也会同步跑一次（阶段 8 接入）。
 */
class AutoMemoWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val db = InfoAgentDatabase.get(applicationContext)
        val settings = SettingsRepository(applicationContext)
        val pipeline = AutoMemoPipeline(db, OpenAiCompatibleClient(), { settings.config() })
        val outcome = pipeline.run()
        // 成功后若还有未处理批次，接力；新到消息也从同一队列协调器保留后继。
        if (shouldContinue(outcome)) {
            val cursor = db.agentDao().autoMemoProgress() ?: 0L
            if ((db.messageDao().maxMessageId() ?: 0L) > cursor) {
                enqueue(applicationContext, 1, manual = false)
            }
        }
        return resultFor(outcome, runAttemptCount)
    }

    companion object {
        private const val UNIQUE = "auto_memo_debounce"
        private val queueScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val queueMutex = Mutex()

        internal fun shouldContinue(outcome: AutoMemoPipeline.Outcome): Boolean =
            outcome is AutoMemoPipeline.Outcome.Created || outcome is AutoMemoPipeline.Outcome.Nothing

        /** Auth, quota and other policy skips are terminal; throttling leaves the batch pending. */
        internal fun resultFor(outcome: AutoMemoPipeline.Outcome, attempt: Int): ListenableWorker.Result =
            when (outcome) {
                AutoMemoPipeline.Outcome.Busy, is AutoMemoPipeline.Outcome.Failed -> ListenableWorker.Result.retry()
                AutoMemoPipeline.Outcome.RateLimited ->
                    if (attempt < 3) ListenableWorker.Result.retry() else ListenableWorker.Result.success()
                else -> ListenableWorker.Result.success()
            }

        /**
         * Inputs arrive only after their Room insert has committed. Waiting work will see them.
         * A running request may have already taken its upper-bound snapshot, so it needs a successor.
         */
        internal fun enqueuePolicy(states: List<WorkInfo.State>): ExistingWorkPolicy? = when {
            states.any { it == WorkInfo.State.ENQUEUED || it == WorkInfo.State.BLOCKED } -> null
            states.any { it == WorkInfo.State.RUNNING } -> ExistingWorkPolicy.APPEND_OR_REPLACE
            else -> ExistingWorkPolicy.KEEP
        }

        /** 显式重试排在已有任务之后，不取消可能已收到模型回复的任务。 */
        fun retryNow(context: Context) {
            queueScope.launch { enqueue(context.applicationContext, 0, manual = true) }
        }

        /** 从首条消息计时；运行中的任务不会吞掉最后一次入库通知。 */
        fun scheduleDebounced(context: Context, delayMinutes: Long = 5) {
            queueScope.launch { enqueue(context.applicationContext, delayMinutes, manual = false) }
        }

        private suspend fun enqueue(context: Context, delayMinutes: Long, manual: Boolean): Unit =
            withContext(Dispatchers.IO) {
                queueMutex.withLock {
                    try {
                        val manager = WorkManager.getInstance(context)
                        val policy = if (manual) ExistingWorkPolicy.APPEND_OR_REPLACE
                        else {
                            // A failed state lookup cannot justify dropping the new wake-up.
                            val states = try {
                                manager.getWorkInfosForUniqueWork(UNIQUE).get(10, TimeUnit.SECONDS)
                                    .map { it.state }
                            } catch (e: InterruptedException) {
                                Thread.currentThread().interrupt()
                                throw e
                            } catch (_: Exception) {
                                null
                            }
                            if (states == null) ExistingWorkPolicy.APPEND_OR_REPLACE
                            else enqueuePolicy(states) ?: return@withLock
                        }
                        val req = OneTimeWorkRequestBuilder<AutoMemoWorker>()
                            .setInitialDelay(delayMinutes, TimeUnit.MINUTES)
                            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                            .build()
                        // Await enqueue persistence before another producer decides if a successor exists.
                        manager.enqueueUniqueWork(UNIQUE, policy, req).result.get(10, TimeUnit.SECONDS)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        android.util.Log.w("AutoMemoWorker", "自动整理排队失败： " + e.javaClass.simpleName)
                    }
                }
            }
    }
}
