package com.infoagent.ui.messages

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.withTransaction
import com.infoagent.capture.ImportParser
import com.infoagent.capture.NotificationAccess
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.repo.MemoRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import com.infoagent.data.db.WechatMessageEntity
import com.infoagent.data.db.MessageDao
import com.infoagent.data.repo.MessageRepository
import com.infoagent.data.util.DayBoundary
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ConversationUi(
    val peerId: String,
    val name: String,
    val isGroup: Boolean,
    val lastTs: Long,
    val count: Int = 0,
    /** 最后一条消息的预览（会话列表第二行） */
    val preview: String = "",
    /** 置顶：列表最上方单独一段，不参与「今天/昨天/更早」分组 */
    val pinned: Boolean = false,
    val appSource: String = "",
    val origin: String = "",
    val latestId: Long = 0,
    val hasSharedName: Boolean = false,
) {
    val rowKey: String get() = if (latestId == 0L) peerId else "$peerId@$appSource@$origin"
}

/**
 * 一条搜索命中 + 前后各一条上下文。
 *
 * 只显示命中那一句时，根本判断不出「当时在聊什么」——这三行才够看懂。
 */
data class SearchHit(
    val hit: WechatMessageEntity,
    val before: WechatMessageEntity? = null,
    val after: WechatMessageEntity? = null,
)

data class CaptureUiState(
    val permission: Boolean = false,
    /** 真实绑定状态（不是历史 connected_at） */
    val serviceBound: Boolean = false,
    val connectedAt: Long = 0L,
    val lastIngestAt: Long = 0L,
    val lastOutcome: String = "",
    val todayCount: Long = 0L,
    val rebinding: Boolean = false,
    /** 前台保活是否在跑（常驻通知） */
    val keepAlive: Boolean = false,
    /** 上一次动作的结果，直接给用户看（不美化） */
    val message: String? = null,
    val checked: Boolean = false,
)

internal sealed interface ConversationListSnapshot {
    data object Loading : ConversationListSnapshot
    data object Unavailable : ConversationListSnapshot
    data class Ready(val rows: List<ConversationUi>) : ConversationListSnapshot
}

class MessagesViewModel internal constructor(
    app: Application,
    private val db: InfoAgentDatabase,
    beforeConversationRead: suspend () -> Unit,
) : AndroidViewModel(app) {
    constructor(app: Application) : this(app, InfoAgentDatabase.get(app), {})

    private val repo = MessageRepository(db)

    val aiMessageMemos = db.memoDao().observeOpenAiMessageMemos(8)

    internal suspend fun aiProcessingHistory(): List<AiProcessingRecord> =
        com.infoagent.agent.AutoMemoPipeline.deadBatchesOf(db).map {
            AiProcessingRecord(it.jobId, it.updatedAt, it.attempts)
        }

    suspend fun aiMemoOriginals(memoId: Long): List<WechatMessageEntity> =
        db.memoDao().sourcesOfMemo(memoId).map { it.msgId }.let { ids ->
            if (ids.isEmpty()) emptyList() else db.messageDao().byIds(ids).sortedWith(compareBy({ it.ts }, { it.id }))
        }

    private val _capture = kotlinx.coroutines.flow.MutableStateFlow(CaptureUiState())
    val capture: kotlinx.coroutines.flow.StateFlow<CaptureUiState> = _capture

    fun refreshCaptureState() = viewModelScope.launch {
        val ctx = getApplication<Application>()
        val prefs = com.infoagent.capture.NotifyCaptureService.state(ctx)
        val startOfDay = com.infoagent.data.util.DayBoundary.dayRange(
            com.infoagent.data.util.DayBoundary.today(),
        )[0]
        val current = _capture.value
        _capture.value = CaptureUiState(
            permission = NotificationAccess.isGranted(ctx),
            serviceBound = com.infoagent.capture.NotifyCaptureService.isConnected,
            connectedAt = prefs.getLong(com.infoagent.capture.NotifyCaptureService.KEY_CONNECTED_AT, 0L),
            lastIngestAt = prefs.getLong(com.infoagent.capture.NotifyCaptureService.KEY_LAST_INGEST_AT, 0L),
            lastOutcome = prefs.getString(com.infoagent.capture.NotifyCaptureService.KEY_LAST_OUTCOME, "").orEmpty(),
            todayCount = db.messageDao().countSince(startOfDay),
            keepAlive = com.infoagent.capture.CaptureKeepAliveService.isRunning(ctx),
            message = current.message,
            rebinding = current.rebinding,
            checked = true,
        )
    }

    /**
     * 一键启动后台采集：真正把监听绑上 + 起前台保活，并把结果如实回报。
     *
     * 这是用户真正想要的按钮——不是「请求重绑一下」，而是「点了之后消息真的开始进」。
     */
    fun startBackgroundCapture() = viewModelScope.launch {
        val ctx = getApplication<Application>()
        _capture.update { it.copy(rebinding = true, message = null) }
        val outcome = runCatching {
            com.infoagent.capture.CaptureBootstrap.ensureConnected(ctx, keepAlive = true)
        }.getOrElse { com.infoagent.capture.CaptureBootstrap.Outcome.StillDown("启动失败：${it.message?.take(80)}") }
        val text = when (outcome) {
            com.infoagent.capture.CaptureBootstrap.Outcome.NeedPermission ->
                "还没开通知使用权：点「通知使用权设置」把我们勾上，回来再点这个按钮"
            com.infoagent.capture.CaptureBootstrap.Outcome.AlreadyConnected -> "监听本来就在线，保活已开启"
            com.infoagent.capture.CaptureBootstrap.Outcome.Connected -> "已连上并开启保活：之后微信/QQ 通知会静默入库"
            is com.infoagent.capture.CaptureBootstrap.Outcome.StillDown -> outcome.hint
        }
        _capture.update { it.copy(rebinding = false, message = text) }
        refreshCaptureState()
    }

    /** 停止保活（监听本身会继续由系统绑定，只是不再常驻保进程） */
    fun stopBackgroundCapture() = viewModelScope.launch {
        val ctx = getApplication<Application>()
        com.infoagent.capture.CaptureKeepAliveService.stop(ctx)
        _capture.update { it.copy(message = "已停止保活：系统仍可能在省电时冻结进程") }
        refreshCaptureState()
    }

    /**
     * 只靠 App 自己恢复：先 requestRebind，等 1.2s；还没连上再请求一次；最后刷新真实状态。
     * 不需要 adb，也不需要用户去系统设置里来回切（设置页只是兜底）。
     */
    fun rebindCapture() = viewModelScope.launch {
        val ctx = getApplication<Application>()
        if (!NotificationAccess.isGranted(ctx)) {
            refreshCaptureState()
            return@launch
        }
        _capture.update { it.copy(rebinding = true) }
        com.infoagent.capture.NotifyCaptureService.requestRebind(ctx)
        kotlinx.coroutines.delay(1_200)
        if (!com.infoagent.capture.NotifyCaptureService.isConnected) {
            com.infoagent.capture.NotifyCaptureService.requestRebind(ctx)
            kotlinx.coroutines.delay(1_500)
        }
        refreshCaptureState()
        _capture.update { it.copy(rebinding = false) }
    }

    /** 进消息页时若发现没绑上，自动尝试一次（用户什么都不用点） */
    fun ensureCaptureBound() = viewModelScope.launch {
        val ctx = getApplication<Application>()
        refreshCaptureState()
        if (NotificationAccess.isGranted(ctx) && !com.infoagent.capture.NotifyCaptureService.isConnected) {
            _capture.update { it.copy(rebinding = true) }
            try {
                kotlinx.coroutines.delay(400)
                com.infoagent.capture.NotifyCaptureService.requestRebind(ctx)
                kotlinx.coroutines.delay(1_500)
            } finally {
                _capture.update { it.copy(rebinding = false) }
                refreshCaptureState()
            }
        }
    }

    private val _convPoints = kotlinx.coroutines.flow.MutableStateFlow<Map<String, String>>(emptyMap())
    val convPoints: kotlinx.coroutines.flow.StateFlow<Map<String, String>> = _convPoints

    /** 会话级「今日要点」：取当日最新一份简报，按会话映射 */
    fun refreshBriefPoints() = viewModelScope.launch {
        runCatching {
            val run = db.agentDao().latestBriefAnyWindow(com.infoagent.data.util.DayBoundary.today())
                ?: return@launch
            val json = run.briefJson ?: return@launch
            val brief = (com.infoagent.agent.SafeParser.parseBrief(json) as? com.infoagent.agent.SafeParser.Result.Ok)?.value
                ?: return@launch
            _convPoints.value = brief.wechatPoints.associate { it.conv to it.point }
        }
    }

    private fun conversations(): Flow<List<ConversationUi>> = combine(
        db.messageDao().observeConversations(),
        db.messageDao().observeHistoryPreviews(),
    ) { list, previews ->
        val legacy = list.associateBy { it.peerId }
        val counts = previews.groupingBy { it.peerId }.eachCount()
        previews.map { row ->
            val prefs = legacy[row.peerId]
            val shared = (counts[row.peerId] ?: 0) > 1
            val displayName = row.peerName.ifBlank { prefs?.name.orEmpty().ifBlank { row.peerId } }
            val isGroup = !shared && prefs?.isGroup == 1L
            ConversationUi(row.peerId, displayName, isGroup, row.ts, row.count,
                ConversationGrouping.previewOf(row.msgType, row.direction,
                    row.sender.takeUnless { it.trim() == displayName.trim() },
                    row.content, isGroup),
                pinned = prefs?.pinned == 1L, appSource = row.appSource, origin = row.origin,
                latestId = row.latestId, hasSharedName = shared)
        }
    }

    private val conversationReadEpoch = MutableStateFlow(0L)

    // Kept by this ViewModel, not restarted with an empty list on each new composition.
    // Retain only the most recent real publication for this database until the next Room result.
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    internal val conversationSnapshot: StateFlow<ConversationListSnapshot> = conversationReadEpoch
        .flatMapLatest {
            conversations()
                .onStart { beforeConversationRead() }
                .map<List<ConversationUi>, ConversationListSnapshot> { ConversationListSnapshot.Ready(it) }
                .catch { e ->
                    if (e is CancellationException) throw e
                    emit(ConversationListSnapshot.Unavailable)
                }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ConversationListSnapshot.Loading)

    internal fun retryConversationRead() {
        conversationReadEpoch.update { it + 1 }
    }

    private val pageSizes = kotlinx.coroutines.flow.MutableStateFlow<Map<String, Int>>(emptyMap())

    /** C11：消息流分页——首次 300 条，点「加载更早」每次 +300（上限 3000） */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val _focusPeers = kotlinx.coroutines.flow.MutableStateFlow<Set<String>>(emptySet())
    val focusPeers: kotlinx.coroutines.flow.StateFlow<Set<String>> = _focusPeers

    init {
        viewModelScope.launch {
            _focusPeers.value = runCatching { db.messageDao().focusPeers().toSet() }.getOrDefault(emptySet())
        }
    }

    private val preferenceGuard = com.infoagent.data.repo.LegacyConversationPreferenceGuard(db)

    fun setGroup(peerId: String, app: String, origin: String, group: Boolean) = viewModelScope.launch {
        preferenceGuard.update(peerId, app, origin) {
            it.setConversationGroup(peerId, if (group) 1L else 0L)
        }
    }

    fun toggleFocus(peerId: String, app: String, origin: String) = viewModelScope.launch {
        val focused = preferenceGuard.update(peerId, app, origin) { dao ->
            if (peerId in dao.focusPeers()) {
                dao.clearFocus(peerId)
                false
            } else {
                dao.insertWatchRule(com.infoagent.data.db.WatchRuleEntity(
                    ruleType = "PEER", value = peerId, action = "FOCUS", createdAt = System.currentTimeMillis(),
                ))
                true
            }
        } ?: return@launch
        _focusPeers.update { if (focused) it + peerId else it - peerId }
    }

    fun messages(peerId: String, appSource: String?, origin: String?, anchor: Long?): Flow<List<WechatMessageEntity>> =
        if (anchor != null) {
            if (appSource == null || origin == null) kotlinx.coroutines.flow.flowOf(emptyList())
            else db.messageDao().observeAnchorWindow(anchor, peerId, appSource, origin)
        } else if (appSource.isNullOrBlank() || origin.isNullOrBlank()) kotlinx.coroutines.flow.flowOf(emptyList()) else
        pageSizes.map { it[peerId] ?: PAGE_SIZE }
            .distinctUntilChanged()
            .flatMapLatest { limit -> db.messageDao().observeScopedMessages(peerId, requireNotNull(appSource), origin, limit) }

    fun pageSize(peerId: String): Int = pageSizes.value[peerId] ?: PAGE_SIZE

    fun loadMore(peerId: String) {
        pageSizes.update { current ->
            val next = ((current[peerId] ?: PAGE_SIZE) + PAGE_SIZE).coerceAtMost(MAX_PAGE_SIZE)
            current + (peerId to next)
        }
    }

    companion object {
        const val PAGE_SIZE = 300
        const val MAX_PAGE_SIZE = 3000
    }

    internal suspend fun manualActionRelevance(messageId: Long): String? =
        db.withTransaction {
            val dao = db.messageDao()
            val message = dao.findById(messageId) ?: return@withTransaction null
            val group = dao.conversation(message.peerId)?.isGroup != 0L
            localManualActionHint(message, group)
        }

    fun permissionGranted(): Boolean = NotificationAccess.isGranted(getApplication())

    suspend fun search(query: String, appSource: String? = null): List<WechatMessageEntity> =
        if (query.isBlank()) emptyList() else repo.search(query.trim(), 100, appSource)

    /**
     * 带上下文的搜索：每条命中补上前后各一条。
     *
     * 不做成一条 SQL 里 join 邻居（SQLite 窗口函数的写法在这里收益不大），
     * 100 条上限 × 2 次索引查询（`peer_id, ts` 有索引）足够快。
     */
    suspend fun searchWithContext(query: String, appSource: String? = null): List<SearchHit> {
        val hits = search(query, appSource)
        if (hits.isEmpty()) return emptyList()
        return hits.map { hit ->
            SearchHit(
                hit = hit,
                before = db.messageDao().messageBefore(hit.peerId, hit.appSource, hit.source, hit.ts, hit.id),
                after = db.messageDao().messageAfter(hit.peerId, hit.appSource, hit.source, hit.ts, hit.id),
            )
        }
    }

    /** 置顶 / 取消置顶（与「关注」互不影响：关注决定简报优先级，置顶决定列表位置） */
    fun togglePin(peerId: String, app: String, origin: String, pinned: Boolean) = viewModelScope.launch {
        preferenceGuard.update(peerId, app, origin) { dao ->
            dao.setConversationPinned(peerId, if (pinned) 1L else 0L)
        }
    }

    internal data class DayCopy(val text: String, val count: Int, val verifiedScope: Boolean, val limited: Boolean)

    /** Same trusted app + peer + real notification only; pasted snippets never expand to adjacent records. */
    internal suspend fun copyDayText(
        loaded: List<WechatMessageEntity>, day: String, peerId: String,
        appSource: String?, origin: String?, peerName: String,
    ): DayCopy {
        val scopeVerified = origin == "notification" && appSource in setOf("wechat", "qq") && DayBoundary.isValid(day)
        val (count, messages) = if (scopeVerified) {
            val source = requireNotNull(appSource)
            val range = DayBoundary.dayRange(day)
            db.withTransaction {
                val dao = db.messageDao()
                dao.countTranscriptDay(peerId, source, range[0], range[1]) to
                    dao.transcriptDay(peerId, source, range[0], range[1], 1500)
            }
        } else {
            val visible = loaded.filter { it.recalled == 0L && DayBoundary.dayOf(it.ts) == day }
            visible.size to visible
        }
        val body = MessageTranscript.dayText(messages, day, peerName)
        val limited = messages.size < count || body.length > MessageTranscript.MAX_CHARS
        val text = if (body.isNotEmpty() && (limited || !scopeVerified)) {
            val description = if (limited) "本次仅复制前段，未复制整天；本机共有 $count 条。" else "仅复制当前已显示的消息。"
            description + "\n" + body
        } else body
        return DayCopy(text, count, scopeVerified, limited)
    }

    /** 快捷反应：⭐重要 / 📌稍后看（独立位 1/2），再点一次取消 */
    fun setFlag(message: WechatMessageEntity, flag: Long) = viewModelScope.launch {
        db.messageDao().toggleMark(message.id, flag)
    }

    internal fun marked(flag: Long, limit: Int) = db.messageDao().observeMarked(flag, limit)
    internal fun markedOriginal(id: Long) = db.messageDao().observeExactMessage(id)

    internal fun clearMarked(id: Long, flag: Long, report: (String) -> Unit) = viewModelScope.launch {
        try {
            report(if (db.messageDao().clearMark(id, flag) == 1) "已取消标记" else "标记已变化，无需再取消")
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            report("未能取消标记，请重试")
        }
    }

    internal suspend fun prepareMessageMemo(sourceId: Long) = MemoRepository(db).prepareMessageMemo(sourceId)

    internal suspend fun saveMessageMemo(sourceId: Long, draft: String) =
        MemoRepository(db).saveMessageMemo(sourceId, draft)

    fun deleteMessage(id: Long, report: (String) -> Unit) = viewModelScope.launch {
        report(com.infoagent.ui.util.deleteWithFeedback { repo.deleteMessage(id) })
    }

    internal fun importText(text: String, onResult: (TextImportResult) -> Unit) = viewModelScope.launch {
        val added = try {
            val parsed = withContext(Dispatchers.Default) { ImportParser.parse(text) }
            if (parsed.isEmpty()) null else repo.ingestPasteBatch(parsed)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            onResult(TextImportResult("消息未导入，原稿已保留，可重试。", keepEditing = true))
            return@launch
        }
        if (added != null && added > 0) com.infoagent.agent.AutoMemoWorker.scheduleDebounced(getApplication())
        onResult(
            when (added) {
                null -> TextImportResult("没有识别到消息，请检查内容后重试。", keepEditing = true)
                0 -> TextImportResult("没有新消息，已跳过重复或静音内容")
                else -> TextImportResult("已导入 $added 条新消息")
            },
        )
    }

    fun recall(messageId: Long) = viewModelScope.launch {
        db.messageDao().updateRecalled(messageId, 1)
    }
}

internal data class TextImportResult(val message: String, val keepEditing: Boolean = false)
