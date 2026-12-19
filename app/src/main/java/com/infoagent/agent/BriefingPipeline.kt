package com.infoagent.agent

import com.infoagent.capture.Attention
import com.infoagent.capture.NotificationRelevance
import kotlinx.coroutines.flow.first
import com.infoagent.agent.model.Brief
import com.infoagent.data.db.AgentRunEntity
import com.infoagent.data.db.AiConversationPrivacy
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.StoredContentEpoch
import com.infoagent.data.db.ContentDispatchBoundary
import com.infoagent.data.db.WechatMessageEntity
import com.infoagent.data.util.DayBoundary
import com.infoagent.data.util.DedupKeys
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

/** 本次简报的素材/用量元信息（A5：让 token 与窗口可见） */
data class BriefStats(
    val materialCount: Int = 0,
    val windowStart: Long = 0,
    val windowEnd: Long = 0,
    val estInputTokens: Int = 0,
    val tokensIn: Long = 0,
    val tokensOut: Long = 0,
    val droppedNoise: Int = 0,
    val deferredMessages: Int = 0,
)

/** 一次简报结果（含缓存/降级元信息，UI 直接消费） */
data class BriefRun(
    val brief: Brief?,
    val runId: Long,
    val fromCache: Boolean = false,
    val stale: Boolean = false,
    val rawText: String? = null,
    val error: String? = null,
    val stats: BriefStats? = null,
    /** D3：素材不足/额度/未配置/锁占用——给 Worker 判断「不必重试」 */
    val permanent: Boolean = false,
)

/** v3：一次增量片段的结果 */
data class SliceRun(
    val sliceId: Long,
    val seq: Int,
    val trigger: String,
    val fromTs: Long,
    val toTs: Long,
    val brief: Brief?,
    val state: String, // OK/FAILED/SKIPPED
    val newCount: Int = 0,
    val error: String? = null,
    val stats: BriefStats? = null,
    val permanent: Boolean = false,
)

/**
 * 三段简报流水线（§8.3）：窗口取数 → 缓存键 → 预算 → 调用 → SafeParser → 落库。
 * - 窗口：MORNING 前日22:00–当日10:00；AFTERNOON 10:00–13:30；EVENING 13:30–22:00；MANUAL 0:00–now
 * - 缓存：input_hash 命中直接返回（§8.7 D04）
 * - 失败：返回 error + 标记 stale（UI 显示上次成功简报）
 */
class BriefingPipeline(
    private val db: InfoAgentDatabase,
    private val client: AgentClient,
    private val configProvider: suspend () -> ApiConfig?,
    private val clock: () -> Long = System::currentTimeMillis,
    private val dateProvider: () -> String = { DayBoundary.today() },
    private val boundsProvider: () -> WindowBounds = { WindowBounds() },
    /** 外部信息（天气/搜索）：为 null 表示未启用，pipeline 就直接跳过这一层 */
    private val enricher: Enricher? = null,
) {

    // 预算日期必须与 pipeline 的业务日期一致（否则跨零点/测试固定日期时会绕过额度）
    private val budget = BudgetGuard(db.agentDao(), dateProvider)

    /** 追加/替换外部信息层（构造器带尾随 lambda，UI 侧用这个更清晰） */
    fun withEnricher(enricher: Enricher?): BriefingPipeline =
        BriefingPipeline(db, client, configProvider, clock, dateProvider, boundsProvider, enricher)

    private val privacy = AiConversationPrivacy(db)

    private suspend fun <T> sendAtPrivacyRevision(
        revision: Long, sources: MessageWireSources, delivery: WireBodyDelivery? = null, send: suspend () -> T,
    ): T {
        suspend fun ensure() {
            StoredContentEpoch.ensure(db)
            privacy.ensure(revision)
            sources.ensure()
        }
        ensure()
        return withContext(ModelWireGuard(::ensure, checkAtWire = sources::ensure, delivery = delivery) { permit, go ->
            privacy.enqueue(revision, permit, go)
        }) { send() }
    }

    private data class Gathered(
        val privacyRevision: Long,
        val wireMessages: List<WechatMessageEntity>,
        val wireMemoSources: List<WechatMessageEntity>,
        val input: BriefingInput,
        val sourcePeers: Map<Long, String>,
        val sourceApps: Map<Long, String>,
        val prioritySourceIds: Set<Long>,
        val wechatLines: String,
        val dailyLines: String,
        val tempLines: String,
        val stageLines: String,
        val factsLines: String,
        val done: Int,
        val dailyCount: Int,
        val tempCount: Int,
        val stageCount: Int,
        val droppedNoise: Int,
        /** 本窗口里被「采集范围」开关挡掉的条数（只用于向用户解释，不进 prompt） */
        val mutedSkipped: Int = 0,
        val localOnlySkipped: Int = 0,
        val materialCount: Int,
        val windowStart: Long,
        val windowEnd: Long,
        val unpickedEligible: List<WechatMessageEntity> = emptyList(),
        val eligibleIds: Set<Long> = emptySet(),
    )

    suspend fun generate(
        window: String,
        manual: Boolean = false,
        force: Boolean = false,
        onDelta: ((String) -> Unit)? = null,
    ): BriefRun = try {
        StoredContentEpoch.scoped(db) { generateInGeneration(window, manual, force, onDelta) }
    } catch (_: StoredContentEpoch.Changed) {
        BriefRun(null, 0, error = "本机内容已清理", permanent = true)
    } catch (e: AiConversationPrivacy.Revoked) {
        BriefRun(null, 0, error = e.message, permanent = true)
    } catch (e: MessageWireSources.Changed) {
        BriefRun(null, 0, error = e.message, permanent = true)
    }

    private suspend fun generateInGeneration(
        window: String, manual: Boolean, force: Boolean, onDelta: ((String) -> Unit)?,
    ): BriefRun = withContext(Dispatchers.Default) {
        val now = clock()
        val bizDate = dateProvider()
        val config = configProvider()
            ?: return@withContext BriefRun(null, 0, error = "还没有配置 API（设置里填写接口地址与 Key）", permanent = true)

        val scheduledMaterial = !manual && window != "MANUAL"
        // C3：读库异常必须落到 BriefRun.error，否则 UI 的 running 会永久卡住
        val gathered = try {
            gather(window, bizDate, now, config, boundsProvider())
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            return@withContext BriefRun(null, 0, error = "读取素材失败：${e.message?.take(80)}")
        }
        if (gathered.input.messages.isEmpty() && gathered.dailyCount == 0 && gathered.tempCount == 0 && gathered.stageCount == 0) {
            return@withContext BriefRun(null, 0, error = "今天还没有消息和备忘，先攒点素材吧", permanent = true)
        }
        if (scheduledMaterial && gathered.materialCount == 0) {
            return@withContext BriefRun(null, 0, error = "没有筛出需要处理或关注的新消息", permanent = true)
        }
        val inputHash = CanonicalHasher.inputHash(gathered.input)
        val priorityKey = DedupKeys.contentHash(gathered.prioritySourceIds.sorted().joinToString(","))
        val cacheKey = "brief_${Prompts.VERSION}:relevance2:p${gathered.privacyRevision}:${if (scheduledMaterial) "scheduled" else "manual"}:$inputHash:$priorityKey"

        val baseStats = BriefStats(
            materialCount = gathered.materialCount,
            windowStart = gathered.windowStart,
            windowEnd = gathered.windowEnd,
            estInputTokens = gathered.wechatLines.length * 2 / 3,
            droppedNoise = gathered.droppedNoise,
        )

        db.agentDao().runByCacheKey(cacheKey)?.let { cached ->
            if (force) return@let
            val brief = cached.briefJson?.let { json ->
                (SafeParser.parseBrief(json, window) as? SafeParser.Result.Ok)?.let { sanitize(it.value) }
            }
            if (brief != null) {
                privacy.ensure(gathered.privacyRevision)
                return@withContext BriefRun(
                    brief,
                    cached.id,
                    fromCache = true,
                    stale = cached.stale == 1L,
                    stats = baseStats.copy(
                        tokensIn = cached.tokensUsed ?: 0L,
                    ),
                )
            }
        }

        val useCase = if (manual) BudgetGuard.USE_MANUAL else BudgetGuard.USE_BRIEF
        if (!budget.canSpend(useCase, manual = manual)) {
            return@withContext BriefRun(
                null,
                0,
                error = "今日调用额度已用完（手动 10 次/日，自动简报 3 次/日）",
                permanent = true,
                stats = baseStats,
            )
        }

        val prompt = listOf(
            ChatMessage("system", Prompts.BRIEF_SYSTEM + BRIEF_SOURCE_SCOPE),
            ChatMessage(
                "user",
                Prompts.briefUserPrompt(
                    window = window,
                    bizDate = bizDate,
                    wechatLines = gathered.wechatLines,
                    memoDaily = gathered.dailyLines,
                    memoTemp = gathered.tempLines,
                    memoStage = gathered.stageLines,
                    doneCount = gathered.done,
                    dailyCount = gathered.dailyCount,
                    topFacts = gathered.factsLines,
                ),
            ),
        )

        val result = try {
            val started = clock()
            StoredContentEpoch.ensure(db)
            val receipt = ContentDispatchBoundary.receipt()
            val wireSources = MessageWireSources(db, gathered.wireMessages + gathered.wireMemoSources)
            sendAtPrivacyRevision(gathered.privacyRevision, wireSources) {
                client.complete(config, prompt, onDelta?.let { consumer ->
                    { delta -> if (ContentDispatchBoundary.receipt() === receipt) consumer(delta) }
                })
            }.also { r ->
                // R5：此前 agent_trace 只有导出导入读写，补上真实调用审计（成本/延迟/模型）
                runCatching {
                    StoredContentEpoch.write(db) { db.agentDao().insertTrace(
                        com.infoagent.data.db.AgentTraceEntity(
                            callId = java.util.UUID.randomUUID().toString(),
                            useCase = useCase,
                            model = config.model,
                            promptVersion = Prompts.VERSION,
                            contractVersion = SafeParser.BRIEF_CONTRACT,
                            tokensIn = r.tokensIn,
                            tokensOut = r.tokensOut,
                            latencyMs = clock() - started,
                            parseResult = "ok",
                            createdAt = clock(),
                        ),
                    ) }
                }
            }
        } catch (e: AiConversationPrivacy.Revoked) {
            throw e
        } catch (e: MessageWireSources.Changed) {
            throw e
        } catch (e: IOException) {
            val fallback = latestRun(window, bizDate)
            val msg = e.message.orEmpty()
            val permanent = msg.contains("401") || msg.contains("403") ||
                msg.contains("素材过长") || msg.contains("上下文")
            return@withContext BriefRun(
                null,
                fallback?.id ?: 0,
                error = mapError(e, manual = manual),
                stale = fallback != null,
                permanent = permanent,
                stats = baseStats,
            )
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            val fallback = latestRun(window, bizDate)
            return@withContext BriefRun(
                null,
                fallback?.id ?: 0,
                error = "调用失败：${e.message?.take(120)}",
                stale = fallback != null,
                stats = baseStats,
            )
        }

        budget.record(useCase, result.tokensIn, result.tokensOut, costEstimate(result.tokensIn, result.tokensOut))

        privacy.ensure(gathered.privacyRevision)
        when (val parsed = SafeParser.parseBrief(result.content, window)) {
            is SafeParser.Result.Ok -> {
                val payload = groundedPayload(result.content, gathered)
                val runId = StoredContentEpoch.write(db) {
                    privacy.ensure(gathered.privacyRevision)
                    db.agentDao().insertRun(
                    AgentRunEntity(
                        bizDate = bizDate,
                        window = window,
                        inputHash = inputHash,
                        cacheKey = cacheKey,
                        contractVersion = SafeParser.BRIEF_CONTRACT,
                        promptVersion = Prompts.VERSION,
                        model = config.model,
                        temperature = config.temperature,
                        maxTokens = config.maxTokens.toLong(),
                        briefJson = payload,
                        tokensUsed = result.tokensIn + result.tokensOut,
                        costEst = costEstimate(result.tokensIn, result.tokensOut),
                        createdAt = now,
                        updatedAt = now,
                    ),
                ) }
                BriefRun(
                    groundedBrief(payload, window, parsed.value),
                    runId,
                    fromCache = false,
                    rawText = result.content,
                    stats = baseStats.copy(tokensIn = result.tokensIn, tokensOut = result.tokensOut),
                )
            }
            is SafeParser.Result.Failed -> {
                val fallback = latestRun(window, bizDate)
                BriefRun(
                    brief = null,
                    runId = fallback?.id ?: 0,
                    stale = fallback != null,
                    rawText = result.content,
                    error = parsed.reason,
                    stats = baseStats.copy(tokensIn = result.tokensIn, tokensOut = result.tokensOut),
                )
            }
        }
    }

    /**
     * v3 增量片段：区间 = [上一条 OK 的 to_ts, now)，起点缺失则当天 00:00。
     * 结果无论是 OK/FAILED/SKIPPED 都会落一条 brief_slice，时间轴才完整。
     */
    suspend fun generateSlice(
        trigger: String,
        force: Boolean = false,
        /** P0-1：不为空时表示“重试这条失败片段”，沿用原区间并原地更新该行 */
        retryOf: Long? = null,
        /** 定时档期截止：不读取原调度时刻之后的通知，手动生成不受此限。 */
        historicalUpperBoundTs: Long? = null,
        /** Scheduled content can belong to an older day; real model calls still use today's quota. */
        scheduledBizDate: String? = null,
        onFirstModelBody: (() -> Unit)? = null,
    ): SliceRun = try {
        StoredContentEpoch.scoped(db) {
            generateSliceInGeneration(trigger, force, retryOf, historicalUpperBoundTs, scheduledBizDate, onFirstModelBody)
        }
    } catch (_: StoredContentEpoch.Changed) {
        SliceRun(
            sliceId = 0, seq = 0, trigger = trigger, fromTs = 0, toTs = 0, brief = null, state = "SKIPPED",
            newCount = 0, error = "本机内容已清理", permanent = true, stats = BriefStats(0, 0, 0, 0, 0, 0),
        )
    } catch (e: AiConversationPrivacy.Revoked) {
        SliceRun(sliceId = 0, seq = 0, trigger = trigger, fromTs = 0, toTs = 0, brief = null, state = "SKIPPED",
            newCount = 0, error = e.message, permanent = true, stats = BriefStats(0, 0, 0, 0, 0, 0))
    } catch (e: MessageWireSources.Changed) {
        SliceRun(sliceId = 0, seq = 0, trigger = trigger, fromTs = 0, toTs = 0, brief = null, state = "SKIPPED",
            newCount = 0, error = e.message, permanent = true, stats = BriefStats(0, 0, 0, 0, 0, 0))
    }

    private suspend fun generateSliceInGeneration(
        trigger: String, force: Boolean, retryOf: Long?, historicalUpperBoundTs: Long?, scheduledBizDate: String?,
        onFirstModelBody: (() -> Unit)?,
    ): SliceRun = withContext(Dispatchers.Default) {
        val original = retryOf?.let { db.briefSliceDao().byId(it) }
        if (retryOf != null && original == null) {
            return@withContext SliceRun(
                sliceId = 0, seq = 0, trigger = trigger, fromTs = 0, toTs = 0,
                brief = null, state = "FAILED", newCount = 0,
                error = "要重试的片段不存在（可能已被删除）", permanent = false,
                stats = BriefStats(0, 0, 0, 0, 0, 0),
            )
        }
        val now = clock()
        // Tapping retry is explicit but must not broaden the original automatic material scope.
        val scheduledMaterial = (original?.trigger ?: trigger) != "MANUAL"
        val bizDate = original?.bizDate ?: scheduledBizDate ?: dateProvider()
        val prev = db.briefSliceDao().latestOk(bizDate)
        val coveredMaxId = db.briefSliceDao().maxCoveredId(bizDate) ?: 0L
        val bounds = boundsProvider()
        val from = original?.fromTs ?: prev?.toTs ?: if (coveredMaxId == 0L) {
            firstSliceFrom(bizDate, bounds)
        } else startOfDay(bizDate)
        val to = original?.toTs ?: (historicalUpperBoundTs?.let { minOf(now, it) } ?: now)
        val rangeText = "${clockText(from)}–${clockText(to)}"

        // v4 增量按**消息 id**取，不按时间戳：通知里的 postTime 在部分 ROM 上会沿用首次投递时间，
        // 迟到消息/时钟回拨也会让 ts 落在水位线之前——按 ts 切窗会把这类新消息永久挡在外面，
        // 表现就是「再补一份还是之前那几句，最新数据永远进不来」。
        // 老片段（covered_max_id=0）保持按时间窗取数，兼容历史数据。
        val byId = retryOf == null && coveredMaxId > 0L
        var readFailed = false
        val fresh: List<WechatMessageEntity> = try {
            if (retryOf != null) {
                // 重试按原区间重新取素材（不依赖当前水位）
                db.messageDao().messagesBetween(from, to)
            } else if (byId && historicalUpperBoundTs != null) {
                db.messageDao().messagesAfterIdThroughHistoricalWindow(coveredMaxId, to, SLICE_MESSAGE_LIMIT)
            } else if (byId) {
                db.messageDao().messagesAfterId(coveredMaxId, SLICE_MESSAGE_LIMIT)
            } else {
                db.messageDao().messagesBetween(from, to)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            readFailed = true
            emptyList()
        }
        val newMaxId = fresh.maxOfOrNull { it.id } ?: coveredMaxId
        val overflow = BriefOverflowStore(db)

        suspend fun record(
            state: String,
            brief: Brief?,
            payload: String?,
            newCount: Int,
            tokensIn: Long,
            tokensOut: Long,
            error: String?,
            permanent: Boolean,
            materialCount: Int,
            /**
             * 成功或整批明确被过滤时才推进水位：额度用完/解析失败/读库失败这些片段没被总结过，
             * 推进了就等于把这批新消息永久吞掉。
             */
            covered: Long = if (state == "OK") newMaxId else coveredMaxId,
            /** 本次用到的外部事实（换行分隔），存进 context_json 供 UI 展示「参考了什么」 */
            context: String = "",
            deferred: List<WechatMessageEntity> = emptyList(),
            blockedOverflow: List<Long> = emptyList(),
            overflowOffer: String? = null,
            unsentOffer: String? = null,
            privacyRevision: Long? = null,
        ): SliceRun {
            val seq: Int
            val id: Long
            if (retryOf != null) {
                // P0-1：原地更新，不新增行；seq/区间保持不变
                seq = original?.seq ?: 0
                id = retryOf
                val updated = StoredContentEpoch.write(db) {
                    privacyRevision?.let { privacy.ensure(it) }
                    db.briefSliceDao().updateResult(
                    id = retryOf,
                    payload = payload,
                    newCount = newCount,
                    tokensIn = tokensIn,
                    tokensOut = tokensOut,
                    cost = costEstimate(tokensIn, tokensOut),
                    state = state,
                    error = error,
                    coveredMaxId = covered,
                    context = context,
                    createdAt = now,
                    aiPolicyRevision = privacyRevision,
                ) }
                if (updated <= 0) error("保存失败：片段 $retryOf 更新未生效")
            } else {
                // P0-2：seq 与插入放在同一个写事务里，且用 MAX(seq)+1；异常不再吞成 0
                val inserted = StoredContentEpoch.write(db) {
                    privacyRevision?.let { privacy.ensure(it) }
                    if (unsentOffer != null) {
                        val scope = materialScope()
                        overflow.releaseUnsent(unsentOffer) { current ->
                            current.ts <= to && current.peerId !in scope.muted && current.peerId !in scope.ignored &&
                                scope.evaluate(current).scheduledEligible && Attention.canSummarize(current)
                        }
                    }
                    if (state == "OK" || (state == "SKIPPED" && blockedOverflow.isNotEmpty())) {
                        overflow.record(deferred, blockedOverflow, overflowOffer, now)
                    }
                    val next = db.briefSliceDao().maxSeq(bizDate) + 1
                    val rowId = db.briefSliceDao().insert(
                        com.infoagent.data.db.BriefSliceEntity(
                            bizDate = bizDate,
                            seq = next,
                            trigger = trigger,
                            fromTs = from,
                            toTs = to,
                            payloadJson = payload,
                            newCount = newCount,
                            tokensIn = tokensIn,
                            tokensOut = tokensOut,
                            costEst = costEstimate(tokensIn, tokensOut),
                            state = state,
                            error = error,
                            createdAt = now,
                            readAt = null,
                            coveredMaxId = covered,
                            contextJson = context,
                            aiPolicyRevision = privacyRevision,
                        ),
                    )
                    next to rowId
                }
                seq = inserted.first
                id = inserted.second
            }
            return SliceRun(
                sliceId = id,
                seq = seq,
                trigger = trigger,
                fromTs = from,
                toTs = to,
                brief = brief,
                state = state,
                newCount = newCount,
                error = error,
                permanent = permanent,
                stats = BriefStats(
                    materialCount = materialCount,
                    deferredMessages = deferred.size,
                    windowStart = from,
                    windowEnd = to,
                    estInputTokens = 0,
                    tokensIn = tokensIn,
                    tokensOut = tokensOut,
                ),
            )
        }

        if (readFailed) {
            return@withContext record("FAILED", null, null, 0, 0, 0, "读取消息失败，请重试", false, 0)
        }
        // 手动是用户的显式动作，不受「5 分钟防抖」限制（否则刚补过一份再点就永远没反应）
        if (!force && trigger != "MANUAL" && to - from < 5 * 60_000L) {
            return@withContext record("SKIPPED", null, null, 0, 0, 0, "间隔不足 5 分钟，已跳过", true, 0)
        }
        val config = configProvider()
            ?: return@withContext record("SKIPPED", null, null, 0, 0, 0, "还没有配置 API（设置里填写接口地址与 Key）", true, 0)

        val batch: BriefOverflowStore.Input
        val gathered = try {
            batch = overflow.load(fresh, now, to, includeOverflow = retryOf == null)
            gather(
                window = trigger,
                bizDate = bizDate,
                now = now,
                config = config,
                bounds = bounds,
                rangeOverride = longArrayOf(from, to),
                messagesOverride = (batch.fresh + batch.deferred).distinctBy { it.id },
                priorDeferred = batch.deferred.map { it.id }.toSet(),
            )
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            return@withContext record("FAILED", null, null, 0, 0, 0, "读取素材失败：${e.message?.take(80)}", false, 0)
        }
        val overflowBlocked = batch.unusable + batch.deferred.map { it.id }.filterNot(gathered.eligibleIds::contains)
        // Report only evaluated candidates. An empty prompt is not proof of no captured messages.
        val storedCandidates = batch.fresh.size + batch.deferred.size
        val withheldCount = overflowBlocked.distinct().size
        val withheld = if (withheldCount == 0) "" else "；有 ${withheldCount} 条暂存消息不再符合发送条件"
        val mutedNote = if (gathered.mutedSkipped == 0) "" else
            "；其中 ${gathered.mutedSkipped} 条属于你设为不采集的会话"
        val localNote = if (gathered.localOnlySkipped == 0) "" else
            "；其中 ${gathered.localOnlySkipped} 条仅保留在本机"
        val filtered = if (storedCandidates == 0) null else
            "本段检查了 ${storedCandidates} 条消息，没有符合整理条件的内容$mutedNote$localNote$withheld"
        if (scheduledMaterial && gathered.materialCount == 0 && (fresh.isNotEmpty() || gathered.dailyCount + gathered.tempCount + gathered.stageCount > 0)) {
            return@withContext record("SKIPPED", null, null, 0, 0, 0,
                filtered ?: ("没有新消息，保留待办供今日页查看" + withheld),
                true, 0, covered = newMaxId, blockedOverflow = overflowBlocked)
        }
        if (gathered.input.messages.isEmpty() && gathered.dailyCount == 0 &&
            gathered.tempCount == 0 && gathered.stageCount == 0
        ) {
            val reason = filtered ?: run {
                // This might be a catch-up for yesterday. Neither the rest of the same day nor
                // a later day may contribute to the count describing the plan's actual cutoff.
                val day = if (DayBoundary.isValid(bizDate)) DayBoundary.dayRange(bizDate) else null
                val dayCount = if (day == null) null else try {
                    val through = minOf(to, day[1] - 1L)
                    if (through < day[0]) 0 else db.messageDao().countBetween(day[0], through + 1L)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null // No count is more reliable than reporting a failed query as zero.
                }
                val daySummary = dayCount?.let { "；当天截至本段结束共记录 ${it} 条" }.orEmpty()
                "这一段没有新消息（$rangeText$daySummary）$withheld"
            }
            return@withContext record(
                "SKIPPED", null, null, 0, 0, 0, reason, true, 0, blockedOverflow = overflowBlocked,
            )
        }
        val useCase = if (trigger == "MANUAL") BudgetGuard.USE_MANUAL else BudgetGuard.USE_BRIEF
        if (!budget.canSpend(useCase, manual = trigger == "MANUAL")) {
            return@withContext record(
                "SKIPPED", null, null, 0, 0, 0,
                "今日调用额度已用完（手动 10 次/日，自动简报 3 次/日）", true, gathered.materialCount,
            )
        }

        val picked = gathered.input.messages.mapTo(hashSetOf()) { it.id }
        val carried = batch.deferred.filter { it.id in picked }
        val overflowOffer = if (carried.isEmpty()) null else java.util.UUID.randomUUID().toString()
        val prevSummary = try {
            priorDigest(prev)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            // Optional context: don't replay the old summary if its evidence cannot be verified.
            PriorDigest()
        }
        val wireSources = MessageWireSources(db, gathered.wireMessages + gathered.wireMemoSources + prevSummary.sources)

        // 外部信息：用用户自己的天气/搜索 key 查「今天要做的这件事」相关的实时事实。
        // 查不到就返回空，prompt 里不会出现【外部信息】——绝不假装联网。
        val external = (if (carried.isEmpty() && gathered.privacyRevision == 0L) enricher else null)?.let { e ->
            try {
                val sourceEvidence = MessageWireSources(db, gathered.wireMessages)
                sendAtPrivacyRevision(gathered.privacyRevision, sourceEvidence) { e.enrich(client, config, gathered.wechatLines, bizDate) }
            } catch (blocked: AiConversationPrivacy.Revoked) {
                throw blocked
            } catch (blocked: MessageWireSources.Changed) {
                throw blocked
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        }
        val externalBlock = external?.toPromptBlock().orEmpty()

        val prompt = listOf(
            ChatMessage("system", Prompts.BRIEF_SYSTEM + BRIEF_SOURCE_SCOPE),
            ChatMessage(
                "user",
                Prompts.briefUserPrompt(
                    window = trigger,
                    bizDate = bizDate,
                    wechatLines = gathered.wechatLines,
                    memoDaily = gathered.dailyLines,
                    memoTemp = gathered.tempLines,
                    memoStage = gathered.stageLines,
                    doneCount = gathered.done,
                    dailyCount = gathered.dailyCount,
                    topFacts = gathered.factsLines,
                    prevSummary = prevSummary.text,
                    rangeText = rangeText,
                    externalFacts = externalBlock,
                    extraInstruction = null, // 去重规则已写在【上一条简报摘要】标题里，不再重复一遍
                ),
            ),
        )

        if (overflowOffer != null) {
            if (configProvider() != config) return@withContext record(
                "SKIPPED", null, null, 0, 0, 0, "模型设置已变更，本次未发送暂存消息", true, 0,
            )
            val started = StoredContentEpoch.write(db) { overflow.beginOffer(carried, overflowOffer) { messages ->
                privacy.ensure(gathered.privacyRevision)
                val scope = materialScope()
                messages.all { message ->
                    message.ts <= to && message.peerId !in scope.muted && message.peerId !in scope.ignored &&
                        scope.evaluate(message).scheduledEligible && Attention.canSummarize(message)
                }
            } }
            if (!started) return@withContext record(
                "SKIPPED", null, null, 0, 0, 0, "有暂存消息的来源或权限发生变化，本次未发送", true, 0,
            )
        }
        val delivery = WireBodyDelivery(onFirstModelBody)
        val result = try {
            val started = clock()
            StoredContentEpoch.ensure(db)
            sendAtPrivacyRevision(gathered.privacyRevision, wireSources, delivery) {
                delivery.entering(client)
                client.complete(config, prompt)
            }.also { r ->
                runCatching {
                    StoredContentEpoch.write(db) { db.agentDao().insertTrace(
                        com.infoagent.data.db.AgentTraceEntity(
                            callId = java.util.UUID.randomUUID().toString(),
                            useCase = useCase,
                            model = config.model,
                            promptVersion = Prompts.VERSION,
                            contractVersion = SafeParser.BRIEF_CONTRACT,
                            tokensIn = r.tokensIn,
                            tokensOut = r.tokensOut,
                            latencyMs = clock() - started,
                            parseResult = "ok",
                            createdAt = clock(),
                        ),
                    ) }
                }
            }
        } catch (e: AiConversationPrivacy.Revoked) {
            if (overflowOffer == null || delivery.mayHaveStarted()) throw e
            return@withContext record(
                "SKIPPED", null, null, 0, 0, 0, e.message, true, gathered.materialCount,
                unsentOffer = overflowOffer,
            )
        } catch (e: MessageWireSources.Changed) {
            // If writing may have begun, keep the offer claimed: even a body that
            // ended with an error may already have disclosed the attempted material.
            return@withContext record(
                "SKIPPED", null, null, 0, 0, 0, e.message, true, gathered.materialCount,
                unsentOffer = overflowOffer.takeUnless { delivery.mayHaveStarted() },
            )
        } catch (e: IOException) {
            val msg = e.message.orEmpty()
            val permanent = msg.contains("401") || msg.contains("403") ||
                msg.contains("素材过长") || msg.contains("上下文")
            return@withContext record(
                if (permanent) "SKIPPED" else "FAILED", null, null, 0, 0, 0,
                mapError(e, manual = trigger == "MANUAL"), permanent, gathered.materialCount,
            )
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            return@withContext record(
                "FAILED", null, null, 0, 0, 0,
                "调用失败：${e.message?.take(120)}", false, gathered.materialCount,
            )
        }

        budget.record(useCase, result.tokensIn, result.tokensOut, costEstimate(result.tokensIn, result.tokensOut))

        // 截断（finish_reason=length）意味着**后面的字段整节丢了**——哪怕能补全解析，
        // 用户拿到的也是半份简报。所以只要截断就给一次加长的机会，并且只在第二次更完整时替换。
        var final = result
        var parsed = SafeParser.parseBriefLenient(final.content, trigger)
        var retried = false
        val retryMaxTokens = (config.maxTokens.toLong() * 2).coerceAtMost(8192L).toInt()
        if (overflowOffer == null && final.finishReason == "length" && retryMaxTokens > config.maxTokens &&
            budget.canSpend(useCase, manual = trigger == "MANUAL")
        ) {
            val bigger = config.copy(maxTokens = retryMaxTokens, temperature = 0.2)
            retried = true
            val second = try {
                sendAtPrivacyRevision(gathered.privacyRevision, wireSources) { client.complete(bigger, prompt) }
            } catch (e: Exception) {
                if (e is AiConversationPrivacy.Revoked || e is MessageWireSources.Changed ||
                    e is kotlinx.coroutines.CancellationException) throw e
                null
            }
            if (second != null) {
                budget.record(useCase, second.tokensIn, second.tokensOut, costEstimate(second.tokensIn, second.tokensOut))
                val secondParsed = SafeParser.parseBriefLenient(second.content, trigger)
                val current = (parsed as? SafeParser.Result.Ok)?.value
                val candidate = (secondParsed as? SafeParser.Result.Ok)?.value
                if (candidate != null && (current == null || completeness(candidate) >= completeness(current))) {
                    final = second
                    parsed = secondParsed
                }
            }
        }

        privacy.ensure(gathered.privacyRevision)
        return@withContext when (parsed) {
            is SafeParser.Result.Ok -> {
                val payload = groundedPayload(final.content, gathered)
                val brief = groundedBrief(payload, trigger, parsed.value)
                // 新增 = 这一段真正读进来的新消息条数（不是产出条目数），用户看到的「新增 N」才有意义
                record(
                    "OK", brief, payload, gathered.input.messages.size,
                    final.tokensIn, final.tokensOut, null, false, gathered.materialCount,
                    context = external?.lines?.joinToString("\n").orEmpty(),
                    deferred = if (retryOf == null) {
                        val freshIds = batch.fresh.mapTo(hashSetOf()) { it.id }
                        gathered.unpickedEligible.filter { it.id in freshIds }
                    } else emptyList(),
                    blockedOverflow = overflowBlocked,
                    overflowOffer = overflowOffer,
                    privacyRevision = gathered.privacyRevision,
                )
            }
            is SafeParser.Result.Failed -> record(
                "FAILED", null, final.content, 0,
                final.tokensIn, final.tokensOut,
                explainParseFailure(parsed.reason, final, retried), false, gathered.materialCount,
            )
        }
    }

    /** 两次输出谁更完整（截断重试时用来决定是否替换） */
    /** P0-1：按 id 重试一条失败片段——沿用原 from/to，成功后原地更新该行（seq/总数不变） */
    suspend fun retrySlice(id: Long): SliceRun = generateSlice("MANUAL", force = true, retryOf = id)

    private val BRIEF_SOURCE_SCOPE = """

        【本地筛选范围】元数据 use=仅供上下文 的消息可说明背景，但不能单独当成用户本人
        的任务、答复、提醒或承诺。群里明确交给旁人的事只作背景；不要把普通 @昵称 判成用户。
        计划中 source=chat 的每一项还必须提供 refs（真正支持此用户行动的消息编号）；仅背景不放入聊天计划。
    """.trimIndent().let { "\n\n$it" }

    private fun groundedBrief(payload: String, window: String, original: Brief): Brief {
        val checked = SafeParser.parseBrief(payload, window) as? SafeParser.Result.Ok
        return sanitize(checked?.value ?: original.copy(wechatPoints = emptyList(), advice = emptyList()))
    }

    /** 只允许引用本次真正发出的编号，同时约束通知、缓存和历史回看。 */
    private fun groundedPayload(raw: String, gathered: Gathered): String {
        val root = runCatching { org.json.JSONObject(SafeParser.extractJson(raw) ?: "") }
            .getOrNull() ?: SafeParser.repairTruncated(raw)?.let { runCatching { org.json.JSONObject(it) }.getOrNull() } ?: return "{}"
        val ids = gathered.input.messages.map { it.id }.toSet()
        val facts = gathered.input.topFacts.map { it.first }.toSet()
        for (field in listOf("wechat_points", "advice", "topics", "recommendations")) {
            val items = root.optJSONArray(field) ?: continue
            val accepted = org.json.JSONArray()
            val memory = field == "recommendations"
            val key = if (memory) "memory_refs" else "refs"
            val allowed = if (memory) facts else ids
            for (i in 0 until items.length()) {
                val item = items.optJSONObject(i) ?: continue
                val refs = item.optJSONArray(key)
                val valid = (0 until (refs?.length() ?: 0)).map { refs!!.optLong(it) }
                    .distinct().filter { it in allowed }.toMutableList()
                if (field == "wechat_points") {
                    val peer = item.optString("conv")
                    valid.removeAll { gathered.sourcePeers[it] != peer }
                    // 兼容旧格式。只在同名会话恰好有一条素材且没有提供编号时回填。
                    if (refs == null) {
                        gathered.sourcePeers.filterValues { it == peer }.keys.singleOrNull()?.let { valid.add(it) }
                    }
                    if (valid.mapNotNull { gathered.sourceApps[it] }.distinct().size > 1) continue
                }
                if (field == "advice" && (refs?.length() ?: 0) > 0 &&
                    (valid.isEmpty() || valid.any { it !in gathered.prioritySourceIds })) continue
                if (valid.isEmpty() && (field != "advice" || item.optString("kind", "reply") == "reply" ||
                        (refs?.length() ?: 0) > 0)) continue
                item.put(key, org.json.JSONArray(valid))
                accepted.put(item)
            }
            root.put(field, accepted)
        }
        root.optJSONObject("plan")?.let { plan ->
            plan.optJSONArray("timeline")?.let { timeline ->
                val accepted = org.json.JSONArray()
                for (i in 0 until timeline.length()) {
                    val item = timeline.optJSONObject(i) ?: continue
                    if (item.optString("source").equals("chat", ignoreCase = true)) {
                        val refs = item.optJSONArray("refs") ?: continue
                        val cited = (0 until refs.length()).map { refs.optLong(it, -1L) }
                        if (cited.isEmpty() || cited.any { it !in gathered.prioritySourceIds }) continue
                    }
                    accepted.put(item)
                }
                plan.put("timeline", accepted)
            }
        }
        return root.toString()
    }

    private fun completeness(brief: com.infoagent.agent.model.Brief): Int =
        brief.wechatPoints.size + brief.advice.size * 2 + brief.topics.size * 2 +
            brief.plan.timeline.size + brief.recommendations.size

    /**
     * 把「解析失败」翻译成用户能自己动手的一句话。
     *
     * 原来的 "JSON 解析失败（已缓存原文）" 对用户等于没说：
     * 他不知道是被截断（调大 max_tokens）、还是模型不肯按格式答（换模型）。
     */
    private fun explainParseFailure(reason: String, result: com.infoagent.agent.ChatResult, retried: Boolean): String {
        val head = result.content.trim().take(60).replace("\n", " ")
        return when {
            result.content.isBlank() ->
                "模型返回了空内容（可能是推理模型或流式中断）。换成 deepseek-chat 这类非推理模型，或点重试。"
            result.finishReason == "length" ->
                "输出被 max_tokens 截断${if (retried) "（已自动加长重试仍不够）" else ""}：把设置里的 max_tokens 调到 3500 以上再试。原文已缓存。"
            head.isEmpty() ->
                "$reason（原文已缓存）"
            else ->
                "模型没按 JSON 回答：$reason。它开头写的是「${head}…」，原文已缓存。"
        }
    }

    /**
     * First new slice owns the interval after yesterday's advertised close. Legacy
     * slices store a scan window, not the exact set of messages sent: don't re-send
     * a prior-day attempted interval or reconstruct its coverage from MAX(id).
     */
    private suspend fun firstSliceFrom(bizDate: String, bounds: WindowBounds): Long {
        if (!DayBoundary.isValid(bizDate)) return startOfDay(bizDate)
        val midnight = startOfDay(bizDate)
        val planned = range("MORNING", bizDate, midnight, bounds)[0]
        val priorAttemptEnd = db.briefSliceDao()
            .lastAttemptThrough(DayBoundary.shift(bizDate, -1), midnight, planned) ?: return planned
        // messagesBetween uses inclusive BETWEEN; the old endpoint already belongs
        // to that prior attempt. Never move past today's midnight here.
        return if (priorAttemptEnd >= midnight) midnight else priorAttemptEnd + 1L
    }

    /** 当天 00:00（业务日界） */
    private fun startOfDay(bizDate: String): Long = runCatching {
        java.time.LocalDate.parse(bizDate)
            .atStartOfDay(java.time.ZoneId.systemDefault())
            .toInstant().toEpochMilli()
    }.getOrDefault(clock())

    /** 最近一次成功简报（失败降级用） */
    suspend fun latestRun(window: String, bizDate: String = dateProvider()): AgentRunEntity? =
        db.agentDao().latestRun(bizDate, window)

    private fun costEstimate(tokensIn: Long, tokensOut: Long): Double =
        tokensIn / 1000.0 * 0.0005 + tokensOut / 1000.0 * 0.002

    private fun mapError(e: IOException, manual: Boolean): String {
        val msg = e.message.orEmpty()
        return when {
            msg.contains("401") || msg.contains("403") -> "API Key 无效，请到设置检查"
            msg.contains("429") -> if (manual) "请求过于频繁，请稍后再点「立即整理」"
                else "请求过于频繁，稍后自动重试"
            msg.contains("HTTP 5") -> "服务暂时不可用，已保留上一次简报"
            else -> "网络异常：${msg.take(120)}"
        }
    }

    private class MaterialScope(
        val muted: Set<String>, val ignored: Set<String>, val focus: Set<String>,
        val priority: Set<String>, val groups: Map<String, Boolean>, val ambiguous: Set<String>,
        val privacy: AiConversationPrivacy.Snapshot,
    ) {
        fun evaluate(message: WechatMessageEntity) =
            if (!privacy.allows(message) || message.peerId in ambiguous) NotificationRelevance.Kind.LOCAL_ONLY
            else NotificationRelevance.evaluate(message, group = groups[message.peerId] ?: true)
    }

    private suspend fun materialScope(): MaterialScope {
        val dao = db.messageDao()
        val conversations = dao.observeConversations().first()
        val ambiguous = dao.ambiguousNotificationPeers().toSet()
        return MaterialScope(
            muted = conversations.filter { it.muted == 1L }.mapTo(hashSetOf()) { it.peerId },
            ignored = dao.ignoredPeerIds().toSet(),
            focus = dao.focusPeers().toSet() - ambiguous,
            priority = conversations.filter { it.priority == 1L && it.peerId !in ambiguous }.mapTo(hashSetOf()) { it.peerId },
            groups = conversations.associate { it.peerId to (it.isGroup == 1L) },
            ambiguous = ambiguous,
            privacy = privacy.snapshot(),
        )
    }

    private data class AcceptedMemos(val ids: Set<Long>, val sources: List<WechatMessageEntity>)

    private suspend fun acceptedBriefMemos(
        memos: List<com.infoagent.data.db.MemoItemEntity>,
        scope: MaterialScope,
    ): AcceptedMemos {
        val sources = memos.filter { it.origin == "AI" || it.origin == "AI_CONFIRMED" }.associate { memo ->
            val linked = db.memoDao().sourcesOfMemo(memo.id).map { it.msgId }.toSet()
            // Preserve the existing proof requirement for automatically created tasks.
            memo.id to if (memo.origin == "AI_CONFIRMED") linked + listOfNotNull(memo.sourceMsgId) else linked
        }
        val ids = sources.values.flatten().distinct()
        val accepted = ids.chunked(500).flatMap { db.messageDao().byIds(it) }.filter { msg ->
            msg.peerId !in scope.muted && msg.peerId !in scope.ignored && scope.evaluate(msg).autoMemoEligible
        }.associateBy { it.id }
        val admitted = memos.filter { memo ->
            when (memo.origin) {
                "MANUAL" -> memo.sourceMsgId == null && memo.sourceConv.isNullOrBlank() &&
                    privacy.allowsMemo(scope.privacy, memo)
                "AI", "AI_CONFIRMED" -> sources[memo.id]?.let { it.isNotEmpty() && accepted.keys.containsAll(it) } == true
                else -> false
            }
        }
        return AcceptedMemos(admitted.mapTo(hashSetOf()) { it.id }, admitted.flatMap {
            sources[it.id].orEmpty().mapNotNull(accepted::get)
        })
    }

    private data class PriorDigest(val text: String = "", val sources: List<WechatMessageEntity> = emptyList())

    private suspend fun priorDigest(prev: com.infoagent.data.db.BriefSliceEntity?): PriorDigest {
        val payload = prev?.payloadJson ?: return PriorDigest()
        val points = (SafeParser.parseBrief(payload, prev.trigger) as? SafeParser.Result.Ok)
            ?.value?.let(::sanitize)?.wechatPoints?.take(20).orEmpty()
        val linked = points.flatMap { it.refs.take(8) }.distinct()
        if (linked.isEmpty()) return PriorDigest()
        // Dedup context must respect today's mute/ignore and recall, even for old stored briefs.
        val scope = materialScope()
        val eligible = db.messageDao().byIds(linked).filter {
            it.peerId !in scope.muted && it.peerId !in scope.ignored && it.recalled == 0L &&
                it.archived == 0L && scope.evaluate(it).scheduledEligible
        }.associateBy { it.id }
        // A generic brief only deduplicates by IDs; do not send old generated prose again.
        val text = eligible.keys.sorted().takeIf { it.isNotEmpty() }?.joinToString(
            prefix = "已覆盖的证据编号：", separator = "、",
        ).orEmpty()
        return PriorDigest(text, eligible.values.toList())
    }

    private suspend fun gather(
        window: String,
        bizDate: String,
        now: Long,
        config: ApiConfig,
        bounds: WindowBounds,
        rangeOverride: LongArray? = null,
        /** v4：增量片段直接给「新消息列表」（按 id 取），不再靠时间窗筛 */
        messagesOverride: List<WechatMessageEntity>? = null,
        priorDeferred: Set<Long> = emptySet(),
    ): Gathered {
        val range = rangeOverride ?: windowRange(window, bizDate, now, bounds)
        val raw = messagesOverride ?: db.messageDao().messagesBetween(range[0], range[1])
        val scope = materialScope()
        val all = raw.filterNot { it.peerId in scope.muted }
        val mutedSkipped = raw.size - all.size
        val focus = scope.focus
        val priority = scope.priority
        val allowedHere = all.filter(scope.privacy::allows)
        val permitted = allowedHere.filterNot { it.peerId in scope.ignored }
        val classifications = permitted.associate { it.id to scope.evaluate(it) }
        val selected = permitted.filter { classifications.getValue(it.id).scheduledEligible }
        // Whole-group announcements are factual points, not proof of a personal obligation.
        val prioritySourceIds = classifications.filterValues { it.autoMemoEligible }.keys
        val lines = promptLines(selected, focus, priority, prioritySourceIds, priorDeferred)
        val locallyEligible = selected.filter(Attention::canSummarize)
        val pickedIds = lines.picked.mapTo(hashSetOf()) { it.id }
        val refs = lines.picked.map {
            BriefingMessageRef(
                id = it.id,
                dedupKey = it.dedupKey,
                contentHash = DedupKeys.contentHash(it.content),
                recalled = it.recalled,
                lastTs = it.lastTs,
            )
        }
        val dailyRows = db.memoDao().list(bizDate, "DAILY")
        val tempRows = db.memoDao().list(bizDate, "TEMP").filter { it.done == 0L }
        val stageRows = db.memoDao().listKind("STAGE")
        val allowedMemos = acceptedBriefMemos(dailyRows + tempRows + stageRows, scope)
        fun allowed(m: com.infoagent.data.db.MemoItemEntity) = m.id in allowedMemos.ids
        val daily = dailyRows.filter(::allowed)
        val temp = tempRows.filter(::allowed)
        val stage = stageRows.filter(::allowed)
        val snapshots = buildString {
            append("daily:")
            daily.joinTo(this, "|") { "${it.text}${if (it.done == 1L) "[x]" else ""}" }
            append(";temp:")
            temp.joinTo(this, "|") { it.text }
            append(";stage:")
            stage.joinTo(this, "|") { it.text }
        }
        // User preferences have explicit provenance. An edited automatic fact still carries
        // the original auto sourceRefs, so do not silently elevate legacy generated prose.
        // DAO orders user-authored facts first before applying LIMIT.
        val facts = db.memoryDao().topActiveFacts(10).filter { it.sourceRefs == "user" }
        val input = BriefingInput(
            bizDate = bizDate,
            window = window,
            model = config.model,
            temperature = config.temperature,
            maxTokens = config.maxTokens,
            messages = refs,
            memoSnapshot = snapshots,
            topFacts = facts.map { it.id to it.confidence },
            focus = focus,
        )
        val noise = all.size - selected.size + selected.count { !Attention.canSummarize(it) }
        return Gathered(
            privacyRevision = scope.privacy.revision,
            wireMessages = lines.picked,
            wireMemoSources = allowedMemos.sources,
            input = input,
            sourcePeers = lines.picked.associate { it.id to it.peerName },
            sourceApps = lines.picked.associate { it.id to it.appSource },
            prioritySourceIds = lines.picked.mapNotNullTo(hashSetOf()) { it.id.takeIf(prioritySourceIds::contains) },
            wechatLines = lines.lines,
            dailyLines = daily.joinToString("\n") {
                "- ${it.text}${it.assignedTime?.let { t -> " @${clockText(t)}" } ?: ""}${if (it.done == 1L) "（已完成）" else ""}"
            },
            tempLines = temp.joinToString("\n") {
                "- ${it.text}${it.assignedTime?.let { t -> " @${clockText(t)}" } ?: ""}${if (it.origin == "AI") "（AI 自动整理）" else ""}"
            },
            stageLines = stage.joinToString("\n") {
                "- ${it.text}${it.assignedTime?.let { t -> " @${clockText(t)}" } ?: ""}${if (it.done == 1L) "（已完成）" else ""}"
            },
            factsLines = facts.joinToString("\n") { "${it.id} | ${it.confidence} | ${it.factText.orEmpty()}" },
            done = daily.count { it.done == 1L },
            dailyCount = daily.size,
            tempCount = temp.size,
            stageCount = stage.size,
            droppedNoise = noise,
            mutedSkipped = mutedSkipped,
            localOnlySkipped = all.size - allowedHere.size,
            materialCount = lines.count,
            windowStart = all.minOfOrNull { it.ts } ?: range[0],
            windowEnd = all.maxOfOrNull { it.ts } ?: range[1],
            unpickedEligible = locallyEligible.filterNot { it.id in pickedIds },
            eligibleIds = locallyEligible.mapTo(hashSetOf()) { it.id },
        )
    }

    private data class PickedLines(val lines: String, val picked: List<WechatMessageEntity>, val chars: Int) {
        val count get() = picked.size
    }

    /**
     * A1/A3：**从最新往回取**，关注会话优先；每会话最多 6 条；全局 12,000 字符上限。
     * 之前的实现按时间升序拼到上限就 break —— 保住的是最旧的一段，最新消息全丢。
     */
    private fun promptLines(
        messages: List<WechatMessageEntity>,
        focus: Set<String>,
        priority: Set<String> = emptySet(),
        priorityIds: Set<Long> = emptySet(),
        priorDeferred: Set<Long> = emptySet(),
    ): PickedLines {
        val filtered = messages.filter(Attention::canSummarize)
        val candidates = filtered.sortedWith(
            compareByDescending<WechatMessageEntity> { it.id in priorDeferred }
                .thenBy { if (it.id in priorDeferred) it.id else 0L }
                .thenByDescending { it.id in priorityIds }
                .thenByDescending { (it.flagged and 1L) != 0L }
                .thenByDescending { it.peerId in focus }
                .thenByDescending { it.peerId in priority }
                .thenBy { Attention.classify(it).ordinal }
                .thenBy { if (com.infoagent.capture.NoiseFilter.isLowPriorityPeer(it.peerName)) 1 else 0 }
                .thenByDescending { it.ts },
        )
        fun formatLine(m: WechatMessageEntity): String {
            fun safeName(name: String) = name.replace(Regex("[\\n\\r|{}]"), " ").take(96)
            val sender = safeName(m.sender.ifEmpty { m.peerName })
            val use = if (m.id in priorityIds) "有用户相关依据" else "仅供上下文"
            return "[#${m.id}] {conv=${safeName(m.peerName)}|sender=$sender|time=${clockText(m.ts)}|app=${m.appSource}|use=$use} " +
                m.content.replace("\n", " ").take(140)
        }
        val perConv = mutableMapOf<String, Int>()
        val picked = mutableListOf<WechatMessageEntity>()
        var chars = 0
        for (m in candidates) {
            val used = perConv[m.appSource + ":" + m.peerId] ?: 0
            if (used >= 6) continue
            val line = formatLine(m)
            if (chars + line.length + 1 > 12_000) continue
            perConv[m.appSource + ":" + m.peerId] = used + 1
            picked += m
            chars += line.length + 1
        }
        // 选中的是最新一批；输出时按时间升序，便于模型按时间线理解
        val text = picked.sortedBy { it.ts }.joinToString("\n", transform = ::formatLine)
        return PickedLines(text, picked, chars)
    }

    /** 去掉零宽字符/不可见字符后再判断（模型常输出 \u200B，导致 isBlank 判不出来、界面显示空会话） */
    private fun visible(s: String): String = s
        .replace("\u200B", "")
        .replace("\u200C", "")
        .replace("\u200D", "")
        .replace("\uFEFF", "")
        .trim()

    /** 预览：只算「实际会被送进 prompt 的素材」条数/字符，供 UI 展示（P1-2） */
    suspend fun previewStats(window: String): BriefStats = withContext(Dispatchers.Default) {
        val biz = dateProvider()
        val range = windowRange(window, biz, clock(), boundsProvider())
        val scope = materialScope()
        val all = db.messageDao().messagesBetween(range[0], range[1])
            .filterNot { it.peerId in scope.muted || it.peerId in scope.ignored }
        val selected = all.filter { scope.evaluate(it).scheduledEligible }
        val priorityIds = selected.filter { scope.evaluate(it).autoMemoEligible }.mapTo(hashSetOf()) { it.id }
        val picked = promptLines(selected, scope.focus, scope.priority, priorityIds)
        BriefStats(
            materialCount = picked.count,
            windowStart = range[0],
            windowEnd = range[1],
            estInputTokens = picked.chars * 2 / 3,
            droppedNoise = all.size - selected.size + selected.count { !Attention.canSummarize(it) },
        )
    }

    /** 对外：UI 加载历史/缓存简报时也要过同一套清洗 */
    fun sanitizeBrief(brief: Brief): Brief = sanitize(brief)

    /** 产出后置清洗：丢掉「要点==会话名」「会话为空」「过短」「复述会话名」「含 null 字面量」的垃圾要点 */
    private fun sanitize(brief: Brief): Brief {
        val points = brief.wechatPoints.mapNotNull { p ->
            val pt = visible(p.point).replace("（null）", "").replace("(null)", "").trim()
            val conv = visible(p.conv).ifEmpty { "未标注会话" }
            when {
                pt.length < 4 -> null
                pt == conv || pt.startsWith(conv) -> null
                pt.contains("null", ignoreCase = true) -> null
                else -> p.copy(conv = conv, point = pt)
            }
        }
        return if (points.size == brief.wechatPoints.size) brief
        else brief.copy(
            wechatPoints = points,
            warnings = brief.warnings + "已过滤 ${brief.wechatPoints.size - points.size} 条重复/垃圾要点",
        )
    }

    private fun clockText(ts: Long): String =
        java.time.Instant.ofEpochMilli(ts)
            .atZone(java.time.ZoneId.systemDefault())
            .toLocalTime()
            .toString()
            .take(5)

    /** 简报窗口边界（分钟）：与设置里的三段时点一致，避免"定时改了、统计窗口没改" */
    data class WindowBounds(
        val morningEnd: Int = 10 * 60,
        val afternoonEnd: Int = 13 * 60 + 30,
        val eveningEnd: Int = 22 * 60,
    )

    /** §8.3 窗口定义（左闭右开）：上午=昨晚收盘~今天上午点；下午=上午点~下午点；晚间=下午点~晚间点 */
    fun windowRange(
        window: String,
        bizDate: String,
        now: Long,
        bounds: WindowBounds = WindowBounds(),
    ): LongArray = range(window, bizDate, now, bounds)

    companion object {
        /** 一次增量最多读多少条新消息（超出部分留给下一条片段，避免超长 prompt） */
        const val SLICE_MESSAGE_LIMIT = 800

        /** 与实例无关的窗口计算，供 UI 在"还没生成"时展示区间与条数 */
        fun range(
            window: String,
            bizDate: String,
            now: Long,
            bounds: WindowBounds = WindowBounds(),
            zone: java.time.ZoneId = DayBoundary.zone,
        ): LongArray {
            val date = java.time.LocalDate.parse(bizDate)
            val startOfToday = date.atStartOfDay(zone).toInstant().toEpochMilli()
            val startOfTomorrow = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            fun at(minutes: Int, localDate: java.time.LocalDate = date): Long =
                localDate.atTime(java.time.LocalTime.MIDNIGHT.plusMinutes(minutes.toLong()))
                    .atZone(zone).toInstant().toEpochMilli()
            return when (window) {
                "MORNING" -> longArrayOf(at(bounds.eveningEnd, date.minusDays(1)), at(bounds.morningEnd))
                "AFTERNOON" -> longArrayOf(at(bounds.morningEnd), at(bounds.afternoonEnd))
                "EVENING" -> longArrayOf(at(bounds.afternoonEnd), at(bounds.eveningEnd))
                else -> longArrayOf(startOfToday, minOf(now, startOfTomorrow))
            }
        }
    }
}
