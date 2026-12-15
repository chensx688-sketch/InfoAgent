package com.infoagent.ui.messages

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
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Star
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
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
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun MessagesScreen(vm: MessagesViewModel = viewModel()) {
    val reduceMotion = com.infoagent.ui.design.rememberReduceMotion()
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val conversations by vm.conversations.collectAsState(initial = emptyList())
    val capture by vm.capture.collectAsState()
    val convPoints by vm.convPoints.collectAsState()
    val focusPeers by vm.focusPeers.collectAsState()

    // 一次性动作：只在进页面时做，别跟着轮询反复跑
    androidx.compose.runtime.LaunchedEffect(Unit) {
        vm.refreshBriefPoints()
        vm.ensureCaptureBound()
    }
    // 采集状态每 5 秒对齐一次；只在 RESUMED 时轮询，退到后台就停（原来会一直在后台查库）
    PollWhileResumed(intervalMs = 5_000L) { vm.refreshCaptureState() }

    var selectedPeer by rememberSaveable { mutableStateOf<String?>(null) }
    // 切 Tab 再回来要保住搜索态（配合 MainActivity 的 SaveableStateHolder）
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var searchResults by remember { mutableStateOf<List<SearchHit>>(emptyList()) }
    // 会话列表的快速筛选：关注 / 群聊 就是简报里最常翻的两类，省得在百来个会话里找
    var filter by rememberSaveable { mutableStateOf(ConvFilter.All.name) }
    var importOpen by remember { mutableStateOf(false) }
    var toast by remember { mutableStateOf<String?>(null) }

    androidx.compose.runtime.LaunchedEffect(toast) {
        if (toast != null) {
            kotlinx.coroutines.delay(3000)
            toast = null
        }
    }
    androidx.compose.runtime.LaunchedEffect(searchOpen, query) {
        searchResults = emptyList()
        if (searchOpen && query.isNotBlank()) {
            kotlinx.coroutines.delay(230)
            try {
                searchResults = vm.searchWithContext(query)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                toast = "搜索失败，请重试"
            }
        }
    }

    val selectedName = conversations.firstOrNull { it.peerId == selectedPeer }?.name ?: selectedPeer.orEmpty()

    val dock = com.infoagent.ui.design.LocalDockInset.current
    val overlay = selectedPeer == null && !searchOpen && conversations.isNotEmpty()
    Column(Modifier.fillMaxSize().padding(bottom = if (overlay) 0.dp else dock)) {
        if (selectedPeer == null && !searchOpen && conversations.isNotEmpty()) CaptureStatusCard(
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

        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = when {
                    selectedPeer != null -> selectedName
                    searchOpen -> "搜索消息"
                    conversations.isEmpty() -> "收件箱"
                    else -> "${conversations.size} 个会话"
                },
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (conversations.isNotEmpty()) IconButton(onClick = {
                searchOpen = !searchOpen
                if (!searchOpen) {
                    query = ""
                    searchResults = emptyList()
                }
            }) { Icon(Icons.Outlined.Search, contentDescription = "搜索") }
            IconButton(onClick = { importOpen = true }) {
                Icon(Icons.Outlined.ContentPaste, contentDescription = "手动导入")
            }
        }

        AnimatedVisibility(
            // 搜索框开着时先让搜索占用视线，筛选条等关掉再出来
            visible = searchOpen.not() && conversations.isNotEmpty() && selectedPeer == null,
            enter = fadeIn(if (reduceMotion) Motion.snap() else Motion.enter),
            exit = fadeOut(if (reduceMotion) Motion.snap() else Motion.exit),
        ) {
            val current = ConvFilter.valueOf(filter)
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ConvFilter.entries.forEach { item ->
                    val n = when (item) {
                        ConvFilter.All -> conversations.size
                        ConvFilter.Focus -> conversations.count { it.peerId in focusPeers }
                        ConvFilter.Group -> conversations.count { it.isGroup }
                    }
                    FilterChip(
                        selected = current == item,
                        onClick = { filter = item.name },
                        shape = RoundedCornerShape(10.dp),
                        // 1.77 是纯黑/白 + 磨砂风格：chip 不描边，用主题色垫底区分选中
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = Color.Transparent,
                            labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            selectedContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
                            selectedLabelColor = MaterialTheme.colorScheme.primary,
                        ),
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = current == item,
                            borderColor = MaterialTheme.colorScheme.outline,
                            selectedBorderColor = Color.Transparent,
                        ),
                        label = {
                            Text(
                                "${item.label} $n",
                                style = MaterialTheme.typography.labelMedium,
                            )
                        },
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = searchOpen,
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
            OutlinedTextField(
                value = query,
                onValueChange = { q ->
                    query = q
                },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                singleLine = true,
                placeholder = { Text("搜索消息内容（支持中文）") },
            )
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
        BackHandler(enabled = selectedPeer != null || searchOpen) {
            if (searchOpen) {
                searchOpen = false
                query = ""
                searchResults = emptyList()
            } else {
                selectedPeer = null
            }
        }

        when {
            searchOpen && query.isNotBlank() -> SearchResults(
                results = searchResults,
                query = query,
                onOpen = { m ->
                    selectedPeer = m.peerId
                    searchOpen = false
                    query = ""
                    searchResults = emptyList()
                },
            )
            selectedPeer != null -> MessageDetail(
                vm = vm,
                peerId = selectedPeer!!,
                peerName = selectedName,
                point = convPoints[selectedPeer!!],
                isGroup = conversations.firstOrNull { it.peerId == selectedPeer }?.isGroup == true,
                onBack = { selectedPeer = null },
                onToast = { toast = it },
                onCopy = { clipboard.setText(AnnotatedString(it)) },
                onFlag = { m, flag -> vm.setFlag(m, flag) },
                onTodo = { m -> vm.turnIntoTodo(m) { toast = it } },
            )
            conversations.isEmpty() -> EmptyConversations(
                granted = capture.permission,
                onEnableCapture = { com.infoagent.capture.NotificationAccess.openSettings(context) },
                onImport = { importOpen = true },
            )
            else -> {
                val visible = remember(conversations, focusPeers, filter) {
                    when (ConvFilter.valueOf(filter)) {
                        ConvFilter.Focus -> conversations.filter { it.peerId in focusPeers }
                        ConvFilter.Group -> conversations.filter { it.isGroup }
                        ConvFilter.All -> conversations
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
                    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = dock)) {
                        if (pinnedRows.isNotEmpty()) {
                            stickyHeader(key = "header-pinned") {
                                DayGroupHeader(label = "置顶", count = pinnedRows.size)
                            }
                            items(pinnedRows, key = { it.peerId }) { conv ->
                                ConversationRow(
                                    conv = conv,
                                    point = convPoints[conv.peerId],
                                    focused = conv.peerId in focusPeers,
                                    modifier = Modifier.animateItem(),
                                    onToggleFocus = { vm.toggleFocus(conv.peerId) },
                                    onToggleGroup = { vm.setGroup(conv.peerId, !conv.isGroup) },
                                    onTogglePin = { vm.togglePin(conv.peerId, !conv.pinned) },
                                ) { selectedPeer = conv.peerId }
                            }
                        }
                        grouped.forEach { (day, items) ->
                            stickyHeader(key = "header-${day.name}") {
                                DayGroupHeader(label = day.label, count = items.size)
                            }
                            items(items, key = { it.peerId }) { conv ->
                                ConversationRow(
                                    conv = conv,
                                    point = convPoints[conv.peerId],
                                    focused = conv.peerId in focusPeers,
                                    modifier = Modifier.animateItem(),
                                    onToggleFocus = { vm.toggleFocus(conv.peerId) },
                                    onToggleGroup = { vm.setGroup(conv.peerId, !conv.isGroup) },
                                    onTogglePin = { vm.togglePin(conv.peerId, !conv.pinned) },
                                ) { selectedPeer = conv.peerId }
                            }
                        }
                        item { Spacer(Modifier.height(16.dp)) }
                    }
                }
            }
        }
    }

    if (importOpen) {
        ImportDialog(
            onDismiss = { importOpen = false },
            onImport = { text ->
                vm.importText(text) { result ->
                    toast = result
                    importOpen = false
                }
            },
        )
    }
}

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
        message != null -> com.infoagent.ui.theme.AlertRed
        connected -> com.infoagent.ui.theme.SuccessGreen
        else -> com.infoagent.ui.theme.AlertRed
    }
    val title = when {
        message != null -> "采集出了点问题"
        connected -> "采集正常"
        else -> "监听已断开"
    }
    val subtitle = when {
        message != null -> message
        connected -> null
        else -> "后台监听被系统回收了，点「立即重连」通常能恢复。"
    }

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
                    IconButton(onClick = { details = false }, modifier = Modifier.size(22.dp)) {
                        Icon(
                            Icons.Outlined.ExpandLess,
                            contentDescription = "收起",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                com.infoagent.ui.design.TintedPill(
                    text = if (rebinding) "正在启动…" else if (keepAlive) "停止保活" else "启动后台采集",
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
@Composable
private fun EmptyConversations(
    granted: Boolean,
    onEnableCapture: () -> Unit,
    onImport: () -> Unit,
) {
    Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 30.dp, vertical = 30.dp),
        contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 360.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            com.infoagent.ui.design.InboxMark()
            Spacer(Modifier.height(26.dp))
            Text(if (granted) "等待新消息" else "收好重要的消息",
                style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
            Spacer(Modifier.height(10.dp))
            Text(
                if (granted) "微信和 QQ 的新通知会出现在这里。你也可以粘贴已有的聊天记录。"
                else "开启通知使用权，收集微信和 QQ 的新消息。也可以先粘贴一段聊天记录。",
                style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(28.dp))
            if (!granted) {
                com.infoagent.ui.design.PrimaryPill("开启通知使用权", onClick = onEnableCapture)
                TextButton(onClick = onImport) { Text("粘贴导入") }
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

/** 会话列表的三种视角：全部 / 关注（简报优先）/ 群聊 */
internal enum class ConvFilter(val label: String) {
    All("全部"),
    Focus("关注"),
    Group("群聊"),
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
            TextButton(onClick = onReset, modifier = Modifier.padding(top = 4.dp)) { Text("查看全部") }
        }
    }
}
internal fun avatarColor(name: String): Color {
    val palette = listOf(
        // 低饱和头像色：石墨底上唯一的彩色，太艳就会把玻璃压成背景
        Color(0xFF7E8CA8), Color(0xFF6E8F8A), Color(0xFF8F8570),
        Color(0xFF9A7E86), Color(0xFF7C86A8), Color(0xFF6F8FA6),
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
    com.infoagent.ui.design.AppCard(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 3.dp)
            .combinedClickable(onClick = onClick, onLongClick = { menu = true }),
        shape = com.infoagent.ui.design.Radius.sheet,
    ) {
        Box {
            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(46.dp).background(color.copy(alpha = 0.20f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Text(conv.name.take(1), color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                // 第一段：名字 + 群标 + 时间（时间靠右，扫视时不用来回跳）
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
                    Spacer(Modifier.weight(1f))
                    Text(
                        TimeFormat.listTime(conv.lastTs),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(2.dp))
                // 第二段：最后一条说了什么（非文本消息显示占位符，不留空白）
                Text(
                    conv.preview.ifBlank { "（暂无内容）" },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                // 会话列表同时保留要点和最近一条消息。
                Text(
                    if (!point.isNullOrBlank()) "要点 · $point" else "共 ${conv.count} 条",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (!point.isNullOrBlank()) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f)
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(
                    text = { Text(if (conv.pinned) "取消置顶" else "置顶会话") },
                    onClick = { menu = false; onTogglePin() },
                )
                DropdownMenuItem(
                    text = { Text(if (focused) "取消关注" else "关注此会话（简报优先）") },
                    onClick = { menu = false; onToggleFocus() },
                )
                DropdownMenuItem(
                    text = { Text(if (conv.isGroup) "标记为单聊" else "标记为群聊") },
                    onClick = { menu = false; onToggleGroup() },
                )
            }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SearchResults(results: List<SearchHit>, query: String, onOpen: (WechatMessageEntity) -> Unit) {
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
                Text("没有匹配的消息", style = MaterialTheme.typography.bodyMedium)
                Text(
                    "试试更短的关键词，中文按两字一组检索",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        return
    }
    LazyColumn(Modifier.fillMaxSize()) {
        items(results, key = { it.hit.id }) { row ->
            val m = row.hit
            com.infoagent.ui.design.AppCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 3.dp)
                    .animateItem()
                    .combinedClickable(onClick = { onOpen(m) }, onLongClick = {}),
                shape = com.infoagent.ui.design.Radius.sheet,
            ) {
                Column(Modifier.padding(12.dp)) {
                    Text(
                        "${m.peerName} · ${TimeFormat.listTime(m.ts)}",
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
    val who = when {
        m.direction == "OUT" -> "我"
        m.sender.isNotBlank() -> m.sender
        else -> m.peerName
    }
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
private fun ImportDialog(onDismiss: () -> Unit, onImport: (String) -> Unit) {
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("手动导入消息") },
        text = {
            Column {
                Text(
                    "每行一条，格式「名字: 内容」；没有名字前缀的行会归到上一条的会话。",
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    modifier = Modifier.fillMaxWidth().height(180.dp),
                    placeholder = { Text("王总: 明天下午三点开会\n妈妈: 周末回家吃饭") },
                )
            }
        },
        confirmButton = { TextButton(onClick = { onImport(text) }) { Text("导入") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}







