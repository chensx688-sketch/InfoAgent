package com.infoagent.ui.messages

import com.infoagent.ui.design.liquidAction

import com.infoagent.ui.design.LiquidTextButton
import com.infoagent.ui.design.LiquidIconButton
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
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Search
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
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
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.List
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.HorizontalDivider
import androidx.compose.ui.graphics.luminance
import com.infoagent.ui.design.Motion
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.runtime.derivedStateOf

@Composable
internal fun MessageDetail(
    vm: MessagesViewModel,
    peerId: String,
    peerName: String,
    point: String?,
    isGroup: Boolean,
    onBack: () -> Unit,
    onToast: (String) -> Unit,
    onCopy: (String) -> Unit,
    onFlag: (WechatMessageEntity, Long) -> Unit = { _, _ -> },
    onTodo: (WechatMessageEntity) -> Unit = {},
    anchorMessageId: Long? = null,
    appSource: String? = null,
    origin: String? = null,
) {
    val reduceMotion = com.infoagent.ui.design.rememberReduceMotion()
    var viewingAnchor by rememberSaveable(peerId, appSource, origin, anchorMessageId) {
        mutableStateOf(anchorMessageId != null)
    }
    val activeAnchor = anchorMessageId.takeIf { viewingAnchor }
    val loadedMessages: List<WechatMessageEntity>? by androidx.compose.runtime.key(peerId, appSource, origin, activeAnchor) {
        remember { vm.messages(peerId, appSource, origin, activeAnchor) }.collectAsState(initial = null)
    }
    val messages = loadedMessages.orEmpty()
    val mayOpenLatest = origin == "notification" && appSource in setOf("wechat", "qq")
    val color = avatarColor(peerName)
    val listState = rememberLazyListState()
    // 只在「离开底部」这个布尔值变化时重组，而不是每滚动一帧都重组
    val showJumpToLatest by remember { derivedStateOf { listState.firstVisibleItemIndex > 2 } }
    val scope = rememberCoroutineScope()
    var pendingCopy by remember(peerId, appSource, origin) { mutableStateOf<DayCopyConfirmation?>(null) }
    val scopeKey = Triple(peerId, appSource, origin)
    val currentScope by androidx.compose.runtime.rememberUpdatedState(scopeKey)
    var copyBusy by remember(peerId, appSource, origin) { mutableStateOf(false) }
    val canReadWholeDay = origin == "notification" && appSource in setOf("wechat", "qq")

    // 会话内搜索：命中高亮 + 命中计数 + 上/下跳（档案型应用的刚需，比翻聊天记录快得多）
    var searchOpen by rememberSaveable(peerId) { mutableStateOf(false) }
    var localQuery by rememberSaveable(peerId) { mutableStateOf("") }
    var cursor by remember(peerId) { mutableIntStateOf(0) }
    val haptic = LocalHapticFeedback.current

    // 会话被误标成单聊时：不同发送者、或正文里 ≥2 个人名前缀，就按群聊渲染
    val effectiveGroup = remember(messages, isGroup, peerName) {
        isGroup || com.infoagent.data.util.MessageSanitizer.looksLikeGroup(
            peerName = peerName,
            senders = messages.filter { it.direction != "OUT" }.map { it.sender },
            contents = messages.map { it.content },
        )
    }

    // 历史数据可能带着微信自带的 `[N条]` 前缀（迁移前入库），渲染前再兜底清洗一次
    val displayMessages = remember(messages, effectiveGroup) {
        messages.map { m ->
            val cleaned = com.infoagent.data.util.MessageSanitizer.clean(m.peerName, m.sender, m.content, effectiveGroup)
            if (cleaned.sender != null || cleaned.content != m.content) {
                m.copy(content = if (cleaned.sender == null) cleaned.content else m.content)
            } else {
                m
            }
        }
    }

    // 分组规则在 ChatRows 里（有测试）；这里只负责把「时间升序的行」反过来喂给 reverseLayout
    val rows = remember(displayMessages, effectiveGroup) { ChatRows.build(displayMessages, effectiveGroup, showInboundSpeaker = true).asReversed() }
    // 消息 id → 行下标（用于把命中项滚到眼前；reverseLayout 下下标是反的，直接用这份映射）
    val rowIndexOf = remember(rows) {
        rows.mapIndexedNotNull { index, row -> (row as? ChatRow.Msg)?.let { it.message.id to index } }.toMap()
    }
    val anchoredRow = activeAnchor?.let(rowIndexOf::get)
    var anchorHandled by remember(peerId, activeAnchor) { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(activeAnchor, anchoredRow) {
        if (anchoredRow != null && !anchorHandled) {
            // Exact source ID, never jump to a matching surname or repeated text.
            listState.scrollToItem(anchoredRow)
            anchorHandled = true
        }
    }
    // 命中：按时间升序排，跳转时「下一条」符合直觉
    val hits = remember(displayMessages, localQuery) {
        val q = localQuery.trim()
        if (q.isEmpty()) emptyList()
        else displayMessages.filter { it.recalled == 0L && it.content.contains(q, ignoreCase = true) }.map { it.id }
    }
    // 搜索打开时把当前命中滚到眼前
    androidx.compose.runtime.LaunchedEffect(hits, cursor) {
        val id = hits.getOrNull(cursor) ?: return@LaunchedEffect
        rowIndexOf[id]?.let { listState.animateScrollToItem(it) }
    }
    val paneActive = com.infoagent.ui.nav.LocalWorkspacePaneActive.current
    val summary = remember(displayMessages, loadedMessages == null, paneActive) {
        val last = displayMessages.maxByOrNull { it.ts }
        when {
            last != null -> "已加载 ${displayMessages.size} 条 · 最近 ${TimeFormat.clock(last.ts)}"
            !paneActive -> ""
            loadedMessages == null -> "正在读取聊天…"
            else -> "还没有消息"
        }
    }
    var pointExpanded by remember(point) { mutableStateOf(false) }

    pendingCopy?.let { preview ->
        androidx.compose.material3.AlertDialog(
            title = { Text("复制前确认") },
            text = {
                val counted = if (preview.verifiedScope) "本机当天共有 ${preview.count} 条" else "当前已显示 ${preview.count} 条"
                Text("$counted。超过单次复制上限，这次只复制前段。")
            },
            onDismissRequest = { if (!copyBusy) pendingCopy = null },
            confirmButton = {
                LiquidTextButton(enabled = !copyBusy, onClick = {
                    if (!copyBusy) {
                        copyBusy = true
                        scope.launch {
                            try {
                                val current = vm.copyDayText(preview.selection)
                                if (currentScope != scopeKey || pendingCopy !== preview) return@launch
                                pendingCopy = null
                                if (current.text.isBlank()) onToast("没有仍可复制的消息")
                                else {
                                    onCopy(current.text)
                                    onToast(when {
                                        current.limited -> "已复制最新前段，不是整天"
                                        current.verifiedScope -> "已复制 ${current.count} 条仍在本机的当天消息"
                                        else -> "已复制仍可见的原选消息"
                                    })
                                }
                            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                            catch (_: Exception) { onToast("未能读取待复制内容，请重试") }
                            finally { copyBusy = false }
                        }
                    }
                }) { Text("复制前段") }
            },
            dismissButton = { LiquidTextButton(enabled = !copyBusy, onClick = { pendingCopy = null }) { Text("取消") } },
        )
    }
    ConversationViewport { compactSearch ->
        Row(
            Modifier.fillMaxWidth().padding(start = 4.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LiquidIconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
            }
            Box(
                Modifier.size(32.dp).background(color.copy(alpha = 0.18f), RoundedCornerShape(10.dp)),
                contentAlignment = Alignment.Center,
            ) { Text(peerName.take(1), color = color, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge) }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    peerName,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    historySourceLabel(appSource, origin) + " · " + summary,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            LiquidIconButton(onClick = {
                searchOpen = !searchOpen
                if (!searchOpen) {
                    localQuery = ""
                    cursor = 0
                }
            }) {
                Icon(
                    Icons.Outlined.Search,
                    contentDescription = if (searchOpen) "关闭搜索" else "在会话内搜索",
                    tint = if (searchOpen) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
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
            ConversationSearchControls(
                query = localQuery, onQueryChange = { localQuery = it; cursor = 0 },
                hitCount = hits.size, cursor = cursor,
                onPrevious = { if (hits.isNotEmpty()) cursor = (cursor - 1 + hits.size) % hits.size },
                onNext = { if (hits.isNotEmpty()) cursor = (cursor + 1) % hits.size },
                compactHeight = compactSearch,
            )
        }
        if (activeAnchor != null) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                Text(
                    when {
                        loadedMessages == null -> "正在定位原消息…"
                        anchoredRow == null -> "这条原消息已不可用"
                        mayOpenLatest -> "正在查看这条消息附近的记录"
                        else -> "仅显示这条原消息"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
                if (mayOpenLatest) {
                    LiquidTextButton(onClick = {
                        viewingAnchor = false
                        localQuery = ""
                        cursor = 0
                        listState.requestScrollToItem(0)
                    }) { Text("返回最新消息") }
                }
            }
        }
        // 今日要点：一行灰底小字，点一下展开——不再用主色块跟气泡抢视线
        if (!point.isNullOrBlank() && !(compactSearch && searchOpen)) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
            ) {
                Row(
                    Modifier.clickable { pointExpanded = !pointExpanded }.padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "今日要点",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        point,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = if (pointExpanded) 8 else 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
        Box(Modifier.fillMaxSize()) {
            // 滚动时顶部浮一个日期胶囊：长会话里判断"这是哪天"不用再往上翻分隔线
            val floatingDay by remember {
                derivedStateOf {
                    val row = rows.getOrNull(listState.firstVisibleItemIndex)
                    (row as? ChatRow.Msg)?.let { TimeFormat.dayLabel(it.message.ts) }.orEmpty()
                }
            }
            if (floatingDay.isNotBlank() && listState.firstVisibleItemIndex > 0) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f),
                    modifier = Modifier.align(Alignment.TopCenter).padding(top = 6.dp),
                ) {
                    Text(
                        floatingDay,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                    )
                }
            }
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), reverseLayout = true) {
                itemsIndexed(rows, key = { index, row ->
                    if (row is ChatRow.Msg) "message-" + row.message.id else "separator-" + index
                }) { _, row ->
                    when (row) {
                        is ChatRow.Separator -> TimeSeparator(row, canReadWholeDay) {
                            if (!copyBusy) {
                                copyBusy = true
                                scope.launch {
                                    try {
                                        val day = row.localDate
                                        val selected = vm.selectDayForCopy(displayMessages, day, peerId, appSource, origin, peerName)
                                        if (selected == null) {
                                            onToast("无法确认复制日期")
                                            return@launch
                                        }
                                        val result = vm.copyDayText(selected)
                                        if (currentScope != scopeKey) return@launch
                                        when {
                                            result.text.isEmpty() -> onToast("这一天没有可复制的消息")
                                            result.limited -> pendingCopy = DayCopyConfirmation(selected, result.count, result.verifiedScope)
                                            else -> {
                                                onCopy(result.text)
                                                onToast(if (result.verifiedScope) "已复制 $day 的 ${result.count} 条本机消息" else "已复制当前已显示的消息")
                                            }
                                        }
                                    } catch (e: kotlinx.coroutines.CancellationException) {
                                        throw e
                                    } catch (_: Exception) {
                                        onToast("未能读取待复制内容，请重试")
                                    } finally {
                                        copyBusy = false
                                    }
                                }
                            }
                        }
                        is ChatRow.Msg -> MessageBubble(
                            message = row.message,
                            pos = row.pos,
                            showSender = row.showSender,
                            highlight = localQuery.trim(),
                            readLocalHint = vm::manualActionRelevance,
                            onLongPress = { haptic.performHapticFeedback(HapticFeedbackType.LongPress) },
                            onCopy = {
                                scope.launch {
                                    try {
                                        val current = vm.copyableOriginal(row.message.id)
                                        if (current == null) onToast("原话已撤回或删除")
                                        else { onCopy(current.content); onToast("已复制") }
                                    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                                    catch (_: Exception) { onToast("未能读取待复制内容，请重试") }
                                }
                            },
                            onDelete = { vm.deleteMessage(row.message.id, onToast) },
                            onFlag = { m, flag ->
                                onFlag(m, flag)
                                onToast(
                                    if ((m.flagged and flag) != 0L) "已取消标记"
                                    else if (flag == 1L) "已标为重要 ⭐" else "已加进稍后看 📌",
                                )
                            },
                            onTodo = { m ->
                                onTodo(m)
                            },
                        )
                    }
                }
                // 分页加载更早的消息（反向列表里放在末尾 = 视觉最上方）
                if (activeAnchor == null && messages.size >= vm.pageSize(peerId) && vm.pageSize(peerId) < MessagesViewModel.MAX_PAGE_SIZE) {
                    item {
                        LiquidTextButton(onClick = { vm.loadMore(peerId) }, modifier = Modifier.fillMaxWidth()) {
                            Text("加载更早的消息")
                        }
                    }
                }
            }
            // 翻到上面去了才浮出「回到最新」，平时不占地方；进出带一点缩放，才不像凭空冒出来
            androidx.compose.animation.AnimatedVisibility(
                visible = showJumpToLatest && activeAnchor == null,
                enter = fadeIn(if (reduceMotion) Motion.snap() else Motion.enter) +
                    if (reduceMotion) {
                        EnterTransition.None
                    } else {
                        androidx.compose.animation.scaleIn(Motion.enter, initialScale = 0.94f)
                    },
                exit = fadeOut(if (reduceMotion) Motion.snap() else Motion.exit) +
                    if (reduceMotion) {
                        ExitTransition.None
                    } else {
                        androidx.compose.animation.scaleOut(Motion.exit, targetScale = 0.94f)
                    },
                modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
            ) {
                LiquidIconButton(onClick = { scope.launch { listState.animateScrollToItem(0) } }) {
                    Icon(
                        Icons.Outlined.KeyboardArrowDown,
                        contentDescription = "回到最新",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
        }
    }
}

/** 时间分隔：只留一行小字，没有胶囊底色，重量要明显轻于气泡 */
@Composable
private fun TimeSeparator(row: ChatRow.Separator, wholeDay: Boolean, onCopyDay: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = 16.dp, bottom = 4.dp)
            .clickable(onClick = onCopyDay),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            listOfNotNull(row.day, row.time).joinToString(" "),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
        )
        // 点一下就把这天整段复制走（看不见的入口等于没有）
        Spacer(Modifier.width(6.dp))
        Icon(
            Icons.Outlined.ContentCopy,
            contentDescription = if (wholeDay) "复制本机当天消息" else "复制当天已显示消息",
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
            modifier = Modifier.size(11.dp),
        )
    }
}

/** 只有一簇的最后一条带"尾巴"（收紧一个角），其余都是完整圆角——看起来才是一整段 */
private fun bubbleShape(isOut: Boolean, pos: ChatRow.Pos): RoundedCornerShape {
    val tail = pos == ChatRow.Pos.LAST || pos == ChatRow.Pos.SINGLE
    return if (isOut) {
        RoundedCornerShape(18.dp, 18.dp, if (tail) 6.dp else 18.dp, 18.dp)
    } else {
        RoundedCornerShape(18.dp, 18.dp, 18.dp, if (tail) 6.dp else 18.dp)
    }
}

private data class DayCopyConfirmation(
    val selection: MessagesViewModel.DayCopySelection,
    val count: Int,
    val verifiedScope: Boolean,
)

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun MessageBubble(
    message: WechatMessageEntity,
    pos: ChatRow.Pos,
    showSender: Boolean,
    highlight: String = "",
    onLongPress: () -> Unit = {},
    onCopy: () -> Unit,
    onDelete: () -> Unit,
    onFlag: (WechatMessageEntity, Long) -> Unit = { _, _ -> },
    readLocalHint: (suspend (Long) -> String?)? = null,
    onTodo: (WechatMessageEntity) -> Unit = {},
) {
    // 撤回：整条换成一行动作说明，不留读不清的空泡
    if (message.recalled != 0L) {
        Box(Modifier.fillMaxWidth().padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
            Text(
                if (message.direction == "OUT") "你撤回了一条消息" else "对方撤回了一条消息",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
            )
        }
        return
    }

    var menu by remember { mutableStateOf(false) }
    val isOut = message.direction == "OUT"
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    // 气泡也是玻璃：自己发的染一点强调色，收到的在深色用白 6%、浅色用白 85% 玻璃底
    val bubbleColor = if (isOut) {
        MaterialTheme.colorScheme.primary.copy(alpha = if (dark) 0.16f else 0.14f)
    } else {
        if (dark) Color.White.copy(alpha = 0.055f) else Color.White.copy(alpha = 0.85f)
    }
    val maxBubble = (LocalConfiguration.current.screenWidthDp * 0.78f).coerceAtMost(320f).dp
    val typeLabel = ChatRows.typeLabel(message.msgType)

    Row(
        Modifier.fillMaxWidth().padding(
            start = 12.dp,
            end = 12.dp,
            top = if (pos == ChatRow.Pos.FIRST || pos == ChatRow.Pos.SINGLE) 8.dp else 2.dp,
            bottom = if (pos == ChatRow.Pos.LAST || pos == ChatRow.Pos.SINGLE) 6.dp else 2.dp,
        ),
        horizontalArrangement = if (isOut) Arrangement.End else Arrangement.Start,
    ) {
        Column(horizontalAlignment = if (isOut) Alignment.End else Alignment.Start) {
            if (showSender) {
                Text(
                    MessageTranscript.speakerOf(message),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 4.dp, bottom = 2.dp),
                )
            }
            Box {
                Surface(
                    shape = bubbleShape(isOut, pos),
                    color = bubbleColor,
                    modifier = Modifier
                        .widthIn(max = maxBubble)
                        .combinedClickable(
                            onClick = {},
                            onLongClick = {
                                onLongPress()
                                menu = true
                            },
                        ),
                ) {
                    Column(Modifier.padding(horizontal = 13.dp, vertical = 9.dp)) {
                        if (typeLabel != null) {
                            Text(
                                typeLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(bottom = 2.dp),
                            )
                        }
                        when {
                            message.content.isNotBlank() -> Text(
                                text = highlighted(message.content, highlight),
                                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp, lineHeight = 21.sp),
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            typeLabel == null -> Text(
                                "（空消息）",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        // 标过的消息在气泡角上留个记号，回头扫一眼就知道哪句是重要的
                        if (message.flagged != 0L) {
                            Text(
                                when (message.flagged) { 1L -> "⭐ 重要"; 2L -> "📌 稍后看"; else -> "⭐ 重要 · 📌 稍后看" },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f),
                                modifier = Modifier.padding(top = 2.dp),
                            )
                        }
                    }
                }
                if (menu) {
                    var localHint by remember(message.id, message.content) { mutableStateOf<String?>(null) }
                    LaunchedEffect(message.id, message.content) {
                        localHint = try {
                            readLocalHint?.invoke(message.id)
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            null
                        }
                    }
                    ModalBottomSheet(onDismissRequest = { menu = false }) {
                        // 先给上下文（谁·什么时候），再给动作：长按是为了「对这句话做点什么」，不是改设置
                        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 18.dp)) {
                            Column(Modifier.padding(horizontal = 20.dp)) {
                                Text(
                                    listOfNotNull(
                                        MessageTranscript.speakerOf(message),
                                        TimeFormat.clock(message.ts),
                                    ).joinToString(" · "),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    message.content.ifBlank { "（空消息）" },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(top = 4.dp),
                                )
                            }
                            localHint?.let { hint ->
                                Text(
                                    hint,
                                    modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Column(Modifier.padding(top = 8.dp, bottom = 24.dp)) {
                                // 快捷反应排：长按一句话最常见的三个念头，一步到位（不用先想「用哪个功能」）
                                FlowRow(
                                    Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    ReactionPill("⭐ 重要", active = (message.flagged and 1L) != 0L) {
                                        menu = false
                                        onFlag(message, 1L)
                                    }
                                    ReactionPill("📌 稍后看", active = (message.flagged and 2L) != 0L) {
                                        menu = false
                                        onFlag(message, 2L)
                                    }
                                }
                                SheetAction("转为待办", Icons.AutoMirrored.Outlined.List) {
                                    menu = false
                                    onTodo(message)
                                }
                                SheetAction("复制这条", Icons.Outlined.ContentCopy) {
                                    menu = false
                                    onCopy()
                                }
                                Spacer(Modifier.height(12.dp))
                                androidx.compose.material3.HorizontalDivider(Modifier.padding(horizontal = 20.dp))
                                Spacer(Modifier.height(8.dp))
                                SheetAction("移到回收站", Icons.Outlined.Delete, danger = true) {
                                    menu = false
                                    onDelete()
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 命中的词用主题色垫底 + 加粗：不引入新颜色，深色浅色都稳 */
private fun highlighted(content: String, query: String): androidx.compose.ui.text.AnnotatedString {
    val q = query.trim()
    if (q.isEmpty()) return androidx.compose.ui.text.AnnotatedString(content)
    return buildAnnotatedString {
        var start = 0
        while (true) {
            val i = content.indexOf(q, start, ignoreCase = true)
            if (i < 0) {
                append(content.substring(start))
                break
            }
            append(content.substring(start, i))
            withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(content.substring(i, i + q.length)) }
            start = i + q.length
        }
    }
}

/** 快捷反应药丸：选中态用主题色垫底，一眼看出「这句已经标过了」 */
@Composable
private fun ReactionPill(label: String, active: Boolean, onClick: () -> Unit) {
    com.infoagent.ui.design.LiquidFilterChip(selected = active, onClick = onClick, label = {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
        )
    })
}

/** 底部动作面板的一行：图标 + 文案 + 整行可点 */
@Composable
private fun SheetAction(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    danger: Boolean = false,
    onClick: () -> Unit,
) {
    val tint = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 3.dp)
            .heightIn(min = 48.dp)
            .liquidAction(onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(14.dp))
        Text(label, color = tint, style = MaterialTheme.typography.bodyMedium)
    }
}



/** Use actual post-insets layout height, not a screen-size heuristic, to leave room for matching messages. */
@Composable
internal fun ConversationViewport(content: @Composable ColumnScope.(compactSearch: Boolean) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val largeText = LocalDensity.current.fontScale >= 1.25f
        val compactSearch = maxHeight < (if (largeText) 285.dp else 250.dp)
        Column(Modifier.fillMaxSize()) { content(compactSearch) }
    }
}

@Composable
internal fun ConversationSearchControls(
    query: String, onQueryChange: (String) -> Unit, hitCount: Int, cursor: Int,
    onPrevious: () -> Unit, onNext: () -> Unit, compactHeight: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val resultIndex = if (hitCount > 0) cursor.coerceIn(0, hitCount - 1) + 1 else 0
    val announcedResult = if (hitCount == 0) "未找到" else "第 $resultIndex 条，共 $hitCount 条"
    val inset = if (compactHeight) 4.dp else 12.dp
    val inlineThreshold = if (LocalDensity.current.fontScale >= 1.25f) 400.dp else 340.dp
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = inset)) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            // Keep the very same field node in both arrangements. Reparenting it when the
            // keyboard resizes the viewport would drop focus and can close the keyboard again.
            val inline = compactHeight && maxWidth >= inlineThreshold
            Layout(modifier = Modifier.fillMaxWidth(), content = {
                OutlinedTextField(
                    value = query, onValueChange = onQueryChange, modifier = Modifier.fillMaxWidth(),
                    singleLine = true, label = { Text("本会话内搜索") },
                    shape = RoundedCornerShape(16.dp),
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        imeAction = androidx.compose.ui.text.input.ImeAction.Search,
                    ),
                    keyboardActions = androidx.compose.foundation.text.KeyboardActions(
                        onSearch = { defaultKeyboardAction(androidx.compose.ui.text.input.ImeAction.Done) },
                    ),
                )
                if (query.isNotBlank()) Row(
                    horizontalArrangement = if (inline) Arrangement.spacedBy(8.dp) else Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(if (inline && hitCount > 0) "$resultIndex/$hitCount" else announcedResult,
                        modifier = (if (inline) Modifier else Modifier.weight(1f)).clearAndSetSemantics {
                            contentDescription = announcedResult
                            liveRegion = LiveRegionMode.Polite
                        },
                        style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                    if (hitCount > 0) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        LiquidIconButton(modifier = Modifier.size(48.dp), onClick = onPrevious) {
                            Icon(Icons.Outlined.KeyboardArrowUp, contentDescription = "上一条命中")
                        }
                        LiquidIconButton(modifier = Modifier.size(48.dp), onClick = onNext) {
                            Icon(Icons.Outlined.KeyboardArrowDown, contentDescription = "下一条命中")
                        }
                    }
                }
            }) { slots, c ->
                val width = if (c.hasBoundedWidth) c.maxWidth else maxOf(c.minWidth, 480.dp.roundToPx())
                val controls = slots.getOrNull(1)
                val gap = if (controls == null) 0 else when {
                    inline -> 8.dp.roundToPx()
                    compactHeight -> 4.dp.roundToPx()
                    else -> 10.dp.roundToPx()
                }
                val side = if (inline) controls?.measure(Constraints(maxWidth = width / 2, maxHeight = c.maxHeight)) else null
                val inputWidth = (width - if (side != null) side.width + gap else 0).coerceAtLeast(0)
                val input = slots[0].measure(Constraints(minWidth = inputWidth, maxWidth = inputWidth, maxHeight = c.maxHeight))
                val below = if (!inline) controls?.measure(Constraints(minWidth = width, maxWidth = width,
                    maxHeight = if (c.hasBoundedHeight) (c.maxHeight - input.height - gap).coerceAtLeast(0)
                    else Constraints.Infinity)) else null
                val height = (if (side != null) maxOf(input.height, side.height)
                    else input.height + (below?.let { gap + it.height } ?: 0)).coerceIn(c.minHeight, c.maxHeight)
                layout(width, height) {
                    if (side != null) {
                        input.placeRelative(0, (height - input.height) / 2)
                        side.placeRelative(input.width + gap, (height - side.height) / 2)
                    } else {
                        input.placeRelative(0, 0)
                        below?.placeRelative(0, input.height + gap)
                    }
                }
            }
        }
        HorizontalDivider(Modifier.padding(top = if (compactHeight) 5.dp else 12.dp), color = colors.outlineVariant)
    }
}
