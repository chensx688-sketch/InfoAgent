package com.infoagent.agent

import android.database.sqlite.SQLiteException
import androidx.room.withTransaction
import com.infoagent.agent.model.AutoMemoItem
import com.infoagent.capture.NoiseFilter
import com.infoagent.data.db.AgentTraceEntity
import com.infoagent.data.db.AutoMemoJobEntity
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.MemoItemEntity
import com.infoagent.data.db.MemoSourceEntity
import com.infoagent.data.db.WechatMessageEntity
import com.infoagent.data.util.AgentLockGuard
import com.infoagent.data.util.DayBoundary
import com.infoagent.data.util.DedupKeys
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.util.UUID

/**
 * 自动整理入备忘（FR-06 / §8.2）：
 * - 按消息 id 分页扫描，每批最多 20 条有效消息；
 * - 提示词要求输出 items + source_msg_ids；落库为 TEMP 备忘（origin=AI，来源会话/App，memo_source 全量关联）；
 * - 标题规范化后与当天待办去重；
 * - batch_hash 幂等，重复批次不再调用。
 */
class AutoMemoPipeline(
    private val db: InfoAgentDatabase,
    private val client: AgentClient,
    private val configProvider: suspend () -> ApiConfig?,
    private val clock: () -> Long = System::currentTimeMillis,
    private val dateProvider: () -> String = { DayBoundary.today() },
) {

    sealed interface Outcome {
        data class Created(val count: Int, val memoIds: List<Long>) : Outcome
        data object Nothing : Outcome
        data object Busy : Outcome
        data class Skipped(val reason: String) : Outcome
        data class Failed(val reason: String) : Outcome
    }

    // 预算日期跟着业务日期走（R4/预算测试稳定性）
    private val budget = BudgetGuard(db.agentDao(), dateProvider)

    companion object {
        /** 同一批失败超过该次数即进入死信并推进水位，避免队头阻塞（A3） */
        const val MAX_ATTEMPTS = 3
        private const val MAX_BATCH_SIZE = 20
        private const val PAGE_SIZE = 64
        private val TITLE_PUNCTUATION = Regex("""[\s，。,.!！？?、:："'“”‘’()（）\[\]【】-]""")
    }

    // 后台任务和定时简报都从这里进入，选消息、检查额度和提交结果共用一把锁。
    suspend fun run(batchLimit: Int = MAX_BATCH_SIZE): Outcome {
        if (batchLimit <= 0) return Outcome.Nothing
        return try {
            AgentLockGuard.withLock(db, "automemo-" + UUID.randomUUID(), AgentLockGuard.AUTOMEMO) {
                runLocked(batchLimit.coerceAtMost(MAX_BATCH_SIZE))
            } ?: Outcome.Busy
        } catch (_: SQLiteException) {
            // 写入事务已回滚，不能把存储故障计入模型的连续失败次数。
            Outcome.Failed("数据库暂时不可用，稍后重试")
        }
    }

    private suspend fun runLocked(batchLimit: Int): Outcome = withContext(Dispatchers.Default) {
        val config = configProvider() ?: return@withContext Outcome.Skipped("未配置 API")
        val batch = pendingBatch(batchLimit) ?: return@withContext Outcome.Nothing
        val messages = batch.messages
        val batchMaxId = batch.throughId
        if (messages.isEmpty()) {
            db.agentDao().advanceAutoMemoProgress(batchMaxId)
            return@withContext Outcome.Nothing
        }
        if (!budget.canSpend(BudgetGuard.USE_AUTO_MEMO)) {
            return@withContext Outcome.Skipped("今日自动整理额度已用完")
        }

        val refs = messages.map {
            BriefingMessageRef(it.id, it.dedupKey, DedupKeys.contentHash(it.content), it.recalled, it.lastTs)
        }
        val batchHash = CanonicalHasher.batchHash(refs, config.model)
        val existingJob = db.agentDao().jobByHash(batchHash)
        if (existingJob?.state == "DONE") {
            db.agentDao().advanceAutoMemoProgress(batchMaxId)
            return@withContext Outcome.Skipped("该批次已处理")
        }
        val previousAttempts = existingJob?.resultJson?.let {
            runCatching { JSONObject(it).optInt("attempts", 0) }.getOrDefault(0)
        } ?: 0
        val jobId = existingJob?.id ?: db.agentDao().insertJob(
            AutoMemoJobEntity(
                batchHash = batchHash,
                contractVersion = SafeParser.AUTO_MEMO_CONTRACT,
                promptVersion = Prompts.VERSION,
                model = config.model,
                state = "RUNNING",
                createdAt = clock(),
                updatedAt = clock(),
            ),
        )
        val attemptNow = previousAttempts + 1

        suspend fun fail(reason: String, detail: String): Outcome {
            val payload = JSONObject().put("reason", detail).put("attempts", attemptNow)
            db.withTransaction {
                if (attemptNow >= MAX_ATTEMPTS) {
                    payload.put("dead", true).put("maxMsgId", batchMaxId)
                    db.agentDao().advanceAutoMemoProgress(batchMaxId)
                }
                db.agentDao().updateJob(jobId, "FAILED", payload.toString(), clock())
            }
            return Outcome.Failed(reason)
        }

        val lines = messages.map { m ->
            // 给“明天下午”提供消息当天的日期和时区，避免跨天处理时按调用时间猜测。
            val sent = java.time.Instant.ofEpochMilli(m.ts).atZone(DayBoundary.zone)
                .toOffsetDateTime().withSecond(0).withNano(0)
            "[#${m.id}] $sent ${JSONObject.quote(m.sender.ifEmpty { m.peerName })}: " +
                "${JSONObject.quote(m.content.take(160))}（${JSONObject.quote(m.peerName)}）"
        }
        val prompt = listOf(
            ChatMessage("system", Prompts.AUTO_MEMO_SYSTEM),
            ChatMessage("user", Prompts.autoMemoUserPrompt(lines)),
        )

        val started = clock()
        val result = try {
            client.complete(config, prompt)
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiHttpException) {
            // 认证失败和限流与消息内容无关。等下一次触发再试，避免后台反复消耗重试次数。
            if (e.code == 401 || e.code == 403 || e.code == 429) {
                val payload = JSONObject().put("reason", "http_${e.code}").put("attempts", previousAttempts)
                db.agentDao().updateJob(jobId, "FAILED", payload.toString(), clock())
                return@withContext Outcome.Skipped(if (e.code == 429) "接口限流，稍后再试" else "请检查 API 凭证和权限")
            }
            return@withContext fail("接口异常：HTTP ${e.code}", "http_${e.code}")
        } catch (e: IOException) {
            return@withContext fail("网络异常：${e.message?.take(80)}", "io")
        } catch (e: Exception) {
            return@withContext fail("调用失败：${e.message?.take(80)}", "error")
        }

        val finished = clock()
        budget.record(BudgetGuard.USE_AUTO_MEMO, result.tokensIn, result.tokensOut)
        val parsed = SafeParser.parseAutoMemo(result.content)
        try {
            db.agentDao().insertTrace(
                AgentTraceEntity(
                    callId = UUID.randomUUID().toString(),
                    useCase = BudgetGuard.USE_AUTO_MEMO,
                    model = config.model,
                    promptVersion = Prompts.VERSION,
                    contractVersion = SafeParser.AUTO_MEMO_CONTRACT,
                    tokensIn = result.tokensIn,
                    tokensOut = result.tokensOut,
                    latencyMs = finished - started,
                    parseResult = if (parsed is SafeParser.Result.Ok) "ok" else "failed",
                    createdAt = finished,
                ),
            )
        } catch (_: SQLiteException) {
            // 诊断记录写入失败不应丢弃已返回的结果。
        }
        when (parsed) {
            is SafeParser.Result.Failed -> fail(parsed.reason, "parse")
            is SafeParser.Result.Ok -> {
                val created = db.withTransaction {
                    val ids = insertItems(parsed.value, messages)
                    db.agentDao().updateJob(
                        jobId,
                        "DONE",
                        JSONObject()
                            .put("count", ids.size)
                            .put("maxMsgId", batchMaxId)
                            .put("attempts", attemptNow)
                            .toString(),
                        clock(),
                    )
                    db.agentDao().advanceAutoMemoProgress(batchMaxId)
                    ids
                }
                if (created.isEmpty()) Outcome.Nothing else Outcome.Created(created.size, created)
            }
        }
    }

    private data class Batch(val messages: List<WechatMessageEntity>, val throughId: Long)

    private suspend fun pendingBatch(limit: Int): Batch? {
        var cursor = db.agentDao().autoMemoProgress() ?: 0L
        // 固定扫描上界，扫描过程中新增的消息留给下次，避免追着持续入库的噪声跑。
        val end = db.messageDao().maxMessageId() ?: return null
        if (cursor >= end) return null
        val candidates = ArrayList<WechatMessageEntity>(limit)
        while (cursor < end) {
            val page = db.messageDao().autoMemoCandidates(cursor, end, PAGE_SIZE)
            for (message in page) {
                if (NoiseFilter.isNoise(message.peerName, message.content)) continue
                candidates.add(message)
                // 到达上限后不能跳到页尾，余下的有效消息还未发送。
                if (candidates.size == limit) return Batch(candidates, message.id)
            }
            if (page.size < PAGE_SIZE) break
            cursor = page.last().id
        }
        return Batch(candidates, end)
    }

    private suspend fun insertItems(
        items: List<AutoMemoItem>,
        messages: List<WechatMessageEntity>,
    ): List<Long> {
        if (items.isEmpty()) return emptyList()
        val today = dateProvider()
        val byId = messages.associateBy { it.id }
        val temp = db.memoDao().list(today, "TEMP")
        val existingTitles = (db.memoDao().list(today, "DAILY") + temp.filter { it.done == 0L })
            .mapTo(mutableSetOf()) { normalize(it.text) }
        var order = (temp.maxOfOrNull { it.sortOrder } ?: 0L) + 1L
        val ids = mutableListOf<Long>()
        for (item in items) {
            val key = normalize(item.title)
            if (key.isBlank() || key in existingTitles) continue
            val sources = item.sourceMsgIds.distinct().mapNotNull { byId[it] }
            val sourceMsg = sources.firstOrNull()
            val memoId = db.memoDao().insert(
                MemoItemEntity(
                    kind = "TEMP",
                    text = item.title,
                    sortOrder = order++,
                    cycleDate = today,
                    assignedTime = parseIso(item.due),
                    origin = "AI",
                    sourceApp = sourceMsg?.appSource,
                    sourceConv = sourceMsg?.peerName,
                    sourceMsgId = sourceMsg?.id,
                    createdAt = clock(),
                    updatedAt = clock(),
                ),
            )
            sources.forEach { m ->
                db.memoDao().insertSource(MemoSourceEntity(memoId, m.id))
            }
            existingTitles.add(key)
            ids.add(memoId)
        }
        return ids
    }

    private fun normalize(text: String): String = text.lowercase().replace(TITLE_PUNCTUATION, "")

    private fun parseIso(text: String?): Long? {
        if (text.isNullOrBlank()) return null
        return runCatching { java.time.OffsetDateTime.parse(text).toInstant().toEpochMilli() }
            .recoverCatching { java.time.LocalDateTime.parse(text).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli() }
            .getOrNull()
    }
}
