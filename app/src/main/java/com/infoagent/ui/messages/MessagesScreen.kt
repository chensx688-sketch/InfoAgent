package com.infoagent.ui.messages

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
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
import com.infoagent.ui.util.TimeFormat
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
    val context = LocalContext.current
    // 界面上必须能看见版本号：不然装了哪一版全靠猜
    val versionName = remember {
        runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull() ?: ""
    }
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val conversations by vm.conversations.collectAsState(initial = emptyList())
    val capture by vm.capture.collectAsState()
    val convPoints by vm.convPoints.collectAsState()
    val focusPeers by vm.focusPeers.collectAsState()

    androidx.compose.runtime.LaunchedEffect(Unit) {
        vm.refreshCaptureState()
        vm.refreshBriefPoints()
        vm.ensureCaptureBound()
        // 页面可见时每 5 秒刷新一次真实绑定状态与今日入库数
        while (true) {
            kotlinx.coroutines.delay(5_000)
            vm.refreshCaptureState()
        }
    }

    var granted by remember { mutableStateOf(vm.permissionGranted()) }
    var selectedPeer by rememberSaveable { mutableStateOf<String?>(null) }
    // 切 Tab 再回来要保住搜索态（配合 MainActivity 的 SaveableStateHolder）
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var searchResults by remember { mutableStateOf<List<SearchHit>>(emptyList()) }
    // 会话列表的快速筛选：关注 / 群聊 就是简报里最常翻的两类，省得在百来个会话里找
    var filter by rememberSaveable { mutableStateOf(ConvFilter.All.name) }
    var importOpen by remember { mutableStateOf(false) }
    var toast by remember { mutableStateOf<String?>(null) }

    val selectedName = conversations.firstOrNull { it.peerId == selectedPeer }?.name ?: selectedPeer.orEmpty()

    Column(Modifier.fillMaxSize()) {
        AnimatedVisibility(visible = !granted, enter = fadeIn(), exit = fadeOut()) {
            com.infoagent.ui.design.AppCard(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                containerColor = MaterialTheme.colorScheme.errorContainer,
                shape = com.infoagent.ui.design.Radius.sheet,
            ) {
                Column(Modifier.padding(14.dp)) {
                    Text("还没开启通知使用权", fontWeight = FontWeight.SemiBold)
                    Text(
                        "开启后微信/QQ 新消息会自动静默入库，不会打扰你。",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                    Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { com.infoagent.capture.NotificationAccess.openSettings(context) }) {
                            Text("去开启")
                        }
                        TextButton(onClick = { granted = vm.permissionGranted() }) { Text("已开启，刷新") }
                    }
                }
            }
        }

        CaptureStatusCard(
            permission = capture.permission,
            connected = capture.serviceBound,
            rebinding = capture.rebinding,
            todayCount = capture.todayCount,
            lastIngestAt = capture.lastIngestAt,
            lastOutcome = capture.lastOutcome,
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
                text = if (selectedPeer != null) selectedName else "全部会话",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                versionName,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                modifier = Modifier.padding(end = 4.dp),
            )
            IconButton(onClick = {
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
            enter = fadeIn(),
            exit = fadeOut(),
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

        AnimatedVisibility(visible = searchOpen, enter = fadeIn() + slideInVertically { -it / 3 }) {
            OutlinedTextField(
                value = query,
                onValueChange = { q ->
                    query = q
                    scope.launch { searchResults = vm.searchWithContext(q) }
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
                onTodo = { m -> vm.turnIntoTodo(m) },
            )
            conversations.isEmpty() -> EmptyConversations(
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
                    LazyColumn(Modifier.fillMaxSize()) {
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
                vm.importText(text) { n ->
                    toast = if (n > 0) "已导入 $n 条消息" else "没有解析到有效消息（格式：名字: 内容）"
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
    lastOutcome: String,
    onRebind: () -> Unit,
    onOpenSettings: () -> Unit,
    keepAlive: Boolean = false,
    message: String? = null,
    onStartCapture: () -> Unit = {},
    onStopKeepAlive: () -> Unit = {},
) {
    val normal = permission && connected && !rebinding && message == null
    // 正常态默认收成一行，异常态默认展开：异常必须被看见，但不必用大红块砸脸
    var details by rememberSaveable { mutableStateOf(false) }
    val tone = when {
        !permission -> MaterialTheme.colorScheme.error
        message != null -> com.infoagent.ui.theme.WarnAmber
        connected -> com.infoagent.ui.theme.SuccessGreen
        else -> MaterialTheme.colorScheme.error
    }
    val title = when {
        !permission -> "通知使用权未开启"
        message != null -> "采集异常"
        connected -> "采集正常"
        else -> "监听已断开"
    }

    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        // 状态胶囊：一行、有玻璃、低对比。异常时只把圆点和文字换成柔和橙红
        com.infoagent.ui.design.GlassPill(
            modifier = Modifier.fillMaxWidth(),
            strong = !normal,
            onClick = { details = !details },
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                com.infoagent.ui.design.StatusDot(if (normal) com.infoagent.ui.theme.SuccessGreen else tone, size = 7.dp)
                Spacer(Modifier.width(9.dp))
                Text(
                    title,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (normal) MaterialTheme.colorScheme.onSurfaceVariant else tone,
                )
                Spacer(Modifier.weight(1f))
                Text(
                    "今日 $todayCount",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                )
                Icon(
                    if (details) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    contentDescription = if (details) "收起采集详情" else "展开采集详情",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                    modifier = Modifier.size(16.dp),
                )
            }
        }
        androidx.compose.animation.AnimatedVisibility(
            visible = details,
            enter = androidx.compose.animation.fadeIn() + androidx.compose.animation.expandVertically(),
            exit = androidx.compose.animation.fadeOut() + androidx.compose.animation.shrinkVertically(),
        ) {
            com.infoagent.ui.design.GlassSurface(
                modifier = Modifier.fillMaxWidth(),
                shape = com.infoagent.ui.design.Radius.card,
                strong = true,
            ) {
                Column(
                    Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "最近入库 " + (if (lastIngestAt > 0L) TimeFormat.listTime(lastIngestAt) else "—"),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.weight(1f))
                        Text(
                            "事件 " + lastOutcome.ifBlank { "—" },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        // 主操作留在最左，但降级为玻璃幽灵按钮：状态条不该比内容更重
                        com.infoagent.ui.design.GhostPill(
                            text = when {
                                rebinding -> "正在启动…"
                                keepAlive -> "停止保活"
                                else -> "启动后台采集"
                            },
                            onClick = { if (keepAlive) onStopKeepAlive() else onStartCapture() },
                        )
                        com.infoagent.ui.design.GhostPill(
                            text = if (rebinding) "重连中…" else "立即重连",
                            onClick = onRebind,
                        )
                        Spacer(Modifier.weight(1f))
                        com.infoagent.ui.design.InlineAction("设置", onClick = onOpenSettings)
                    }
                    message?.let {
                        Text(
                            it,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (connected) MaterialTheme.colorScheme.primary else tone,
                        )
                    }
                    if (permission && !connected && !rebinding && message == null) {
                        Text(
                            "若点「启动后台采集」仍无效：到通知使用权设置里把本应用关掉再打开即可恢复。",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}
@Composable
private fun EmptyConversations(
    onEnableCapture: () -> Unit,
    onImport: () -> Unit,
) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.widthIn(max = 300.dp),
        ) {
            // 主视觉：一颗安静发光的玻璃球（含接触阴影），不是扁平剪贴板图标
            com.infoagent.ui.design.GlowOrb(size = 104.dp)
            Spacer(Modifier.height(20.dp))
            Text(
                "还没有消息",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "消息只留在本机。开启通知使用权自动收，或者先粘一段微信聊天记录试试。",
                style = MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            // 层级：主操作是近白实心药丸，次操作是玻璃描边——不再两个一样重的按钮并排
            Row(
                Modifier.padding(top = 22.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                com.infoagent.ui.design.PrimaryPill(text = "开启通知权限", onClick = onEnableCapture)
                com.infoagent.ui.design.GhostPill(text = "粘贴导入", onClick = onImport)
            }
            Text(
                "通知使用权只读取微信/QQ 通知正文，不会上传。",
                style = MaterialTheme.typography.labelSmall,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                modifier = Modifier.padding(top = 16.dp),
            )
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
                Modifier.size(42.dp).background(color.copy(alpha = 0.18f), RoundedCornerShape(14.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Text(conv.name.take(1), color = color, fontWeight = FontWeight.Bold)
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
                // 第三段：今日要点（没有要点就退回条数）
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



