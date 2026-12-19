package com.infoagent.agent

import androidx.room.withTransaction
import android.database.sqlite.SQLiteException
import com.infoagent.agent.model.AutoMemoItem
import com.infoagent.data.db.AgentTraceEntity
import com.infoagent.data.db.AutoMemoJobEntity
import com.infoagent.data.db.ConversationEntity
import com.infoagent.data.db.ContentDispatchBoundary
import com.infoagent.capture.Attention
import com.infoagent.capture.NotificationRelevance
import com.infoagent.data.db.AiConversationPrivacy
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.StoredContentEpoch
import com.infoagent.data.db.MemoItemEntity
import com.infoagent.data.db.MemoSourceEntity
import com.infoagent.data.db.WechatMessageEntity
import com.infoagent.data.repo.ExactAutoMemoReview
import com.infoagent.data.util.AgentLockGuard
import com.infoagent.data.util.DayBoundary
import com.infoagent.data.util.DedupKeys
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.util.UUID

/** The current auto request lost dispatch authority before a transport permit was created. */
internal class AutoMemoDispatchRevoked(val paused: Boolean = false) : RuntimeException()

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
    private val isPaused: () -> Boolean = { false },
    private val reviewNotifier: () -> MemoNotifier? = { MemoNotifierHolder.current },
) {

    sealed interface Outcome {
        data class Created(val count: Int, val memoIds: List<Long>) : Outcome
        data object Nothing : Outcome
        data object Busy : Outcome
        /** Transient provider throttling. It does not consume the batch's dead-letter attempts. */
        data object RateLimited : Outcome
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
        /** 只整理最近 3 天的消息：更早的「明天」早已过期，生成出来只会污染临时事件 */
        private const val SCAN_WINDOW_DAYS = 3L
        private const val CROSS_MIDNIGHT_ANCHOR_MAX_MS = 24L * 60 * 60 * 1000
        private val TITLE_PUNCTUATION = Regex("""[\s，。,.!！？?、:："'“”‘’()（）\[\]【】-]""")

        /** 把内部错误码翻成一句人话，避免界面只显示 "io"。 */
        private fun reasonText(code: String): String = when {
            code.startsWith("http_401") || code.startsWith("http_403") -> "密钥无效或无权限"
            code.startsWith("http_429") -> "接口限流"
            code.startsWith("http_") -> "接口返回 ${code.removePrefix("http_")}"
            code == "io" -> "网络异常"
            code == "parse" -> "模型返回格式不对"
            code == "error" -> "调用失败"
            code.isBlank() -> "调用失败"
            else -> code
        }
        /** 设置页也能只读查询，不需要构造网络客户端。 */
        suspend fun deadBatchesOf(db: InfoAgentDatabase, limit: Int = 20): List<DeadBatch> =
            db.agentDao().jobsByState("FAILED", limit * 3)
                .mapNotNull { job ->
                    val payload = runCatching { JSONObject(job.resultJson.orEmpty()) }.getOrNull()
                        ?: return@mapNotNull null
                    if (!payload.optBoolean("dead")) return@mapNotNull null
                    DeadBatch(
                        jobId = job.id,
                        batchHash = job.batchHash,
                        maxMsgId = payload.optLong("maxMsgId", 0L),
                        fromMsgId = payload.optLong("fromMsgId", -1L),
                        attempts = payload.optInt("attempts", 0),
                        reason = reasonText(payload.optString("reason")),
                        updatedAt = job.updatedAt,
                    )
                }
                .sortedByDescending { it.updatedAt }
                .take(limit)
    }

    // 后台任务和定时简报都从这里进入，选消息、检查额度和提交结果共用一把锁。
    suspend fun run(batchLimit: Int = MAX_BATCH_SIZE): Outcome = try {
        StoredContentEpoch.scoped(db) { runInGeneration(batchLimit) }
    } catch (_: StoredContentEpoch.Changed) {
        Outcome.Skipped("本机内容已清理")
    }

    private suspend fun runInGeneration(batchLimit: Int): Outcome {
        if (isPaused()) return Outcome.Skipped(AutoMemoPause.Reason)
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
        if (isPaused()) return@withContext Outcome.Skipped(AutoMemoPause.Reason)
        val config = configProvider() ?: return@withContext Outcome.Skipped("未配置 API")
        val privacy = AiConversationPrivacy(db)
        val policy = privacy.snapshot()
        val batch = pendingBatch(batchLimit, policy) ?: return@withContext Outcome.Nothing
        // Re-check ignore after selecting; a request already sent cannot be recalled.
        val ignoredBeforePrompt = db.messageDao().ignoredPeerIds().toSet()
        val ambiguousBeforePrompt = db.messageDao().ambiguousNotificationPeers().toSet()
        val messages = batch.messages.filter { msg ->
            policy.allows(msg) && msg.peerId !in ignoredBeforePrompt &&
                isEligibleOwner(msg, db.messageDao().conversation(msg.peerId), msg.peerId in ambiguousBeforePrompt)
        }
        if (isPaused()) return@withContext Outcome.Skipped(AutoMemoPause.Reason)
        val batchMaxId = batch.throughId
        val batchFromId = batch.fromId
        if (messages.isEmpty()) {
            StoredContentEpoch.write(db) { db.agentDao().advanceAutoMemoProgress(batchMaxId) }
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
        if (existingJob?.state == "DONE" || existingJob?.state == "WIRE_DISCARDED") {
            StoredContentEpoch.write(db) { db.agentDao().advanceAutoMemoProgress(batchMaxId) }
            return@withContext Outcome.Nothing
        }
        val previousAttempts = existingJob?.resultJson?.let {
            runCatching { JSONObject(it).optInt("attempts", 0) }.getOrDefault(0)
        } ?: 0
        val jobId = existingJob?.id ?: StoredContentEpoch.write(db) { db.agentDao().insertJob(
            AutoMemoJobEntity(
                batchHash = batchHash,
                contractVersion = SafeParser.AUTO_MEMO_CONTRACT,
                promptVersion = Prompts.VERSION,
                model = config.model,
                state = "RUNNING",
                createdAt = clock(),
                updatedAt = clock(),
            ),
        ) }
        val attemptNow = previousAttempts + 1

        suspend fun fail(reason: String, detail: String): Outcome {
            val payload = JSONObject().put("reason", detail).put("attempts", attemptNow)
            StoredContentEpoch.write(db) {
                if (attemptNow >= MAX_ATTEMPTS) {
                    payload.put("dead", true).put("maxMsgId", batchMaxId).put("fromMsgId", batchFromId)
                    db.agentDao().advanceAutoMemoProgress(batchMaxId)
                }
                db.agentDao().updateJob(jobId, "FAILED", payload.toString(), clock())
            }
            return Outcome.Failed(reason)
        }

        val zone = DayBoundary.zone
        val requestNow = clock()
        val requestDate = dateProvider()
        val lines = messages.map { m ->
            // 通知记录时间和粘贴导入时间来源不同，明确标记以免拿导入时刻当发送时间。
            val sent = java.time.Instant.ofEpochMilli(m.ts).atZone(zone)
                .toOffsetDateTime().withSecond(0).withNano(0)
            val label = if (m.source == "notification") "通知记录" else "导入记录，不是发送时间"
            "[#${m.id}] $label $sent ${JSONObject.quote(m.sender.ifEmpty { m.peerName })}: " +
                "${JSONObject.quote(m.content.take(160))}（${JSONObject.quote(m.peerName)}）"
        }
        val prompt = listOf(
            ChatMessage(
                "system",
                Prompts.autoMemoSystem(requestDate, zone, requestNow) +
                    "\n只提取明确由这位通知接收者本人执行的行动。发件人自述、指派他人、群里的普通问句、已完成的事，以及无法确定执行人时，全部跳过。",
            ),
            ChatMessage("user", Prompts.autoMemoUserPrompt(lines)),
        )

        val started = clock()
        if (isPaused()) {
            if (existingJob == null) {
                StoredContentEpoch.write(db) {
                    db.agentDao().updateJob(jobId, "PAUSED",
                        JSONObject().put("reason", AutoMemoPause.Reason).toString(), clock())
                }
            }
            return@withContext Outcome.Skipped(AutoMemoPause.Reason)
        }
        suspend fun ensureDispatch() {
            StoredContentEpoch.ensure(db)
            privacy.ensure(policy.revision)
            if (isPaused()) throw AutoMemoDispatchRevoked(paused = true)
            if (configProvider() != config) throw AutoMemoDispatchRevoked()
            val stillValid = db.withTransaction {
                val current = currentSourceSnapshots(messages)
                val now = clock()
                current.size == messages.size && DayBoundary.zone == zone && requestDate == dateProvider() &&
                    messages.all { evidenceFor(it, now, zone) != null }
            }
            if (!stillValid) throw AutoMemoDispatchRevoked()
        }
        val wireSources = MessageWireSources(db, messages)
        val delivery = WireBodyDelivery()
        suspend fun stopForAuthority(
            reason: String,
            alreadyAccounted: Boolean = false,
            noBodyOutcome: Outcome = Outcome.Busy,
        ): Outcome {
            if (!delivery.mayHaveStarted() && !alreadyAccounted) {
                StoredContentEpoch.write(db) {
                    db.agentDao().updateJob(jobId, "PAUSED",
                        JSONObject().put("reason", reason).put("attempts", previousAttempts).toString(), clock())
                }
                return noBodyOutcome
            }
            // Preserve exact attempted members without advancing over unrelated, unseen
            // candidates. Token usage/cost are unknown; only count one local attempt.
            val receipt = JSONObject()
                .put("reason", reason).put("attempts", attemptNow)
                .put("usage", if (alreadyAccounted) "recorded" else "unknown")
                .put("attempted", org.json.JSONArray(messages.map(::wireIdentity)))
            StoredContentEpoch.write(db) {
                db.agentDao().updateJob(jobId, "WIRE_DISCARDED", receipt.toString(), clock())
                if (!alreadyAccounted) BudgetGuard(db.agentDao()) { requestDate }.record(BudgetGuard.USE_AUTO_MEMO, 0, 0)
            }
            return Outcome.Nothing
        }
        suspend fun authorityLost(): String? {
            if (privacy.snapshot().revision != policy.revision) return "conversation_local_only"
            return try {
                wireSources.ensure()
                null
            } catch (_: MessageWireSources.Changed) { "wire_source_changed" }
        }
        val result = try {
            // The real transport repeats this guard on each wire attempt, including
            // its compatibility variants. Synthetic clients use the same entry check.
            ensureDispatch()
            withContext(ModelWireGuard(::ensureDispatch, checkAtWire = wireSources::ensure, delivery = delivery) { permit, go ->
                privacy.enqueue(policy.revision, permit, go)
            }) {
                delivery.entering(client)
                client.complete(config, prompt)
            }
        } catch (_: AiConversationPrivacy.Revoked) {
            return@withContext stopForAuthority("conversation_local_only")
        } catch (_: MessageWireSources.Changed) {
            return@withContext stopForAuthority("wire_source_changed")
        } catch (e: AutoMemoDispatchRevoked) {
            // The new variant may not have started, but an earlier variant might
            // already have submitted this batch without a proven compatibility rejection.
            return@withContext stopForAuthority(
                reason = "source_or_route_changed",
                noBodyOutcome = if (e.paused) Outcome.Skipped(AutoMemoPause.Reason) else Outcome.Busy,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiHttpException) {
            // 限流由 Worker 限次退避；认证失败停止，等待用户修正设置。两者都不消耗批次失败次数。
            if (e.code == 401 || e.code == 403 || e.code == 429) {
                val payload = JSONObject().put("reason", "http_${e.code}").put("attempts", previousAttempts)
                StoredContentEpoch.write(db) { db.agentDao().updateJob(jobId, "FAILED", payload.toString(), clock()) }
                return@withContext if (e.code == 429) Outcome.RateLimited else Outcome.Skipped("请检查 API 凭证和权限")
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
            StoredContentEpoch.write(db) { db.agentDao().insertTrace(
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
            ) }
        } catch (_: SQLiteException) {
            // 诊断记录写入失败不应丢弃已返回的结果。
        }
        when (parsed) {
            is SafeParser.Result.Failed -> StoredContentEpoch.write(db) {
                authorityLost()?.let { stopForAuthority(it, alreadyAccounted = true) } ?: fail(parsed.reason, "parse")
            }
            is SafeParser.Result.Ok -> {
                val receipt = ExactAutoMemoReview(db)
                val notifier = reviewNotifier()
                val committed = StoredContentEpoch.write(db) {
                    authorityLost()?.let { reason ->
                        stopForAuthority(reason, alreadyAccounted = true)
                        return@write null
                    }
                    val inserted = insertItems(parsed.value, messages, zone)
                    val summary = JSONObject().put("count", inserted.ids.size)
                        .put("dropped", inserted.dropped).put("maxMsgId", batchMaxId)
                        .put("attempts", attemptNow)
                    val ticket = if (notifier == null || inserted.ids.isEmpty()) null else try {
                        receipt.prepare(jobId, summary, inserted.ids, StoredContentEpoch.current(db))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Missing optional presentation must not invalidate the committed result.
                        null
                    }
                    db.agentDao().updateJob(jobId, "DONE", summary.toString(), clock())
                    db.agentDao().advanceAutoMemoProgress(batchMaxId)
                    inserted.ids to ticket
                }
                val created = committed?.first.orEmpty()
                if (created.isEmpty()) return@withContext Outcome.Nothing
                val ticket = committed?.second
                if (ticket != null && notifier != null) try {
                    val prepared = notifier.prepareReviewCue(ticket)
                    if (prepared != null) ContentDispatchBoundary.dispatch {
                        StoredContentEpoch.write(db) {
                            if (!isPaused() && privacy.snapshot().revision == policy.revision) {
                                val live = receipt.rowsInTransaction(ticket).size
                                if (live > 0) prepared.send(live)
                            }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // The exact batch is already durable; never re-run it to deliver a cue.
                }
                Outcome.Created(created.size, created)
            }
        }
    }

    private data class Batch(
        val messages: List<WechatMessageEntity>,
        val throughId: Long,
        /** 本批扫描起点（不含）；仅供诊断，不是曾发送消息的清单 */
        val fromId: Long,
    )

    /** 死信批次（连续失败达到上限、被推进水位的那批），供设置页展示与重试。 */
    data class DeadBatch(
        val jobId: Long,
        val batchHash: String,
        val maxMsgId: Long,
        val fromMsgId: Long,
        val attempts: Int,
        val reason: String,
        val updatedAt: Long,
    )

    suspend fun deadBatches(limit: Int = 20): List<DeadBatch> =
        db.agentDao().jobsByState("FAILED", limit * 3)
            .mapNotNull { job ->
                val payload = runCatching { JSONObject(job.resultJson.orEmpty()) }.getOrNull()
                    ?: return@mapNotNull null
                if (!payload.optBoolean("dead")) return@mapNotNull null
                DeadBatch(
                    jobId = job.id,
                    batchHash = job.batchHash,
                    maxMsgId = payload.optLong("maxMsgId", 0L),
                    fromMsgId = payload.optLong("fromMsgId", -1L),
                    attempts = payload.optInt("attempts", 0),
                    reason = payload.optString("reason").ifBlank { "调用失败" },
                    updatedAt = job.updatedAt,
                )
            }
            .sortedByDescending { it.updatedAt }
            .take(limit)

    private suspend fun pendingBatch(limit: Int, policy: AiConversationPrivacy.Snapshot): Batch? {
        val start = db.agentDao().autoMemoProgress() ?: 0L
        var cursor = start
        // 固定扫描上界，扫描过程中新增的消息留给下次，避免追着持续入库的噪声跑。
        val end = db.messageDao().maxMessageId() ?: return null
        if (cursor >= end) return null
        // 时间下限：宁可漏整理几天前的消息，也不要把无法执行的历史待办塞进列表。
        // SQL 直接过滤旧消息，游标仍按页推进，超出窗口的内容不会被送出。
        val now = clock()
        val zone = DayBoundary.zone
        val sinceTs = now - SCAN_WINDOW_DAYS * 24L * 60 * 60 * 1000
        val attempted = discardedWireIdentities(sinceTs)
        val candidates = ArrayList<WechatMessageEntity>(limit)
        val conversations = mutableMapOf<String, ConversationEntity?>()
        val ambiguous = db.messageDao().ambiguousNotificationPeers().toSet()
        while (cursor < end) {
            val page = db.messageDao().autoMemoCandidates(cursor, end, sinceTs, PAGE_SIZE)
            for (message in page) {
                if (!policy.allows(message) || message.ts > now || !Attention.canSummarize(message)) continue
                if (attempted.isNotEmpty() && wireIdentity(message) in attempted) continue
                if (evidenceFor(message, now, zone) == null) continue
                val conversation = if (conversations.containsKey(message.peerId)) conversations[message.peerId] else {
                    db.messageDao().conversation(message.peerId).also { conversations[message.peerId] = it }
                }
                if (!isEligibleOwner(message, conversation, message.peerId in ambiguous)) continue
                candidates.add(message)
                // 到达上限后不能跳到页尾，余下的有效消息还未发送。
                if (candidates.size == limit) return Batch(candidates, message.id, start)
            }
            if (page.size < PAGE_SIZE) break
            cursor = page.last().id
        }
        return Batch(candidates, end, start)
    }

    private fun wireIdentity(row: WechatMessageEntity): String = DedupKeys.sha256Hex(listOf(
        row.id.toString(), row.dedupKey, row.appSource, row.source, row.peerId, row.ts.toString(),
    ))

    private suspend fun discardedWireIdentities(since: Long): Set<String> = buildSet {
        db.agentDao().discardedWireReceipts(since).forEach { encoded ->
            val entries = runCatching { JSONObject(encoded.orEmpty()).getJSONArray("attempted") }
                .getOrElse { throw SQLiteException("Invalid attempted-source receipt") }
            if (entries.length() == 0) throw SQLiteException("Empty attempted-source receipt")
            for (i in 0 until entries.length()) {
                val proof = entries.optString(i)
                if (proof.length != 64 || proof.any { it !in '0'..'9' && it !in 'a'..'f' }) {
                    throw SQLiteException("Invalid attempted-source identity")
                }
                add(proof)
            }
        }
    }

    private data class InsertResult(val ids: List<Long>, val dropped: Int)

    private suspend fun insertItems(
        items: List<AutoMemoItem>,
        messages: List<WechatMessageEntity>,
        zone: java.time.ZoneId,
    ): InsertResult {
        if (items.isEmpty()) return InsertResult(emptyList(), 0)
        val today = dateProvider()
        val now = clock()
        val byId = currentSourceSnapshots(messages)
        val temp = db.memoDao().list(today, "TEMP")
        val existingTitles = (db.memoDao().list(today, "DAILY") + temp.filter { it.done == 0L })
            .mapTo(mutableSetOf()) { normalize(it.text) }
        var order = (temp.maxOfOrNull { it.sortOrder } ?: 0L) + 1L
        val ids = mutableListOf<Long>()
        var dropped = 0
        for (item in items) {
            val key = normalize(item.title)
            if (key.isBlank() || key in existingTitles) continue
            val cited = item.sourceMsgIds.distinct()
            val sources = cited.mapNotNull { byId[it] }
            val sourceMsg = sources.firstOrNull()
            if (sourceMsg == null || sources.size != cited.size || sources.any {
                    it.appSource != sourceMsg.appSource || it.peerId != sourceMsg.peerId
                }) {
                dropped++
                continue
            }
            val checks = sources.map { evidenceFor(it, now, zone) }
            val dates = checks.filterNotNull().flatMap { it.instants }.toSet()
            val due = parseIso(item.due)
            val groundedDue = dates.singleOrNull()
            // A model can't salvage an expired/ambiguous source by returning null or a new date.
            // Undated same-day actions are fine; they cannot gain a guessed time, even in the title.
            if (checks.any { it == null } || AutoMemoDueEvidence.mentionsTime(item.title) ||
                (dates.isEmpty() && item.due != null) ||
                (dates.isNotEmpty() && (groundedDue == null || groundedDue <= now || due != groundedDue))
            ) {
                dropped++
                continue
            }
            val memoId = db.memoDao().insert(
                MemoItemEntity(
                    kind = "TEMP",
                    text = item.title,
                    sortOrder = order++,
                    cycleDate = today,
                    assignedTime = groundedDue,
                    origin = "AI",
                    sourceApp = sourceMsg.appSource,
                    sourceConv = sourceMsg.peerName,
                    sourceMsgId = sourceMsg.id,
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
        return InsertResult(ids, dropped)
    }

    /** Use from a Room snapshot before provider dispatch or memo writes. */
    private suspend fun currentSourceSnapshots(messages: List<WechatMessageEntity>): Map<Long, WechatMessageEntity> {
        val policy = AiConversationPrivacy(db).snapshot()
        val sentIds = messages.mapTo(mutableSetOf()) { it.id }
        val live = db.messageDao().byIds(sentIds.toList()).associateBy { it.id }
        // The model round trip can race group/mute edits. Classify against the current DB
        // snapshot inside the same transaction as the task and its source links.
        val conversations = messages.map { it.peerId }.distinct().associateWith {
            db.messageDao().conversation(it)
        }
        val ignoredNow = db.messageDao().ignoredPeerIds().toSet()
        val ambiguousNow = db.messageDao().ambiguousNotificationPeers().toSet()
        return messages.filter { sent ->
            val current = live[sent.id]
            current != null && policy.allows(current) && current.peerId !in ignoredNow && current.peerId == sent.peerId && current.appSource == sent.appSource &&
                current.content == sent.content && current.ts == sent.ts && current.sender == sent.sender &&
                current.peerName == sent.peerName && current.dedupKey == sent.dedupKey &&
                current.source == sent.source && current.direction == sent.direction && current.msgType == sent.msgType &&
                isEligibleOwner(current, conversations[sent.peerId], sent.peerId in ambiguousNow)
        }.associateBy { it.id }
    }

    private fun isEligibleOwner(
        message: WechatMessageEntity, conversation: ConversationEntity?, ambiguous: Boolean,
    ): Boolean =
        !ambiguous && conversation?.muted != 1L && NotificationRelevance.evaluate(
            message,
            group = conversation?.isGroup != 0L,
        ).autoMemoEligible

    private data class TimingEvidence(val instants: Set<Long>)

    private fun evidenceFor(message: WechatMessageEntity, now: Long, zone: java.time.ZoneId): TimingEvidence? {
        val text = message.content
        if (message.ts <= 0L || message.ts > now || AutoMemoDueEvidence.isReplay(text) ||
            AutoMemoDueEvidence.isUncertain(text)
        ) return null
        // A pasted transcript's synthetic import timestamp is never a chronology anchor.
        val today = java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val recordedDay = java.time.Instant.ofEpochMilli(message.ts).atZone(zone).toLocalDate()
        val isNotification = message.source == "notification"
        val sameDay = isNotification && recordedDay == today
        val recentCrossMidnight = isNotification && recordedDay == today.minusDays(1) &&
            now - message.ts < CROSS_MIDNIGHT_ANCHOR_MAX_MS
        val displayed = text.take(160)
        val dates = AutoMemoDueEvidence.instants(displayed, message.ts, zone, allowRelative = sameDay || recentCrossMidnight)
        if (recentCrossMidnight && dates.any { java.time.Instant.ofEpochMilli(it).atZone(zone).toLocalDate() != today }) {
            // Carry over only an exact relative deadline that still falls today, not a new
            // future reminder from yesterday. Independent explicit dates keep their previous policy.
            val explicitDates = AutoMemoDueEvidence.instants(displayed, message.ts, zone, allowRelative = false)
            if (dates != explicitDates) return null
        }
        // Don't interpret a trailing old date that the model never saw as an untimed current action.
        if (text.length > displayed.length && AutoMemoDueEvidence.mentionsTime(text.drop(displayed.length - 16))) return null
        if (dates.isNotEmpty()) return TimingEvidence(dates).takeIf { dates.size == 1 && dates.single() > now }
        return TimingEvidence(emptySet()).takeIf { sameDay && !AutoMemoDueEvidence.mentionsTime(text) }
    }

    private fun normalize(text: String): String =
        AutoMemoDueEvidence.withoutLeadingExactTime(text).lowercase().replace(TITLE_PUNCTUATION, "")

    private fun parseIso(text: String?): Long? {
        if (text.isNullOrBlank()) return null
        return runCatching { java.time.OffsetDateTime.parse(text).toInstant().toEpochMilli() }
            .getOrNull()
    }
}




