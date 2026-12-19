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
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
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
    /** 用户是否允许自动请求重连；这不是系统权限或连接状态。 */
    val keepAlive: Boolean = false,
    /** 上一次动作的结果，直接给用户看（不美化） */
    val message: String? = null,
    val checked: Boolean = false,
)

internal data class OriginalVisibility<T>(val value: T? = null, val failed: Boolean = false)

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

    private sealed interface FeedbackWhile {
        data object Always : FeedbackWhile
        data object PermissionMissing : FeedbackWhile
        data object NotBound : FeedbackWhile
        data class ThisBinding(val owner: com.infoagent.capture.CaptureBinding.Snapshot) : FeedbackWhile
    }

    private data class Feedback(val text: String, val validWhile: FeedbackWhile)
    private var feedback: Feedback? = null

    private fun updateCaptureBinding(ctx: Application) {
        val granted = NotificationAccess.isGranted(ctx)
        val binding = com.infoagent.capture.CaptureRecovery.connection.value
        val actuallyBound = granted && binding.owner != null
        val currentFeedback = feedback
        val show = when (val gate = currentFeedback?.validWhile) {
            null -> false
            FeedbackWhile.Always -> true
            FeedbackWhile.PermissionMissing -> !granted
            FeedbackWhile.NotBound -> granted && !actuallyBound
            is FeedbackWhile.ThisBinding -> actuallyBound && gate.owner == binding
        }
        if (!show) feedback = null
        _capture.update { it.copy(permission = granted, serviceBound = actuallyBound,
            message = currentFeedback?.text?.takeIf { show }, checked = true) }
    }

    private fun captureFeedback(ctx: Application, text: String, validWhile: FeedbackWhile = FeedbackWhile.Always) {
        feedback = Feedback(text, validWhile)
        updateCaptureBinding(ctx)
    }

    fun refreshCaptureState() = viewModelScope.launch {
        val ctx = getApplication<Application>()
        // Reveal live connection state before the optional metrics/Room query. Do not restore
        // a stale feedback snapshot when the query completes after a disconnect or new owner.
        updateCaptureBinding(ctx)
        val prefs = com.infoagent.capture.NotifyCaptureService.state(ctx)
        val startOfDay = com.infoagent.data.util.DayBoundary.dayRange(
            com.infoagent.data.util.DayBoundary.today(),
        )[0]
        val count = db.messageDao().countSince(startOfDay)
        _capture.update { it.copy(
            connectedAt = prefs.getLong(com.infoagent.capture.NotifyCaptureService.KEY_CONNECTED_AT, 0L),
            lastIngestAt = prefs.getLong(com.infoagent.capture.NotifyCaptureService.KEY_LAST_INGEST_AT, 0L),
            lastOutcome = prefs.getString(com.infoagent.capture.NotifyCaptureService.KEY_LAST_OUTCOME, "").orEmpty(),
            todayCount = count,
            keepAlive = com.infoagent.capture.CaptureRecovery.enabled(ctx),
        ) }
    }

    fun startBackgroundCapture() = viewModelScope.launch {
        val ctx = getApplication<Application>()
        val saved = com.infoagent.capture.CaptureRecovery.setEnabled(ctx, true)
        captureFeedback(ctx, if (saved) "已开启自动重连；实际监听状态以系统连接为准" else "未能保存，请重试")
        refreshCaptureState()
    }

    fun stopBackgroundCapture() = viewModelScope.launch {
        val ctx = getApplication<Application>()
        val saved = com.infoagent.capture.CaptureRecovery.setEnabled(ctx, false)
        captureFeedback(ctx, if (saved) "已关闭自动重连，不会替你关闭系统通知使用权" else "未能保存，请重试")
        refreshCaptureState()
    }

    fun rebindCapture() = viewModelScope.launch {
        if (_capture.value.rebinding) return@launch
        val ctx = getApplication<Application>()
        feedback = null
        _capture.update { it.copy(rebinding = true, message = null) }
        try {
            val outcome = com.infoagent.capture.CaptureBootstrap.ensureConnected(ctx)
            val liveIdentity = com.infoagent.capture.CaptureRecovery.connection.value
            when (outcome) {
                com.infoagent.capture.CaptureBootstrap.Outcome.NeedPermission ->
                    captureFeedback(ctx, "请先在系统设置打开通知使用权", FeedbackWhile.PermissionMissing)
                com.infoagent.capture.CaptureBootstrap.Outcome.AlreadyConnected ->
                    captureFeedback(ctx, "监听已经连上", FeedbackWhile.ThisBinding(liveIdentity))
                com.infoagent.capture.CaptureBootstrap.Outcome.Connected ->
                    captureFeedback(ctx, "监听已连上", FeedbackWhile.ThisBinding(liveIdentity))
                is com.infoagent.capture.CaptureBootstrap.Outcome.StillDown ->
                    captureFeedback(ctx, outcome.hint, FeedbackWhile.NotBound)
            }
        } finally {
            _capture.update { it.copy(rebinding = false) }
            refreshCaptureState()
        }
    }

    fun ensureCaptureBound() {
        com.infoagent.capture.CaptureRecovery.wake(getApplication<Application>(), visible = true)
        refreshCaptureState()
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
        // Keep the page through short transitions; after observers stop, reload from Room
        // rather than replaying old text which could have been withdrawn off-screen.
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(
            stopTimeoutMillis = 5_000, replayExpirationMillis = 0,
        ), ConversationListSnapshot.Loading)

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
            com.infoagent.capture.CaptureRecovery.connection.collect { refreshCaptureState() }
        }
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

    /** Never publish a cached result until its exact hit and context rows are still visible. */
    internal fun watchSearchResults(query: String, appSource: String?): Flow<List<SearchHit>> = flow {
        val hits = searchWithContext(query, appSource)
        val ids = hits.flatMap { listOfNotNull(it.hit.id, it.before?.id, it.after?.id) }.distinct()
        if (ids.isEmpty()) {
            emit(emptyList())
        } else {
            emitAll(db.messageDao().observeSearchVisibleIds(ids).map { retainedIds ->
                val visible = retainedIds.toHashSet()
                hits.filter { it.hit.id in visible }.map { row ->
                    row.copy(
                        before = row.before?.takeIf { it.id in visible },
                        after = row.after?.takeIf { it.id in visible },
                    )
                }
            }.distinctUntilChanged())
        }
    }

    /** 置顶 / 取消置顶（与「关注」互不影响：关注决定简报优先级，置顶决定列表位置） */
    fun togglePin(peerId: String, app: String, origin: String, pinned: Boolean) = viewModelScope.launch {
        preferenceGuard.update(peerId, app, origin) { dao ->
            dao.setConversationPinned(peerId, if (pinned) 1L else 0L)
        }
    }

    internal data class DayCopy(val text: String, val count: Int, val verifiedScope: Boolean, val limited: Boolean)

    internal data class CopyRowIdentity(
        val id: Long, val peer: String, val sourceApp: String, val origin: String, val ts: Long, val dedupKey: String,
    )

    internal data class DayCopySelection(
        val day: String, val from: Long, val to: Long, val zone: java.time.ZoneId, val peer: String,
        val sourceApp: String?, val peerName: String, val visibleRows: List<CopyRowIdentity>,
    ) {
        val verifiedScope: Boolean get() = sourceApp != null
    }

    /** Capture the day and identity only, never text that could outlive a recall. */
    internal fun selectDayForCopy(
        loaded: List<WechatMessageEntity>, day: String, peerId: String,
        appSource: String?, origin: String?, peerName: String,
    ): DayCopySelection? {
        if (!DayBoundary.isValid(day)) return null
        val zone = DayBoundary.zone
        val date = java.time.LocalDate.parse(day)
        val from = date.atStartOfDay(zone).toInstant().toEpochMilli()
        val to = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val source = appSource.takeIf { origin == "notification" && it in setOf("wechat", "qq") }
        val visibleRows = if (source != null) emptyList() else loaded
            .filter { it.peerId == peerId && it.appSource == appSource && it.source == origin &&
                it.recalled == 0L && it.ts >= from && it.ts < to }
            .map { CopyRowIdentity(it.id, it.peerId, it.appSource, it.source, it.ts, it.dedupKey) }
        return DayCopySelection(day, from, to, zone, peerId, source, peerName, visibleRows)
    }

    /** Re-read the exact same day/source, or just the exact originally shown pasted rows. */
    internal suspend fun copyDayText(selection: DayCopySelection): DayCopy {
        val source = selection.sourceApp
        val scopeVerified = selection.verifiedScope
        val (count, messages) = db.withTransaction {
            val dao = db.messageDao()
            if (source != null) {
                dao.countTranscriptDay(selection.peer, source, selection.from, selection.to) to
                    dao.transcriptDay(selection.peer, source, selection.from, selection.to, 1500)
            } else {
                val identities = selection.visibleRows.associateBy { it.id }
                val stillVisible = identities.keys.chunked(500).flatMap { dao.visibleSearchHits(it) }
                    .filter { row -> identities[row.id] ==
                        CopyRowIdentity(row.id, row.peerId, row.appSource, row.source, row.ts, row.dedupKey) }
                    .sortedWith(compareBy({ it.ts }, { it.id }))
                stillVisible.size to stillVisible
            }
        }
        val body = MessageTranscript.dayText(messages, selection.day, selection.peerName, selection.zone)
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

    private fun <T> Flow<T>.guardOriginalRead(): Flow<OriginalVisibility<T>> = map { OriginalVisibility(value = it) }.catch { e ->
        if (e is CancellationException) throw e
        emit(OriginalVisibility(failed = true))
    }

    internal fun visibleOriginalIds(ids: List<Long>): Flow<OriginalVisibility<List<Long>>> =
        (if (ids.isEmpty()) kotlinx.coroutines.flow.flowOf(emptyList())
         else db.messageDao().observeSearchVisibleIds(ids)).guardOriginalRead()

    internal fun readOriginalLive(id: Long): Flow<OriginalVisibility<List<WechatMessageEntity>>> =
        markedOriginal(id).guardOriginalRead()

    internal suspend fun copyableOriginal(id: Long): WechatMessageEntity? =
        db.messageDao().findById(id)?.takeIf { it.recalled == 0L }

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

    internal suspend fun saveMessageMemo(source: com.infoagent.data.repo.MessageMemoDraftResult.Ready, draft: String?) =
        MemoRepository(db).saveMessageMemo(source, draft)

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
