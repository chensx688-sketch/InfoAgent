package com.infoagent.ui.messages
import androidx.compose.runtime.key
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.layout.RowScope
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.Close
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.platform.testTag
import com.infoagent.ui.design.WorkspaceForm
import com.infoagent.ui.design.WorkspaceDraftField
import com.infoagent.ui.design.LiquidMenuItem

import com.infoagent.ui.design.LiquidTextButton
import com.infoagent.ui.design.LiquidIconButton
import com.infoagent.ui.design.LiquidFilterChip
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Star
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.infoagent.data.db.WechatMessageEntity
import com.infoagent.ui.theme.WeChatGreen
import com.infoagent.ui.design.Motion
import com.infoagent.ui.util.TimeFormat
import com.infoagent.ui.util.PollWhileResumed
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collect
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.List
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.HorizontalDivider
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.runtime.derivedStateOf

/**
 * 消息页（FR-03）：采集状态卡 + 会话列表（头像色块/今日条数/今日要点）→ 消息流
 * （日期分隔、收发气泡、撤回虚化、长按转备忘/复制/删除）+ 搜索 + 手动导入。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
fun MessagesScreen(
    vm: MessagesViewModel = viewModel(),
    onOpenAiMemos: (() -> Unit)? = null,
    externalToolsState: androidx.compose.runtime.MutableState<Boolean>? = null,
    headerActions: @Composable RowScope.() -> Unit = {},
    onToggleAppearance: (() -> Unit)? = null,
    darkAppearance: Boolean = false,
    conversationScroll: androidx.compose.foundation.lazy.LazyListState = rememberLazyListState(),
    searchScroll: androidx.compose.foundation.lazy.LazyListState = rememberLazyListState(),
) {
    val paneActive = com.infoagent.ui.nav.LocalWorkspacePaneActive.current
    val reduceMotion = com.infoagent.ui.design.rememberReduceMotion()
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val conversationSnapshot by vm.conversationSnapshot.collectAsState()
    val conversations = (conversationSnapshot as? ConversationListSnapshot.Ready)?.rows.orEmpty()
    val capture by vm.capture.collectAsState()
    val convPoints by vm.convPoints.collectAsState()
    val focusPeers by vm.focusPeers.collectAsState()
    val aiMemos by vm.aiMessageMemos.collectAsState(initial = emptyList())
    var aiExpanded by rememberSaveable { mutableStateOf(false) }
    var aiMemoId by rememberSaveable { mutableStateOf<Long?>(null) }
    var original by remember { mutableStateOf<WechatMessageEntity?>(null) }

    // 一次性动作：只在进页面时做，别跟着轮询反复跑
    androidx.compose.runtime.LaunchedEffect(paneActive) {
        if (!paneActive) return@LaunchedEffect
        vm.refreshBriefPoints()
        vm.ensureCaptureBound()
    }
    // 采集状态每 5 秒对齐一次；只在 RESUMED 时轮询，退到后台就停（原来会一直在后台查库）
    if (paneActive) PollWhileResumed(intervalMs = 5_000L) { vm.refreshCaptureState() }

    var selectedPeer by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedApp by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedOrigin by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedDisplay by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedAnchor by rememberSaveable { mutableStateOf<Long?>(null) }
    // 切 Tab 再回来要保住搜索态（配合 MainActivity 的 SaveableStateHolder）
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var searchResults by remember { mutableStateOf<List<SearchHit>>(emptyList()) }
    var retrySearch by remember { mutableStateOf(0) }
    var finishedQuery by remember { mutableStateOf<String?>(null) }
    var failedQuery by remember { mutableStateOf<String?>(null) }
    var searchSource by rememberSaveable { mutableStateOf(QuerySource.All.name) }
    // 会话列表的快速筛选：关注 / 群聊 就是简报里最常翻的两类，省得在百来个会话里找
    var filter by rememberSaveable { mutableStateOf(ConvFilter.All.name) }
    var importOpen by remember { mutableStateOf(false) }
    var toast by remember { mutableStateOf<String?>(null) }
    val memoScope = androidx.compose.runtime.rememberCoroutineScope()
    var preparingMemo by remember { mutableStateOf(false) }
    var messageMemoDraft by remember { mutableStateOf<com.infoagent.data.repo.MessageMemoDraftResult.Ready?>(null) }
    var savingMemo by remember { mutableStateOf(false) }
    var memoFeedback by remember { mutableStateOf<String?>(null) }
    messageMemoDraft?.let { draft ->
        key(draft.sourceId, draft.appSource, draft.dedupKey) {
            var snapshot by remember { mutableStateOf<OriginalVisibility<List<WechatMessageEntity>>?>(null) }
            androidx.compose.runtime.LaunchedEffect(vm, draft.sourceId) {
                vm.readOriginalLive(draft.sourceId).collect { snapshot = it }
            }
            val live = snapshot?.value?.singleOrNull()?.takeIf(draft::matches)
            val access = when {
                snapshot == null -> com.infoagent.ui.memos.SourceDraftAccess.Checking
                live != null -> com.infoagent.ui.memos.SourceDraftAccess.Available
                else -> com.infoagent.ui.memos.SourceDraftAccess.Unavailable
            }
            com.infoagent.ui.memos.MemoEditorDialog(
                title = "整理为备忘", text = live?.content?.take(200).orEmpty(), time = "", showTime = false, sourceDraftAccess = access,
                busy = savingMemo, feedback = memoFeedback,
                onDismiss = { if (!savingMemo) { messageMemoDraft = null; memoFeedback = null } },
                onConfirm = { text, _ ->
                    if (!savingMemo && access == com.infoagent.ui.memos.SourceDraftAccess.Available) {
                        savingMemo = true
                        memoScope.launch {
                            try {
                                when (vm.saveMessageMemo(draft, text.takeIf(String::isNotBlank))) {
                                    is com.infoagent.data.repo.MessageMemoSaveResult.Created -> {
                                        messageMemoDraft = null
                                        toast = "已加入临时备忘"
                                    }
                                    is com.infoagent.data.repo.MessageMemoSaveResult.Existing -> {
                                        messageMemoDraft = null
                                        toast = "这条消息已有未完成备忘，未重复添加"
                                    }
                                    com.infoagent.data.repo.MessageMemoSaveResult.Unavailable ->
                                        memoFeedback = "原消息已撤回或删除，未保存备忘。"
                                    com.infoagent.data.repo.MessageMemoSaveResult.Blank ->
                                        memoFeedback = "请填写备忘内容。"
                                }
                            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                            catch (_: Exception) { memoFeedback = "备忘未能保存，草稿仍在，可以重试。" }
                            finally { savingMemo = false }
                        }
                    }
                },
            )
        }
    }

    androidx.compose.runtime.LaunchedEffect(toast) {
        if (toast != null) {
            kotlinx.coroutines.delay(3000)
            toast = null
        }
    }
    // Keep auditing visible row identities while this pane is composed, including its exit animation.
    androidx.compose.runtime.LaunchedEffect(searchOpen, query, searchSource, retrySearch) {
        val searchKey = "$searchSource:$query"
        searchResults = emptyList()
        finishedQuery = null
        failedQuery = null
        if (searchOpen && query.isNotBlank()) {
            kotlinx.coroutines.delay(230)
            try {
                vm.watchSearchResults(query, QuerySource.valueOf(searchSource).app).collect { rows ->
                    searchResults = rows
                    finishedQuery = searchKey
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                failedQuery = searchKey
            }
        }
    }

    val requester = remember { FocusRequester() }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var focusRequested by remember { mutableStateOf(false) }
    val ownToolsState = rememberSaveable { mutableStateOf(false) }
    var toolsOpen by (externalToolsState ?: ownToolsState)
    var messagesMenu by remember { mutableStateOf(false) }
    var searchSourceMenu by remember { mutableStateOf(false) }

    fun closeSearch() {
        keyboard?.hide()
        focus.clearFocus()
        focusRequested = false
        searchOpen = false
        searchSourceMenu = false
        query = ""
        searchResults = emptyList()
    }
    androidx.compose.runtime.LaunchedEffect(paneActive) {
        if (!paneActive) focusRequested = false
    }

    val selectedRow = conversations.firstOrNull {
        it.peerId == selectedPeer && it.appSource == selectedApp && it.origin == selectedOrigin
    }
    val selectedName = selectedDisplay ?: selectedRow?.name ?: selectedPeer.orEmpty()

    aiMemoId?.let { id ->
        AiMessageOriginals(vm, id, onDismiss = { aiMemoId = null }, onOpen = {
            aiMemoId = null
            original = it
        })
    }
    original?.let { requested ->
        val current = key(requested.id) {
            val rows by remember(vm, requested.id) { vm.readOriginalLive(requested.id) }.collectAsState(initial = null)
            rows
        }
        val message = current?.value?.singleOrNull()?.takeIf {
            it.peerId == requested.peerId && it.appSource == requested.appSource &&
                it.source == requested.source && it.ts == requested.ts
        }
        if (message != null) {
            OriginalMessageDialog(
                message,
                onDismiss = { original = null },
                onOpenConversation = {
                    original = null
                    selectedAnchor = message.id
                    selectedApp = message.appSource
                    selectedOrigin = message.source
                    selectedDisplay = message.peerName.ifBlank { message.peerId }
                    selectedPeer = message.peerId
                },
                onCopy = {
                    memoScope.launch {
                        try {
                            val fresh = vm.copyableOriginal(message.id)
                            if (fresh == null) toast = "原话已撤回或删除"
                            else { clipboard.setText(AnnotatedString(fresh.content)); toast = "已复制" }
                        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                        catch (_: Exception) { toast = "未能读取待复制内容，请重试" }
                    }
                },
            )
        } else {
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { original = null },
                title = { Text("消息原话") },
                text = { Text(when {
                    current == null -> "正在读取原话…"
                    current.failed -> "未能读取原话，请关闭后重试"
                    else -> "这条消息已不在本机"
                }) },
                confirmButton = { LiquidTextButton(onClick = { original = null }) { Text("关闭") } },
            )
        }
    }

    val dock = com.infoagent.ui.design.LocalDockInset.current
    val overlay = selectedPeer == null && !searchOpen && conversations.isNotEmpty()
    Column(Modifier.fillMaxSize().padding(bottom = if (overlay) 0.dp else dock)) {
        if (selectedPeer == null && !searchOpen) {
            val selectedFilter = ConvFilter.valueOf(filter)
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val compactSearch = maxWidth / LocalDensity.current.fontScale < 276.dp
                Row(
                    Modifier.fillMaxWidth().padding(start = 20.dp, end = 16.dp, top = 8.dp, bottom = 6.dp)
                        .testTag("messages-compact-toolbar"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("消息", modifier = Modifier.semantics { heading() },
                            style = MaterialTheme.typography.headlineLarge.copy(fontSize = 32.sp,
                                lineHeight = 38.sp, letterSpacing = (-0.5).sp),
                            color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (selectedFilter != ConvFilter.All) {
                            Text(selectedFilter.label, style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                                overflow = TextOverflow.Ellipsis)
                        }
                    }
                    val openSearch = { focusRequested = true; searchOpen = true }
                    val searchA11y = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .semantics { contentDescription = "搜索聊天原话" }
                    if (compactSearch) {
                        IconButton(onClick = openSearch, modifier = searchA11y) {
                            Icon(Icons.Outlined.Search, contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary)
                        }
                    } else {
                        TextButton(onClick = openSearch, modifier = searchA11y) {
                            Icon(Icons.Outlined.Search, contentDescription = null, modifier = Modifier.size(19.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("搜索", maxLines = 1)
                        }
                    }
                    Box {
                        IconButton(
                            onClick = { messagesMenu = true },
                            modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                        ) {
                            Icon(Icons.Outlined.MoreHoriz, contentDescription = "更多操作",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        DropdownMenu(expanded = messagesMenu, onDismissRequest = { messagesMenu = false }) {
                            DropdownMenuItem(text = { Text("手动导入") },
                                onClick = { messagesMenu = false; importOpen = true })
                            DropdownMenuItem(text = { Text(if (toolsOpen) "收起采集与 AI" else "采集与 AI") },
                                onClick = { messagesMenu = false; toolsOpen = !toolsOpen })
                            onToggleAppearance?.let { toggle ->
                                DropdownMenuItem(text = { Text(if (darkAppearance) "切换到浅色" else "切换到深色") },
                                    onClick = { messagesMenu = false; toggle() })
                            }
                            HorizontalDivider()
                            Text("筛选聊天", Modifier.padding(start = 12.dp, top = 8.dp, bottom = 4.dp),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            ConvFilter.entries.forEach { entry ->
                                DropdownMenuItem(
                                    text = { Text(entry.label) },
                                    trailingIcon = if (entry == selectedFilter) ({ Text("✓") }) else null,
                                    onClick = { messagesMenu = false; filter = entry.name },
                                )
                            }
                        }
                    }
                    headerActions()
                }
            }
        }
        if (selectedPeer == null && !searchOpen && toolsOpen) {
            if (capture.checked) CaptureStatusCard(
                permission = capture.permission,
                connected = capture.serviceBound,
                rebinding = capture.rebinding,
                todayCount = capture.todayCount,
                lastIngestAt = capture.lastIngestAt,
                onRebind = { vm.rebindCapture() },
                onOpenSettings = { com.infoagent.capture.NotificationAccess.openSettings(context) },
                keepAlive = capture.keepAlive,
                message = capture.message,
                onStartCapture = { vm.startBackgroundCapture() },
                onStopKeepAlive = { vm.stopBackgroundCapture() },
            )
            AiInbox(
                loadHistory = vm::aiProcessingHistory,
                memos = aiMemos,
                expanded = aiExpanded,
                onToggle = { aiExpanded = !aiExpanded },
                onOpenAiMemos = onOpenAiMemos,
                onOriginals = { aiMemoId = it },
            )
        }

        AnimatedVisibility(
            visible = searchOpen && selectedPeer == null,
            enter = fadeIn(if (reduceMotion) Motion.snap() else Motion.enter) +
                if (reduceMotion) {
                    EnterTransition.None
                } else {
                    slideInVertically(Motion.enterOffset) { -it / 6 }
                },
            exit = fadeOut(if (reduceMotion) Motion.snap() else Motion.exit) +
                if (reduceMotion) {
                    ExitTransition.None
                } else {
                    slideOutVertically(Motion.exitOffset) { -it / 6 }
                },
        ) {
            Column {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = { closeSearch() }, modifier = Modifier.sizeIn(minHeight = 48.dp)) { Text("取消") }
                    OutlinedTextField(
                        value = query,
                        onValueChange = { q ->
                            query = q
                            searchScroll.requestScrollToItem(0)
                        },
                        modifier = Modifier.weight(1f).focusRequester(requester).testTag("message-search-field"),
                        singleLine = true,
                        placeholder = { Text("搜索原话") },
                        trailingIcon = if (query.isNotEmpty()) {
                            { LiquidIconButton(onClick = {
                                query = ""
                                searchScroll.requestScrollToItem(0)
                            }) {
                                Icon(Icons.Outlined.Close, contentDescription = "清除搜索")
                            } }
                        } else null,
                    )
                    if (paneActive && selectedPeer == null && searchOpen && focusRequested) {
                        androidx.compose.runtime.LaunchedEffect(Unit) {
                            requester.requestFocus()
                            withFrameNanos { }
                            keyboard?.show()
                            focusRequested = false
                        }
                    }
                    Box {
                        val currentSource = QuerySource.valueOf(searchSource)
                        LiquidIconButton(onClick = { searchSourceMenu = true },
                            modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)) {
                            Icon(Icons.Outlined.FilterList, contentDescription = "搜索来源：${currentSource.label}",
                                modifier = Modifier.size(20.dp))
                        }
                        DropdownMenu(expanded = searchSourceMenu, onDismissRequest = { searchSourceMenu = false }) {
                            QuerySource.entries.forEach { option ->
                                DropdownMenuItem(
                                    text = { Text(option.label) },
                                    trailingIcon = if (option == currentSource) ({ Text("✓") }) else null,
                                    onClick = {
                                        searchSourceMenu = false
                                        searchSource = option.name
                                        searchScroll.requestScrollToItem(0)
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }

        toast?.let {
            Surface(
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.secondaryContainer,
            ) {
                Text(it, Modifier.padding(horizontal = 12.dp, vertical = 6.dp), style = MaterialTheme.typography.bodySmall)
            }
        }

        // 系统返回键：详情/搜索先回列表，不再直接退出 App
        BackHandler(enabled = paneActive && (selectedPeer != null || searchOpen || filter == ConvFilter.Marked.name)) {
            if (selectedPeer != null) {
                selectedPeer = null
                selectedAnchor = null
            } else if (searchOpen) {
                closeSearch()
            } else {
                filter = ConvFilter.All.name
            }
        }

        when {
            selectedPeer == null && searchOpen && query.isNotBlank() -> when {
                failedQuery == "$searchSource:$query" -> Column(Modifier.padding(20.dp)) {
                    Text("搜索失败，未能读取消息")
                    LiquidTextButton(onClick = { failedQuery = null; retrySearch++ }) { Text("重试搜索") }
                }
                finishedQuery != "$searchSource:$query" -> Text("正在搜索…", Modifier.padding(20.dp))
                else -> SearchResults(
                    results = searchResults,
                    query = query,
                    sourceFiltered = searchSource != QuerySource.All.name,
                    listState = searchScroll,
                    onOpen = {
                        keyboard?.hide()
                        focus.clearFocus()
                        original = it
                    },
                )
            }
            selectedPeer == null && searchOpen -> Text("输入关键词查找原话", Modifier.padding(20.dp))
            selectedPeer != null -> MessageDetail(
                vm = vm,
                peerId = selectedPeer!!,
                peerName = selectedName,
                point = if (selectedRow?.hasSharedName == false) convPoints[selectedPeer!!] else null,
                isGroup = selectedRow?.isGroup == true,
                appSource = selectedApp,
                origin = selectedOrigin,
                onBack = { selectedPeer = null; selectedAnchor = null },
                anchorMessageId = selectedAnchor,
                onToast = { toast = it },
                onCopy = { clipboard.setText(AnnotatedString(it)) },
                onFlag = { m, flag -> vm.setFlag(m, flag) },
                onTodo = { m ->
                    if (!preparingMemo && messageMemoDraft == null) {
                        preparingMemo = true
                        memoScope.launch {
                            try {
                                when (val draft = vm.prepareMessageMemo(m.id)) {
                                    is com.infoagent.data.repo.MessageMemoDraftResult.Ready -> {
                                        memoFeedback = null
                                        messageMemoDraft = draft
                                    }
                                    is com.infoagent.data.repo.MessageMemoDraftResult.Existing ->
                                        toast = "这条消息已有未完成备忘，未重复添加"
                                    com.infoagent.data.repo.MessageMemoDraftResult.Unavailable ->
                                        toast = "原消息已撤回、删除或没有可整理的文字"
                                }
                            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                            catch (_: Exception) { toast = "未能读取原消息，请重试" }
                            finally { preparingMemo = false }
                        }
                    }
                },
            )
            filter == ConvFilter.Marked.name -> MarkedMessages(vm, dock = dock, onFeedback = { toast = it })
            conversationSnapshot is ConversationListSnapshot.Loading -> {
                if (paneActive) com.infoagent.ui.design.AppSkeleton(lines = 3, label = "正在读取本机消息…")
            }
            conversationSnapshot is ConversationListSnapshot.Unavailable -> {
                if (paneActive) com.infoagent.ui.design.WorkspaceMessage(
                    title = "没能读取消息", body = "聊天记录没有改动。", actionLabel = "重试",
                    onAction = vm::retryConversationRead,
                )
            }
            conversations.isEmpty() -> {
                if (paneActive) EmptyConversations(
                    capture = capture,
                    onEnableCapture = { com.infoagent.capture.NotificationAccess.openSettings(context) },
                    onImport = { importOpen = true },
                )
            }
            else -> {
                val visible = remember(conversations, focusPeers, filter) {
                    when (ConvFilter.valueOf(filter)) {
                        ConvFilter.Focus -> conversations.filter { it.peerId in focusPeers }
                        ConvFilter.Group -> conversations.filter { it.isGroup }
                        ConvFilter.All -> conversations
                        ConvFilter.Marked -> emptyList() // Rendered by the distinct marked pane.
                    }
                }
                if (visible.isEmpty()) {
                    FilterEmpty(
                        label = ConvFilter.valueOf(filter).label,
                        onReset = { filter = ConvFilter.All.name },
                    )
                } else {
                    // 置顶的会话固定在最上面（不参与「今天/昨天/更早」分组），其余照旧按天分组
                    val (pinnedRows, restRows) = remember(visible) { ConversationGrouping.splitPinned(visible) }
                    val grouped = remember(restRows) { ConversationGrouping.group(restRows) }
                    LazyColumn(Modifier.fillMaxSize(), state = conversationScroll, contentPadding = PaddingValues(bottom = dock)) {
                        if (pinnedRows.isNotEmpty()) {
                            stickyHeader(key = "header-pinned") {
                                DayGroupHeader(label = "置顶", count = pinnedRows.size)
                            }
                            items(pinnedRows, key = { it.rowKey }) { conv ->
                                ConversationRow(
                                    conv = conv,
                                    point = if (conv.hasSharedName) null else convPoints[conv.peerId],
                                    focused = conv.peerId in focusPeers,
                                    modifier = Modifier.animateItem(),
                                    onToggleFocus = { vm.toggleFocus(conv.peerId, conv.appSource, conv.origin) },
                                    onToggleGroup = { vm.setGroup(conv.peerId, conv.appSource, conv.origin, !conv.isGroup) },
                                    onTogglePin = { vm.togglePin(conv.peerId, conv.appSource, conv.origin, !conv.pinned) },
                                ) {
                                    selectedApp = conv.appSource
                                    selectedOrigin = conv.origin
                                    selectedDisplay = conv.name
                                    selectedAnchor = null
                                    selectedPeer = conv.peerId
                                }
                            }
                        }
                        grouped.forEach { (day, items) ->
                            stickyHeader(key = "header-${day.name}") {
                                DayGroupHeader(label = day.label, count = items.size)
                            }
                            items(items, key = { it.rowKey }) { conv ->
                                ConversationRow(
                                    conv = conv,
                                    point = if (conv.hasSharedName) null else convPoints[conv.peerId],
                                    focused = conv.peerId in focusPeers,
                                    modifier = Modifier.animateItem(),
                                    onToggleFocus = { vm.toggleFocus(conv.peerId, conv.appSource, conv.origin) },
                                    onToggleGroup = { vm.setGroup(conv.peerId, conv.appSource, conv.origin, !conv.isGroup) },
                                    onTogglePin = { vm.togglePin(conv.peerId, conv.appSource, conv.origin, !conv.pinned) },
                                ) {
                                    selectedApp = conv.appSource
                                    selectedOrigin = conv.origin
                                    selectedDisplay = conv.name
                                    selectedAnchor = null
                                    selectedPeer = conv.peerId
                                }
                            }
                        }
                        item { Spacer(Modifier.height(16.dp)) }
                    }
                }
            }
        }
    }

    if (paneActive && importOpen) {
        ImportDialog(
            onDismiss = { importOpen = false },
            onImport = { text, done -> vm.importText(text, done) },
            onFinished = { result ->
                toast = result
                importOpen = false
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CaptureStatusCard(
    permission: Boolean,
    connected: Boolean,
    rebinding: Boolean,
    todayCount: Long,
    lastIngestAt: Long,
    onRebind: () -> Unit,
    onOpenSettings: () -> Unit,
    keepAlive: Boolean = false,
    message: String? = null,
    onStartCapture: () -> Unit = {},
    onStopKeepAlive: () -> Unit = {},
) {
    if (!permission) {
        com.infoagent.ui.design.AppCard(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
            onClick = onOpenSettings,
        ) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("通知使用权未开启", style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold)
                    Text("开启后自动收集微信和 QQ 新消息", style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.width(10.dp))
                Text("去开启", color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            }
        }
        return
    }
    val normal = connected && !rebinding && message == null
    // 正常态收成一行；异常态整块展开（不折叠：这条就是"要你处理"的，不该藏起来）
    var details by rememberSaveable { mutableStateOf(false) }

    val tone = when {
        rebinding -> MaterialTheme.colorScheme.primary
        connected -> com.infoagent.ui.theme.SuccessGreen
        else -> com.infoagent.ui.theme.AlertRed
    }
    val title = when {
        rebinding -> "正在连接通知监听"
        connected -> "采集正常"
        else -> "监听未连接"
    }
    val subtitle = captureStatusSubtitle(connected, rebinding, message)

    if (normal && !details) {
        // 一切正常：只留一行玻璃细条，把首屏让给会话列表
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
            com.infoagent.ui.design.GlassPill(
                modifier = Modifier.fillMaxWidth(),
                onClick = { details = true },
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    com.infoagent.ui.design.StatusDot(com.infoagent.ui.theme.SuccessGreen, size = 7.dp)
                    Spacer(Modifier.width(9.dp))
                    Text(
                        "采集正常",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.weight(1f))
                    Text(
                        "今日 $todayCount",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Icon(
                        Icons.Outlined.ExpandMore,
                        contentDescription = "展开采集详情",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
        return
    }

    // 异常 / 展开态：告警卡（发光竖条）+ 最近入库 + 操作，全部合并成一块
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        com.infoagent.ui.design.AlertGlassCard(title = title, subtitle = subtitle, tone = tone) {
            // 最近入库：并进同一块，不再单独占一条细线
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "最近入库 " + (if (lastIngestAt > 0L) TimeFormat.listTime(lastIngestAt) else "—"),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(10.dp))
                Text("·", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(10.dp))
                Text(
                    "今日 $todayCount 条",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.weight(1f))
                if (normal) {
                    LiquidIconButton(onClick = { details = false }, modifier = Modifier.size(48.dp)) {
                        Icon(
                            Icons.Outlined.ExpandLess,
                            contentDescription = "收起",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                com.infoagent.ui.design.TintedPill(
                    text = if (keepAlive) "关闭自动重连" else "开启自动重连",
                    onClick = { if (keepAlive) onStopKeepAlive() else onStartCapture() },
                )
                if (!connected) com.infoagent.ui.design.TintedPill(
                    text = if (rebinding) "重连中…" else "立即重连",
                    onClick = onRebind,
                )
            }
        }
    }
}
internal fun captureStatusSubtitle(connected: Boolean, rebinding: Boolean, message: String?): String? = when {
    rebinding -> null
    message != null -> message
    connected -> null
    else -> "系统尚未连接通知监听。可以点「立即重连」，或检查系统里的通知使用权。"
}

@Composable
private fun EmptyConversations(
    capture: CaptureUiState,
    onEnableCapture: () -> Unit,
    onImport: () -> Unit,
) {
    Box(Modifier.fillMaxSize().testTag("messages-confirmed-empty")
        .verticalScroll(rememberScrollState()).padding(horizontal = 30.dp, vertical = 30.dp),
        contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 360.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            com.infoagent.ui.design.InboxMark()
            Spacer(Modifier.height(26.dp))
            Text(when {
                !capture.checked -> "查看收件箱"
                !capture.permission -> "还没有收录消息"
                capture.rebinding -> "正在连接通知监听"
                !capture.serviceBound -> "暂无消息，监听未连接"
                else -> "等待新消息"
            },
                style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
            Spacer(Modifier.height(10.dp))
            Text(
                if (capture.permission) "连接后，微信和 QQ 的新通知会出现在这里。也可以直接粘贴聊天记录。"
                else "开启通知使用权，收集微信和 QQ 的新消息。也可以先粘贴一段聊天记录。",
                style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(28.dp))
            if (capture.checked && !capture.permission) {
                com.infoagent.ui.design.PrimaryPill("开启通知使用权", onClick = onEnableCapture)
                LiquidTextButton(onClick = onImport) { Text("粘贴导入") }
            } else {
                com.infoagent.ui.design.PrimaryPill("粘贴导入", onClick = onImport)
            }
            Spacer(Modifier.height(12.dp))
            Text("记录保存在本机。启用 AI 后，整理所需内容会发往你配置的模型服务。",
                style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** 会话列表的视角：全部 / 关注（简报优先）/ 群聊 / 稍后看。 */
internal enum class ConvFilter(val label: String) {
    All("全部"),
    Focus("关注"),
    Group("群聊"),
    Marked("已标记"),
}

/** 筛选后为空时给一句人话 + 一键回到全部，而不是留一片空白 */
@Composable
private fun FilterEmpty(label: String, onReset: () -> Unit) {
    Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                "还没有「$label」的会话",
                style = MaterialTheme.typography.titleSmall,
            )
            Text(
                "关注会话后，它们会排进简报优先队列",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp),
            )
            LiquidTextButton(onClick = onReset, modifier = Modifier.padding(top = 4.dp)) { Text("查看全部") }
        }
    }
}
internal fun avatarColor(name: String): Color {
    val palette = listOf(
        // 低饱和头像色：石墨底上唯一的彩色，太艳就会把玻璃压成背景
        Color(0xFF857C70), Color(0xFF738275), Color(0xFF8F8570),
        Color(0xFF9A7E86), Color(0xFF917968), Color(0xFF786D65),
    )
    val idx = (name.fold(0) { acc, c -> acc * 31 + c.code } and Int.MAX_VALUE) % palette.size
    return palette[idx]
}

@OptIn(ExperimentalFoundationApi::class)
/** 粘性分组标题：今天 / 昨天 / 更早 */
@Composable
private fun DayGroupHeader(label: String, count: Int) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.width(6.dp))
        Text(
            "$count 个会话",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ConversationRow(
    conv: ConversationUi,
    point: String?,
    focused: Boolean,
    modifier: Modifier = Modifier,
    onToggleFocus: () -> Unit,
    onToggleGroup: () -> Unit,
    onTogglePin: () -> Unit,
    onClick: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    val color = avatarColor(conv.name)
    Column(modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
        Box(Modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = { if (!conv.hasSharedName) menu = true })) {
            Row(Modifier.padding(vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(46.dp).background(color.copy(alpha = 0.20f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Text(conv.name.take(1), color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                // 会话名独占第一行，列表阅读顺序不被时刻和来源打断。
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (conv.pinned) {
                        Icon(
                            Icons.Outlined.PushPin,
                            contentDescription = "已置顶",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(13.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(
                        conv.name,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (focused) {
                        Spacer(Modifier.width(4.dp))
                        Icon(
                            Icons.Outlined.Star,
                            contentDescription = "已关注",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(13.dp),
                        )
                    }
                    if (conv.isGroup) {
                        Spacer(Modifier.width(6.dp))
                        Surface(shape = RoundedCornerShape(8.dp), color = color.copy(alpha = 0.14f)) {
                            Text(
                                "群",
                                style = MaterialTheme.typography.labelSmall,
                                color = color,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                            )
                        }
                    }
                }
                Spacer(Modifier.height(2.dp))
                val colors = MaterialTheme.colorScheme
                // 来源与时刻是相互独立的文字，长群名和来源都不能挤掉时间。
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(historySourceLabel(conv.appSource, conv.origin), Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                        color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(TimeFormat.listTime(conv.lastTs), style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                        color = colors.onSurfaceVariant, maxLines = 1)
                }
                Spacer(Modifier.height(2.dp))
                // The existing preview already carries a verified author where appropriate.
                Text(
                    conv.preview.ifBlank { "（暂无内容）" },
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp),
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (conv.hasSharedName) {
                    Text("同名记录按来源分开，旧规则仍按名称", style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant)
                }
                if (!point.isNullOrBlank()) {
                    Text(
                        "要点 · $point",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                LiquidMenuItem(
                    text = { Text(if (conv.pinned) "取消置顶" else "置顶会话") },
                    onClick = { menu = false; onTogglePin() },
                )
                LiquidMenuItem(
                    text = { Text(if (focused) "取消关注" else "关注此会话（简报优先）") },
                    onClick = { menu = false; onToggleFocus() },
                )
                LiquidMenuItem(
                    text = { Text(if (conv.isGroup) "标记为单聊" else "标记为群聊") },
                    onClick = { menu = false; onToggleGroup() },
                )
            }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SearchResults(results: List<SearchHit>, query: String, sourceFiltered: Boolean, listState: LazyListState, onOpen: (WechatMessageEntity) -> Unit) {
    if (results.isEmpty()) {
        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    Icons.Outlined.Search,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(28.dp),
                )
                Spacer(Modifier.height(8.dp))
                Text(if (sourceFiltered) "当前来源没有匹配的结果" else "没有匹配的消息", style = MaterialTheme.typography.bodyMedium)
                Text(
                    if (sourceFiltered) "可切换来源，或换个关键词" else "换个关键词再试试",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        return
    }
    LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
        items(results, key = { it.hit.id }) { row ->
            val m = row.hit
            com.infoagent.ui.design.AppCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 3.dp)
                    .animateItem()
                    .testTag("message-search-hit-${m.id}")
                    .combinedClickable(onClick = { onOpen(m) }, onLongClick = {}),
                shape = com.infoagent.ui.design.Radius.sheet,
            ) {
                Column(Modifier.padding(12.dp)) {
                    Text(
                        "${historySourceLabel(m.appSource, m.source)} · ${m.peerName} · ${MessageTranscript.speakerOf(m)} · ${TimeFormat.listTime(m.ts)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    // 上一句：暗一档、一行、不给背景色，只当"这是在哪聊的"参考
                    ContextLine(row.before)
                    Text(
                        highlightMatch(m.content, query),
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    ContextLine(row.after)
                }
            }
        }
    }
}

/** 命中点的上一句 / 下一句：看不出来龙去脉时，这一行就是答案 */
@Composable
private fun ContextLine(m: WechatMessageEntity?) {
    if (m == null) return
    val who = MessageTranscript.speakerOf(m)
    Text(
        "$who：${ChatRows.typeLabel(m.msgType)?.let { "[$it] " }.orEmpty()}${
            m.content.replace(Regex("\\s+"), " ").trim().ifEmpty { "…" }
        }",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}
/** 命中词高亮：搜索页只给卡片不给位置，等于让用户自己再找一遍 */
@Composable
private fun highlightMatch(text: String, query: String): AnnotatedString {
    val mark = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
    return remember(text, query, mark) {
        val needle = query.trim()
        if (needle.isEmpty()) {
            AnnotatedString(text)
        } else {
            buildAnnotatedString {
                var from = 0
                while (true) {
                    val at = text.indexOf(needle, from, ignoreCase = true)
                    if (at < 0) {
                        append(text.substring(from))
                        break
                    }
                    append(text.substring(from, at))
                    withStyle(SpanStyle(background = mark)) {
                        append(text.substring(at, at + needle.length))
                    }
                    from = at + needle.length
                }
            }
        }
    }
}

@Composable
private fun ImportDialog(
    onDismiss: () -> Unit,
    onImport: (String, (TextImportResult) -> Unit) -> Unit,
    onFinished: (String) -> Unit,
) {
    val busy = remember { mutableStateOf(false) }
    androidx.compose.ui.window.Dialog(onDismissRequest = { if (!busy.value) onDismiss() }) {
        ImportForm(onDismiss, onImport, onFinished, busy)
    }
}

@Composable
internal fun ImportForm(
    onDismiss: () -> Unit,
    onImport: (String, (TextImportResult) -> Unit) -> Unit,
    onFinished: (String) -> Unit,
    inProgress: androidx.compose.runtime.MutableState<Boolean>,
) {
    var busy by inProgress
    // A pasted conversation can be too large for Android saved-instance state.
    var text by remember { mutableStateOf("") }
    var feedback by rememberSaveable { mutableStateOf<String?>(null) }
    WorkspaceForm(
        title = "导入消息",
        actionLabel = if (busy) "导入中…" else "导入",
        canSubmit = text.isNotBlank(),
        onCancel = onDismiss,
        busy = busy,
        onSubmit = {
            if (!busy && text.isNotBlank()) {
                busy = true
                feedback = null
                onImport(text) { result ->
                    busy = false
                    if (result.keepEditing) feedback = result.message else onFinished(result.message)
                }
            }
        },
    ) {
        Text(
            "把聊天内容粘贴在下面。每行一条，用「名字：内容」；未写名字的行沿用上一条会话。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        WorkspaceDraftField(
            value = text,
            onValueChange = { text = it; feedback = null },
            label = "聊天内容",
            placeholder = "同学：周五前交实训报告",
            minLines = 3,
            maxLines = 6,
            enabled = !busy,
            modifier = Modifier.testTag("import-draft"),
        )
        feedback?.let { error ->
            Text(
                error,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}
