package com.infoagent.ui.agent

import android.app.Application
import androidx.room.withTransaction
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.infoagent.agent.BriefRun
import com.infoagent.agent.BriefingPipeline
import com.infoagent.agent.OpenAiCompatibleClient
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.settings.SettingsRepository
import com.infoagent.data.util.AgentLockGuard
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class AgentSettingsDraft(
    val baseUrl: String = "",
    val endpoint: String = "/chat/completions",
    val model: String = "",
    val temperature: Double = 0.3,
    val maxTokens: Int = 2048,
    val apiKeyPresent: Boolean = false,
)

data class UsageUi(
    val manualRemaining: Long = 0,
    val briefRemaining: Long = 0,
    val todayCost: Double = 0.0,
)

/** 每个栏目的窗口信息：区间 + 素材条数，保证切换真的有区别 */
data class WindowInfoUi(
    val window: String,
    val start: Long,
    val end: Long,
    val messageCount: Int,
    val hasBrief: Boolean,
)

/** v3 时间轴：当前选中日期 + 该日片段 + 展开/生成状态 */
class AgentViewModel internal constructor(
    app: Application,
    private val db: InfoAgentDatabase,
    briefClient: com.infoagent.agent.AgentClient,
    configProvider: suspend () -> com.infoagent.agent.ApiConfig?,
) : AndroidViewModel(app) {
    constructor(app: Application) : this(
        app, InfoAgentDatabase.get(app), OpenAiCompatibleClient(), { SettingsRepository(app).config(com.infoagent.data.settings.ModelTask.BRIEF) },
    )

    private val followupBudget = com.infoagent.agent.BudgetGuard(db.agentDao())
    internal val followup = BriefFollowup(
        configured = configProvider,
        load = db.briefSliceDao()::byId,
        summaryOf = { TimelineSummary.of(briefOf(it)) },
        client = OpenAiCompatibleClient.forScheduledRequests {},
        canSpend = { followupBudget.canSpend(com.infoagent.agent.BudgetGuard.USE_FOLLOWUP) },
        record = { input, output -> followupBudget.record(com.infoagent.agent.BudgetGuard.USE_FOLLOWUP, input, output) },
        generation = { com.infoagent.data.db.StoredContentEpoch.current(db) },
        requestScope = { run -> com.infoagent.data.db.StoredContentEpoch.scoped(db, run) },
        history = com.infoagent.data.db.BriefFollowupHistory(db),
        privacy = com.infoagent.data.db.AiConversationPrivacy(db),
    )

    private val suggestionMemos = BriefSuggestionMemo(db)
    internal fun suggestionLinks(slice: com.infoagent.data.db.BriefSliceEntity) = suggestionMemos.observe(slice)
    internal suspend fun prepareSuggestionMemo(id: Long, payload: String, index: Int, createdAt: Long) =
        suggestionMemos.prepare(id, payload, index, createdAt)
    internal suspend fun saveSuggestionMemo(draft: BriefSuggestionDraft, text: String) = suggestionMemos.save(draft, text)

    private val briefMemos = com.infoagent.data.repo.MemoRepository(db)
    internal fun openBriefMemos(date: String) = kotlinx.coroutines.flow.combine(
        db.memoDao().observe(date, "DAILY"),
        db.memoDao().observe(date, "TEMP"),
    ) { daily, temporary -> (daily + temporary).filter { it.done == 0L } }

    internal suspend fun completeBriefMemo(id: Long, date: String, createdAt: Long): Boolean {
        if (date != com.infoagent.data.util.DayBoundary.today()) return false
        if (!briefMemos.completeFromBrief(id, date, createdAt)) return false
        // The memo is already complete. Sync can only remove its obsolete alarm.
        com.infoagent.remind.ReminderScheduler.sync(getApplication(), id)
        return true
    }

    private val settings = SettingsRepository(app)
    private val pipeline = BriefingPipeline(
        db,
        briefClient,
        configProvider,
        boundsProvider = { bounds() },
    )
    private val _selectedDate = MutableStateFlow(com.infoagent.data.util.DayBoundary.today())
    val selectedDate: StateFlow<String> = _selectedDate.asStateFlow()

    /** 要点跳回原话：null=不显示详情页 */
    private val _refFocus = MutableStateFlow<com.infoagent.data.repo.RefFocus?>(null)
    val refFocus: StateFlow<com.infoagent.data.repo.RefFocus?> = _refFocus.asStateFlow()

    /** 正在加载占位（避免点了没反应） */
    private val RefFocusLoading = com.infoagent.data.repo.RefFocus(
        title = "",
        rows = emptyList(),
        focusedCount = 0,
        note = "正在找原文…",
    )

    /** 当前日期的片段（按 seq 升序，随 DB 变化自动刷新） */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val slices: StateFlow<List<com.infoagent.data.db.BriefSliceEntity>> =
        _selectedDate.flatMapLatest { db.briefSliceDao().observeByDay(it) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** 简报可视化用的真实数据（小时曲线/会话热度/完成率），换成别的日期要重新取 */
    private val metricsRepo = com.infoagent.data.repo.BriefMetricsRepository(db)
    private val _metrics = MutableStateFlow<com.infoagent.data.repo.DayMetrics?>(null)
    val metrics: StateFlow<com.infoagent.data.repo.DayMetrics?> = _metrics.asStateFlow()

    /** 数据新鲜度：简报为什么没跟上最新消息，直接给结论 */
    private val freshnessRepo = com.infoagent.data.repo.FreshnessRepository(db, app)
    private val _freshness = MutableStateFlow<com.infoagent.data.repo.Freshness?>(null)
    val freshness: StateFlow<com.infoagent.data.repo.Freshness?> = _freshness.asStateFlow()

    fun loadFreshness() {
        viewModelScope.launch {
            val date = _selectedDate.value
            val result = runCatching { freshnessRepo.load(date) }.getOrNull()
            if (_selectedDate.value == date) _freshness.value = result
        }
    }

    fun loadMetrics(date: String = _selectedDate.value) {
        viewModelScope.launch {
            val result = runCatching { metricsRepo.dayMetrics(date) }.getOrNull()
            if (_selectedDate.value == date) _metrics.value = result
        }
    }

    private val _generating = MutableStateFlow(false)
    val generating: StateFlow<Boolean> = _generating.asStateFlow()

    private val _sliceError = MutableStateFlow<String?>(null)
    val sliceError: StateFlow<String?> = _sliceError.asStateFlow()

    fun dismissSliceError() { _sliceError.value = null }

    fun setDate(date: String) {
        if (!com.infoagent.data.util.DayBoundary.isValid(date) || _selectedDate.value == date) return
        _selectedDate.value = date
        _sliceError.value = null
        _metrics.value = null
        loadMetrics(date)
        loadFreshness()
    }

    fun shiftDate(days: Long) {
        val d = java.time.LocalDate.parse(_selectedDate.value).plusDays(days).toString()
        setDate(d)
    }

    /** 立即补一份（增量：从上一条 OK 的 to_ts 到现在） */
    fun appendSlice() {
        if (_generating.value) return
        _generating.value = true
        _sliceError.value = null
        viewModelScope.launch {
            try {
                // 手动是显式动作：force=true 才能绕过「5 分钟防抖」，否则刚补过再点会毫无反应
                val owner = "manual-" + java.util.UUID.randomUUID()
                val result = AgentLockGuard.withLock(db, owner, AgentLockGuard.BRIEF) {
                    pipeline.generateSlice("MANUAL", force = true)
                }
                if (result == null) {
                    _sliceError.value = "正在生成中，稍后再试"
                    return@launch
                }
                if (result.state != "OK") {
                    _sliceError.value = result.error ?: "生成失败"
                }
                // 生成的是今天：确保视图切到今天，新片段才会出现在列表里
                val today = com.infoagent.data.util.DayBoundary.today()
                if (_selectedDate.value != today && result.state == "OK") _selectedDate.value = today
                refreshUsage()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _sliceError.value = "生成失败：${e.message?.take(120)}"
            } finally {
                _generating.value = false
                loadMetrics()
                loadFreshness()
            }
        }
    }

    /**
     * 要点 → 原话：加载被引用的消息 + 同会话上下文。
     *
     * 为什么要带上下文：只有一句「报价单已发你」看不出所以然，
     * 前面那句「预算 8 万能不能做」才是判断依据——用户点进来看的是「凭什么这么说」。
     */
    private var refJob: kotlinx.coroutines.Job? = null

    fun openRefs(ids: List<Long>) {
        if (ids.isEmpty()) return
        refJob?.cancel()
        _refFocus.value = RefFocusLoading
        refJob = viewModelScope.launch {
            _refFocus.value = try {
                com.infoagent.data.repo.RefFocusBuilder.load(db.messageDao(), ids)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                RefFocusLoading.copy(note = "读取原消息失败，请返回重试")
            }
        }
    }

    fun closeRefs() {
        refJob?.cancel()
        _refFocus.value = null
    }

    /** 失败片段重试：沿用原 from/to 原地更新（P0-1），不新增片段 */
    fun retrySlice(id: Long) {
        if (_generating.value) return
        _generating.value = true
        _sliceError.value = null
        viewModelScope.launch {
            try {
                val owner = "retry-" + java.util.UUID.randomUUID()
                val result = AgentLockGuard.withLock(db, owner, AgentLockGuard.BRIEF) {
                    pipeline.retrySlice(id)
                }
                if (result == null) {
                    _sliceError.value = "正在生成中，稍后再试"
                    return@launch
                }
                if (result.state != "OK") _sliceError.value = result.error ?: "重试失败"
                refreshUsage()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                _sliceError.value = "重试失败，稍后再试"
            } finally {
                _generating.value = false
                loadMetrics()
                loadFreshness()
            }
        }
    }

    fun markRead(id: Long) {
        viewModelScope.launch {
            runCatching { db.briefSliceDao().markRead(id, System.currentTimeMillis()) }
        }
    }

    /** 解析片段 payload（历史脏数据同样过一遍清洗）；按 id+内容缓存，避免每次重组重解析 */
    private val briefCache = object : LinkedHashMap<String, com.infoagent.agent.model.Brief?>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, com.infoagent.agent.model.Brief?>?) = size > 16
    }

    fun briefOf(slice: com.infoagent.data.db.BriefSliceEntity): com.infoagent.agent.model.Brief? {
        val json = slice.payloadJson ?: return null
        val key = "${slice.id}:${slice.state}:${com.infoagent.data.util.DedupKeys.contentHash(json)}"
        synchronized(briefCache) {
            if (briefCache.containsKey(key)) return briefCache[key]
        }
        val parsed = (com.infoagent.agent.SafeParser.parseBrief(json, slice.trigger)
            as? com.infoagent.agent.SafeParser.Result.Ok)?.value?.let { pipeline.sanitizeBrief(it) }
        synchronized(briefCache) { briefCache[key] = parsed }
        return parsed
    }

    /**
     * 折叠行的一句话摘要。briefOf 会解析 JSON（1.6.2 已把它挪到 Default 线程并缓存），
     * 所以**调用方必须在后台线程**调这个函数，别在组合里直接绑。
     */
    fun sliceSummary(slice: com.infoagent.data.db.BriefSliceEntity): String =
        TimelineSummary.of(briefOf(slice)).ifBlank { TimelineSummary.fallback(slice) }
    private fun bounds(): com.infoagent.agent.BriefingPipeline.WindowBounds {
        val slots = com.infoagent.remind.BriefingPrefs.slots(getApplication())
        return com.infoagent.agent.BriefingPipeline.WindowBounds(
            morningEnd = slots.first { it.window == "MORNING" }.let { it.hour * 60 + it.minute },
            afternoonEnd = slots.first { it.window == "AFTERNOON" }.let { it.hour * 60 + it.minute },
            eveningEnd = slots.first { it.window == "EVENING" }.let { it.hour * 60 + it.minute },
        )
    }

    private val _window = MutableStateFlow("MANUAL")
    val window: StateFlow<String> = _window.asStateFlow()

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    private val _streaming = MutableStateFlow("")
    val streaming: StateFlow<String> = _streaming.asStateFlow()

    private val _run = MutableStateFlow<BriefRun?>(null)
    val run: StateFlow<BriefRun?> = _run.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    private val _draft = MutableStateFlow(AgentSettingsDraft())
    val draft: StateFlow<AgentSettingsDraft> = _draft.asStateFlow()

    private val _toast = MutableStateFlow<String?>(null)
    val toast: StateFlow<String?> = _toast.asStateFlow()

    private val _generatedAt = MutableStateFlow<Long?>(null)
    val generatedAt: StateFlow<Long?> = _generatedAt.asStateFlow()

    /** 当前栏目对应的窗口（区间/条数/是否已有简报），切换栏目时刷新 */
    private val _windowInfo = MutableStateFlow<WindowInfoUi?>(null)
    val windowInfo: StateFlow<WindowInfoUi?> = _windowInfo.asStateFlow()

    /** 记忆事实（FR-08）：ACTIVE 优先，按置信度排序 */
    val facts: StateFlow<List<com.infoagent.data.db.MemoryFactEntity>> =
        db.memoryDao().observeFacts()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _memoryMessage = MutableStateFlow<String?>(null)
    val memoryMessage: StateFlow<String?> = _memoryMessage.asStateFlow()

    fun rememberPreference(text: String) {
        val value = text.trim()
        if (value.isEmpty() || value.length > 160) return
        viewModelScope.launch {
            val now = System.currentTimeMillis()
            try {
                db.withTransaction {
                    val dao = db.memoryDao()
                    val subject = "user:" + com.infoagent.data.util.DedupKeys.contentHash(value)
                    if (dao.activeBySubject(subject) == null) {
                        dao.insertFact(com.infoagent.data.db.MemoryFactEntity(
                            category = "PREFERENCE", subject = subject, factText = value,
                            confidence = 100, evidenceCount = 1, sourceRefs = "user",
                            status = "ACTIVE", lastSeen = now, validFrom = now, createdAt = now, updatedAt = now,
                        ))
                    }
                }
                _memoryMessage.value = "已记住，可随时编辑或停用"
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                _memoryMessage.value = "保存失败，请重试"
            }
        }
    }

    fun dismissFact(id: Long) {
        viewModelScope.launch {
            db.memoryDao().dismissFact(id, System.currentTimeMillis())
            _memoryMessage.value = "已停用该记忆"
        }
    }

    fun deleteFact(id: Long) {
        viewModelScope.launch {
            try {
                val deleted = com.infoagent.data.repo.MemoryForgetStore(db).forget(id)
                _memoryMessage.value = if (deleted) "已永久删除这条记忆" else "这条记忆已不存在"
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                _memoryMessage.value = "删除失败，记忆未被删除，请重试"
            }
        }
    }

    fun editFact(id: Long, text: String) {
        viewModelScope.launch {
            _memoryMessage.value = if (db.memoryDao().editFact(id, text, System.currentTimeMillis())) {
                "已更新记忆，旧版本仍可查看"
            } else {
                "请检查内容，或刷新后重新选择有效记忆"
            }
        }
    }

    internal suspend fun recommendationReceipts(sliceId: Long, payload: String, createdAt: Long): Map<Int, String>? =
        try {
            com.infoagent.data.repo.BriefVoteStore.receipts(db, sliceId, payload, createdAt)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            // Unknown vote state is not equivalent to a successful read with no vote.
            null
        }

    internal suspend fun voteRecommendation(sliceId: Long, payload: String, createdAt: Long, index: Int, up: Boolean): String = try {
        val result = com.infoagent.data.repo.BriefVoteStore.record(
            db, sliceId, payload, createdAt, index, up, com.infoagent.data.util.DayBoundary.today(),
        )
        result
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (_: Exception) {
        "反馈未保存，可以重试"
    }

    fun clearMemoryMessage() {
        _memoryMessage.value = null
    }

    private val _usage = MutableStateFlow(UsageUi())
    val usage: StateFlow<UsageUi> = _usage.asStateFlow()

    fun refreshUsage() = viewModelScope.launch {
        runCatching {
            val guard = com.infoagent.agent.BudgetGuard(
                db.agentDao(),
                { com.infoagent.data.util.DayBoundary.today() },
            )
            _usage.value = UsageUi(
                manualRemaining = guard.remaining(com.infoagent.agent.BudgetGuard.USE_MANUAL, manual = true),
                briefRemaining = guard.remaining(com.infoagent.agent.BudgetGuard.USE_BRIEF),
                todayCost = guard.dailyCost(),
            )
        }
    }

    init {
        viewModelScope.launch {
            val snap = settings.snapshot()
            _draft.value = AgentSettingsDraft(
                baseUrl = snap.baseUrl,
                endpoint = snap.endpoint,
                model = snap.model,
                temperature = snap.temperature,
                maxTokens = snap.maxTokens,
                apiKeyPresent = snap.apiKeyPresent,
            )
            // C1：按「当前时间所属栏目」加载，而不是随便取一份最新简报
            val nowMin = java.time.LocalTime.now().let { it.hour * 60 + it.minute }
            // P2-1：时间轴页面不再需要旧「上午/下午/晚间」窗口预扫描；
            // 这里只刷新用量/指标/新鲜度，避免每次进页面都全窗口读消息。
            refreshUsage()
            loadMetrics()
            loadFreshness()
        }
    }

    fun selectWindow(window: String) {
        if (_window.value == window) return
        _window.value = window
        _run.value = null
        _error.value = null
        loadWindow(window)
    }

    /** 切换栏目时真正换内容：该窗口的区间、素材条数、以及该窗口今天的简报（若有） */
    private fun loadWindow(window: String, markCached: Boolean = true) = viewModelScope.launch {
        runCatching {
            val today = com.infoagent.data.util.DayBoundary.today()
            val now = System.currentTimeMillis()
            val range = com.infoagent.agent.BriefingPipeline.range(window, today, now, bounds())
            val count = db.messageDao().countBetween(range[0], range[1])
            // P1-2：素材条数/token 估算用管线实际会送进 prompt 的结果，不再用「窗口全部消息 × 40」
            val preview = runCatching { pipeline.previewStats(window) }.getOrNull()
            val existing = if (window == "MANUAL") {
                db.agentDao().latestBriefAnyWindow(today)
            } else {
                db.agentDao().latestRun(today, window)
            }
            val parsed = existing?.briefJson?.let { json ->
                (com.infoagent.agent.SafeParser.parseBrief(json, window)
                    as? com.infoagent.agent.SafeParser.Result.Ok)?.value?.let { pipeline.sanitizeBrief(it) }
            }
            _run.value = if (parsed != null && existing != null) {
                com.infoagent.agent.BriefRun(
                    brief = parsed,
                    runId = existing.id,
                    fromCache = markCached,
                    stats = preview?.copy(tokensIn = existing.tokensUsed ?: 0L)
                        ?: com.infoagent.agent.BriefStats(
                            windowStart = range[0],
                            windowEnd = range[1],
                            tokensIn = existing.tokensUsed ?: 0L,
                        ),
                )
            } else {
                null
            }
            _generatedAt.value = existing?.createdAt
            _windowInfo.value = WindowInfoUi(window, range[0], range[1], count, parsed != null)
        }
    }

    fun generate(force: Boolean = false) {
        if (_running.value) return
        generateJob = viewModelScope.launch {
            _running.value = true
            _streaming.value = ""
            _error.value = null
            try {
                // C2：不再边生成边刷原始 JSON（界面不显示、还 O(n²) 拼接）；只在完成后渲染
                val result = pipeline.generate(_window.value, manual = true, force = force)
                _run.value = result
                _error.value = result.error
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e // N3：用户主动停止不是失败
            } catch (e: Exception) {
                // C3：任何异常都要解除按钮禁用状态
                _error.value = "生成失败：${e.message?.take(120)}"
                _streaming.value = ""
            } finally {
                _generatedAt.value = System.currentTimeMillis()
                _running.value = false
                refreshUsage()
                // 生成后刷新该窗口的条数/是否有简报；markCached=false —— 刚生成的结果不能标成"缓存结果"
                loadWindow(_window.value, markCached = false)
            }
        }
    }

    private var generateJob: kotlinx.coroutines.Job? = null

    fun cancel() {
        generateJob?.cancel()
        _running.value = false
        _streaming.value = ""
    }

    fun updateDraft(
        baseUrl: String? = null,
        model: String? = null,
        endpoint: String? = null,
        temperature: Double? = null,
        maxTokens: Int? = null,
    ) {
        _draft.value = _draft.value.copy(
            baseUrl = baseUrl ?: _draft.value.baseUrl,
            model = model ?: _draft.value.model,
            endpoint = endpoint ?: _draft.value.endpoint,
            temperature = temperature ?: _draft.value.temperature,
            maxTokens = maxTokens ?: _draft.value.maxTokens,
        )
    }

    fun saveSettings(apiKey: String) {
        viewModelScope.launch {
            val d = _draft.value
            val err = settings.saveApi(d.baseUrl, d.endpoint, d.model, d.temperature, d.maxTokens, apiKey)
            _toast.value = err ?: "已保存"
            if (err == null) {
                _draft.value = _draft.value.copy(apiKeyPresent = settings.snapshot().apiKeyPresent)
            }
        }
    }

    fun clearToast() {
        _toast.value = null
    }
    /** 用户说「这条过期了」：只标记失效，不删历史（DB v6 起） */
    fun expireFact(id: Long) = viewModelScope.launch {
        db.memoryDao().supersede(id, System.currentTimeMillis())
    }

    /** 标错了可以恢复 */
    fun restoreFact(id: Long) = viewModelScope.launch {
        db.memoryDao().restore(id, System.currentTimeMillis())
    }

    /** 👍/👎：直接用记忆模块自己的规则调置信度，别在 UI 里另写一套公式 */
    fun feedbackFact(id: Long, up: Boolean) = viewModelScope.launch {
        db.withTransaction {
            val dao = db.memoryDao()
            val fact = dao.factById(id) ?: return@withTransaction
            val now = System.currentTimeMillis()
            val next = fact.feedbackSum + if (up) 2 else -5
            val days = fact.lastSeen?.let { ((now - it) / 86_400_000L).toDouble() } ?: 0.0
            dao.updateConfidence(
                id,
                com.infoagent.agent.MemoryMath.confidence(fact.evidenceCount.toInt(), next.toInt(), days).toLong(),
                next,
                fact.status,
                now,
            )
        }
    }

}
