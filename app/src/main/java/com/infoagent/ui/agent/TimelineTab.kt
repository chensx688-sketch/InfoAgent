package com.infoagent.ui.agent
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.ui.platform.testTag

import com.infoagent.ui.design.LiquidTextButton
import com.infoagent.ui.design.LiquidButton
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.interaction.MutableInteractionSource
import com.infoagent.ui.design.liquidFinish
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.TextButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.platform.LocalLifecycleOwner
import com.infoagent.agent.model.Brief
import com.infoagent.ui.design.WorkspaceMessage
import com.infoagent.ui.design.WorkspaceSectionHeading
import com.infoagent.ui.design.Motion
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 简报时间轴：一天一条轴，每条是「上一次到现在」的增量片段。
 *
 * 折叠态只保留三件事——**几点、说了什么、能不能点开**；区间/tokens/触发方式这些
 * 「看着专业但每天看四遍就烦」的信息全部下沉到展开态。首屏因此能一眼读出最新一条的结论。
 */
@Composable
fun TimelineTab(
    vm: AgentViewModel,
    initialSliceId: Long? = null,
    onOpenSettings: () -> Unit = {},
    onOpenSearch: (() -> Unit)? = null,
    onOpenBriefMemo: ((Long) -> Unit)? = null,
    onOpenRefs: ((List<Long>) -> Unit)? = null,
) {
    val date by vm.selectedDate.collectAsState()
    val slices by vm.slices.collectAsState()
    val generating by vm.generating.collectAsState()
    val error by vm.sliceError.collectAsState()
    val usage by vm.usage.collectAsState()
    val metrics by vm.metrics.collectAsState()
    val freshness by vm.freshness.collectAsState()
    val context = androidx.compose.ui.platform.LocalContext.current
    val listState = rememberLazyListState()
    // 「现在」指示线：每分钟更新一次（不能再 remember(slices) 僵住）
    val nowMinutes by produceState(initialValue = nowMinutesOfDay()) {
        while (true) {
            value = nowMinutesOfDay()
            kotlinx.coroutines.delay(60_000L)
        }
    }

    // P2-2：后台 Worker 生成后回到页面，剩余次数/新鲜度要立刻同步
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                vm.refreshUsage()
                vm.loadFreshness()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val daySlices = remember(date, slices) { slices.filter { it.bizDate == date } }
    val isToday = date == com.infoagent.data.util.DayBoundary.today()
    val memoFlow = remember(date, isToday) {
        if (isToday) vm.openBriefMemos(date)
        else kotlinx.coroutines.flow.flowOf(emptyList<com.infoagent.data.db.MemoItemEntity>())
    }
    val currentMemos by memoFlow.collectAsState(initial = null)
    var memoFeedback by remember(date) { mutableStateOf<String?>(null) }
    val memoActionScope = androidx.compose.runtime.rememberCoroutineScope()
    var suggestionDraft by remember(date) { mutableStateOf<BriefSuggestionDraft?>(null) }
    var suggestionBusy by remember(date) { mutableStateOf(false) }
    var suggestionError by remember(date) { mutableStateOf<String?>(null) }
    suggestionDraft?.let { draft ->
        com.infoagent.ui.memos.MemoEditorDialog(
            title = "转为待办", text = draft.text, time = "", showTime = false,
            busy = suggestionBusy, feedback = suggestionError,
            saveNote = "保存后可从这条建议打开待办。关联仅保留在本机，不关联消息、不设置提醒。",
            onDismiss = { if (!suggestionBusy) suggestionDraft = null },
            onConfirm = { text, _ ->
                if (!suggestionBusy) {
                    suggestionBusy = true
                    suggestionError = null
                    memoActionScope.launch {
                        try {
                            if (vm.saveSuggestionMemo(draft, text) != null) {
                                suggestionDraft = null
                                memoFeedback = "已添加待办"
                            } else suggestionError = "建议已变化或已被转为待办，未保存本次编辑。请关闭后查看。"
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            suggestionError = "没有保存，原稿还在，可以重试。"
                        } finally {
                            suggestionBusy = false
                        }
                    }
                }
            },
        )
    }
    val lead = TimelineSummary.latestSuccessful(daySlices)
    var expandedId by rememberSaveable(date) { mutableStateOf<Long?>(null) }
    var pendingTarget by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(initialSliceId) {
        if (initialSliceId != null) pendingTarget = initialSliceId
    }
    val paneActive = com.infoagent.ui.nav.LocalWorkspacePaneActive.current
    LaunchedEffect(daySlices, pendingTarget, paneActive) {
        if (!paneActive) return@LaunchedEffect
        val target = pendingTarget ?: return@LaunchedEffect
        val index = daySlices.indexOfFirst { it.id == target }
        if (index >= 0) {
            expandedId = target
            // The heading and state are constant rows, regardless of loading or failures.
            listState.animateScrollToItem(index + 2)
            pendingTarget = null
        }
    }

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize().testTag("brief-timeline-list"),
        contentPadding = PaddingValues(
            start = 20.dp, end = 20.dp, top = 8.dp,
            bottom = com.infoagent.ui.design.LocalDockInset.current + 16.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item("brief-overview") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                BriefDateAndAction(
                    date, isToday, generating,
                    onPrevious = { vm.shiftDate(-1) },
                    onNext = { vm.shiftDate(1) },
                    onToday = { vm.setDate(com.infoagent.data.util.DayBoundary.today()) },
                    onOrganize = vm::appendSlice,
                )
                lead?.let { entry ->
                    key(entry.id, entry.payloadJson) {
                        var conclusion by remember { mutableStateOf<String?>(null) }
                        LaunchedEffect(entry.id, entry.payloadJson) {
                            conclusion = withContext(Dispatchers.Default) { TimelineSummary.leadOf(vm.briefOf(entry)) }
                        }
                        val showEarlier = generating || error != null || daySlices.lastOrNull()?.id != entry.id
                        Surface(modifier = Modifier.fillMaxWidth().testTag("brief-lead-conclusion"),
                            shape = RoundedCornerShape(20.dp),
                            color = MaterialTheme.colorScheme.surfaceContainer,
                        ) {
                            Column(Modifier.padding(start = 16.dp, top = 14.dp, end = 16.dp, bottom = 6.dp),
                                verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                Text(if (showEarlier) "上次成功整理" else "最新结论",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(conclusion?.ifBlank { TimelineSummary.fallback(entry) } ?: "正在读取结论…",
                                    style = MaterialTheme.typography.titleMedium.copy(fontSize = 19.sp, lineHeight = 24.sp),
                                    maxLines = 3, overflow = TextOverflow.Ellipsis)
                                TextButton(modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                                    onClick = {
                                        pendingTarget = entry.id
                                        vm.markRead(entry.id)
                                    }) { Text("展开依据与原话") }
                            }
                        }
                    }
                }
            }
        }
        item("timeline-heading-and-state") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val shownError = error
                if (shownError != null) {
                    val modelError = isModelSetupIssue(shownError)
                    WorkspaceMessage(
                        title = when {
                            modelError -> "需要检查模型配置"
                            com.infoagent.remind.isNoBriefContentReason(shownError) -> "没有新的内容可整理"
                            "额度已用完" in shownError -> "今天的整理额度已用完"
                            "请求过于频繁" in shownError -> "服务暂时限流"
                            else -> "未生成本次简报"
                        },
                        body = shownError,
                        actionLabel = if (modelError) "设置模型" else "知道了",
                        onAction = {
                            vm.dismissSliceError()
                            if (modelError) onOpenSettings()
                        },
                    )
                }
                freshness?.let { f ->
                    if (isToday && (!f.listenerOn || !f.connected || daySlices.isEmpty())) {
                        FreshnessStrip(
                            freshness = f,
                            onGrant = { com.infoagent.capture.NotificationAccess.openSettings(context) },
                            onReconnect = { com.infoagent.capture.NotifyCaptureService.requestRebind(context) },
                        )
                    }
                }
                onOpenSearch?.let { open ->
                    TextButton(onClick = open, modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)) {
                        Text("联网查一下")
                    }
                }
                if (daySlices.isNotEmpty()) {
                    WorkspaceSectionHeading("简报条目", detail = summaryOf(daySlices).ifBlank { null })
                }
                when {
                    generating -> com.infoagent.ui.design.AppSkeleton(lines = 2, label = "正在生成本次简报…")
                    daySlices.isEmpty() && shownError == null -> WorkspaceMessage(
                        title = if (isToday) "今天还没有简报" else "这一天没有简报",
                        body = if (isToday && freshness?.listenerOn == true && freshness?.connected == true) {
                            "生成后，重要结论和原话入口会出现在这里。"
                        } else if (isToday && freshness == null) {
                            "正在检查消息采集状态。"
                        } else if (isToday) {
                            "可查看消息采集状态，或点上方「立即整理」。"
                        } else "可用上方箭头查看其他日期。",
                    )
                }
            }
        }
        itemsIndexed(daySlices, key = { _, slice -> slice.id }) { index, slice ->
            val expanded = expandedId == slice.id
            val (detail, rereadFeedback) = key(slice.id, slice.createdAt, slice.payloadJson, slice.state, expanded) {
                var feedbackAttempt by remember { mutableIntStateOf(0) }
                var read by remember { mutableStateOf<SliceDetail?>(null) }
                LaunchedEffect(feedbackAttempt) {
                    if (feedbackAttempt > 0) read = read?.copy(voteReceipts = null, voteReadPending = true)
                    read = if (expanded && slice.state == "OK") {
                        val brief = withContext(Dispatchers.Default) { vm.briefOf(slice) }
                        SliceDetail(brief, slice.payloadJson?.let { vm.recommendationReceipts(slice.id, it, slice.createdAt) })
                    } else null
                }
                val retry: () -> Unit = { feedbackAttempt += 1 }
                read to retry
            }
            val summary by produceState(
                TimelineSummary.fallback(slice), slice.id, slice.payloadJson, slice.state, slice.newCount,
            ) {
                value = if (slice.state == "OK") {
                    withContext(Dispatchers.Default) { vm.sliceSummary(slice) }
                } else TimelineSummary.fallback(slice)
            }
            val linked = if (expanded && slice.state == "OK" && onOpenBriefMemo != null) {
                key(slice.id, slice.createdAt, slice.payloadJson) {
                    val links by remember(vm) { vm.suggestionLinks(slice) }.collectAsState(initial = null)
                    links
                }
            } else Result.success(emptyMap())
            SliceRow(
                linkedSuggestions = linked,
                onOpenBriefMemo = onOpenBriefMemo,
                slice = slice,
                expanded = expanded,
                brief = detail?.brief,
                loadingDetails = detail == null,
                summary = summary,
                followup = vm.followup,
                first = index == 0,
                last = index == daySlices.lastIndex,
                metrics = metrics,
                nowMinutes = nowMinutes,
                voteReceipts = detail?.voteReceipts.orEmpty(),
                onRetryFeedback = rereadFeedback.takeIf {
                    detail?.brief != null && detail.voteReceipts == null && !detail.voteReadPending
                },
                onVote = slice.payloadJson?.takeIf { isToday && detail?.voteReceipts != null }?.let { payload ->
                    val sendVote: suspend (Int, Boolean) -> String = { voteIndex, up ->
                        vm.voteRecommendation(slice.id, payload, slice.createdAt, voteIndex, up)
                    }
                    sendVote
                },
                onToggle = {
                    expandedId = if (expanded) null else slice.id
                    if (!expanded) vm.markRead(slice.id)
                },
                onRetry = { vm.retrySlice(slice.id) },
                retryEnabled = !generating,
                onOpenSettings = onOpenSettings,
                onOpenRefs = onOpenRefs,
                liveMemos = currentMemos.takeIf { isToday },
                memoFeedback = memoFeedback,
                onDraftSuggestion = slice.payloadJson?.takeIf { slice.state == "OK" }?.let { payload ->
                    val open: (Int) -> Unit = { index ->
                        if (!suggestionBusy && suggestionDraft == null) {
                            suggestionBusy = true
                            memoFeedback = null
                            suggestionError = null
                            memoActionScope.launch {
                                try {
                                    suggestionDraft = vm.prepareSuggestionMemo(slice.id, payload, index, slice.createdAt)
                                    if (suggestionDraft == null) memoFeedback = "建议已变化，请刷新简报"
                                } catch (e: kotlinx.coroutines.CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    memoFeedback = "无法读取这项建议，请重试"
                                } finally {
                                    suggestionBusy = false
                                }
                            }
                        }
                    }
                    open
                },
                onCompleteMemo = if (isToday) { id, createdAt ->
                    memoActionScope.launch {
                        memoFeedback = try {
                            if (vm.completeBriefMemo(id, date, createdAt)) "已完成这项待办" else "待办状态已变化"
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            "无法核对待办状态，请到备忘查看"
                        }
                    }
                } else null,
            )
        }
        if (isToday) {
            item("usage") {
                var showUsage by rememberSaveable { mutableStateOf(false) }
                Column {
                    LiquidTextButton(modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp), onClick = { showUsage = !showUsage }) {
                        Text(if (showUsage) "收起用量与安排" else "查看用量与安排")
                    }
                    if (showUsage) {
                        Text("手动剩 ${usage.manualRemaining} 次 · 自动剩 ${usage.briefRemaining} 次")
                        Text("估算成本 ${"%.4f".format(usage.todayCost)} · 下次自动：${nextAutoText(context)}")
                    }
                }
            }
        }
    }
}

@Composable
private fun BriefDateAndAction(
    date: String, isToday: Boolean, busy: Boolean,
    onPrevious: () -> Unit, onNext: () -> Unit, onToday: () -> Unit, onOrganize: () -> Unit,
) {
    var dateMenu by rememberSaveable { mutableStateOf(false) }
    val compactDate = remember(date) {
        val day = java.time.LocalDate.parse(date)
        "${day.monthValue}月${day.dayOfMonth}日"
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f)) {
            TextButton(
                onClick = { dateMenu = true },
                modifier = Modifier.sizeIn(minHeight = 48.dp).testTag("brief-date-control"),
            ) {
                Text(compactDate, style = MaterialTheme.typography.titleMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Icon(Icons.Outlined.ExpandMore, contentDescription = "选择简报日期", Modifier.size(18.dp))
            }
            DropdownMenu(expanded = dateMenu, onDismissRequest = { dateMenu = false }) {
                DropdownMenuItem(text = { Text("前一天") }, onClick = { dateMenu = false; onPrevious() })
                DropdownMenuItem(text = { Text("后一天") }, enabled = !isToday,
                    onClick = { dateMenu = false; onNext() })
                if (!isToday) DropdownMenuItem(text = { Text("回到今天") },
                    onClick = { dateMenu = false; onToday() })
            }
        }
        if (isToday) {
            LiquidButton(
                modifier = Modifier.sizeIn(minHeight = 48.dp).testTag("brief-organize-now"),
                onClick = onOrganize, enabled = !busy,
            ) {
                Text(if (busy) "正在整理…" else "立即整理", maxLines = 1)
            }
        }
    }
}

internal fun isModelSetupIssue(message: String): Boolean {
    val normalized = message.lowercase()
    return "凭证" in message || "api key" in normalized || "apikey" in normalized ||
        "模型未配置" in message || "未配置模型" in message ||
        ("配置" in message && "api" in normalized)
}

private data class SliceDetail(
    val brief: Brief?,
    val voteReceipts: Map<Int, String>?,
    val voteReadPending: Boolean = false,
)

/** 时间轴竖线 + 节点：一条轴串起当天的片段，比一排孤立的圆点更能表达「增量」 */
@Composable
private fun TimelineRail(first: Boolean, last: Boolean, nodeColor: Color, filled: Boolean) {
    androidx.compose.foundation.Canvas(Modifier.width(20.dp).height(48.dp)) {
        val x = 7.dp.toPx()
        val cy = 20.dp.toPx()
        val line = Color(0x33888888)
        if (!first) drawLine(line, Offset(x, 0f), Offset(x, cy), strokeWidth = 2f * density)
        if (!last) drawLine(line, Offset(x, cy), Offset(x, size.height), strokeWidth = 2f * density)
        if (filled) {
            drawCircle(nodeColor, radius = 4.dp.toPx(), center = Offset(x, cy))
        } else {
            drawCircle(nodeColor, radius = 4.dp.toPx(), center = Offset(x, cy), style = androidx.compose.ui.graphics.drawscope.Stroke(1.5f * density))
        }
    }
}

/**
 * 一条片段：折叠态 = 时间 + 一句话 + 箭头；展开态才补区间/tokens/触发方式与正文。
 */
@Composable
private fun SliceRow(
    slice: com.infoagent.data.db.BriefSliceEntity,
    expanded: Boolean,
    brief: Brief?,
    loadingDetails: Boolean,
    summary: String,
    followup: BriefFollowup,
    first: Boolean,
    last: Boolean,
    metrics: com.infoagent.data.repo.DayMetrics?,
    nowMinutes: Int?,
    onVote: (suspend (Int, Boolean) -> String)?,
    voteReceipts: Map<Int, String>,
    onRetryFeedback: (() -> Unit)?,
    onToggle: () -> Unit,
    onRetry: () -> Unit,
    retryEnabled: Boolean,
    onOpenSettings: () -> Unit,
    onOpenRefs: ((List<Long>) -> Unit)? = null,
    liveMemos: List<com.infoagent.data.db.MemoItemEntity>? = null,
    memoFeedback: String? = null,
    onCompleteMemo: ((Long, Long) -> Unit)? = null,
    linkedSuggestions: Result<Map<Int, Long>>?,
    onOpenBriefMemo: ((Long) -> Unit)?,
    onDraftSuggestion: ((Int) -> Unit)? = null,
) {
    val failed = slice.state == "FAILED"
    val skipped = slice.state == "SKIPPED"
    val ok = slice.state == "OK"
    val unread = slice.readAt == null
    val nodeColor = when {
        failed -> MaterialTheme.colorScheme.error
        skipped -> MaterialTheme.colorScheme.outline
        unread -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.outlineVariant
    }
    val chevron by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = Motion.expand(),
        label = "chevron",
    )

    Row(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 2.dp),
    ) {
        TimelineRail(first = first, last = last, nodeColor = nodeColor, filled = unread || failed)
        Column(
            Modifier
                .weight(1f)
                .padding(top = 2.dp, bottom = 4.dp, end = 4.dp),
        ) {
            val toggleInteraction = remember { MutableInteractionSource() }
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(
                    interactionSource = toggleInteraction, indication = null,
                    onClickLabel = if (expanded) "收起简报" else "展开简报",
                    role = androidx.compose.ui.semantics.Role.Button, onClick = onToggle,
                ).padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    clock(slice.toTs),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    summary,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (ok && slice.newCount > 0 && !expanded) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "+${slice.newCount}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.width(8.dp))
                Box(Modifier.size(32.dp).liquidFinish(toggleInteraction, compactDepth = true),
                    contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.ExpandMore, contentDescription = null, modifier = Modifier.size(18.dp).rotate(chevron))
                }
            }
            if (expanded) {
                Text(
                    "${clock(slice.fromTs)}–${clock(slice.toTs)} · ${triggerLabel(slice.trigger)}"
                        + " · ${slice.tokensIn + slice.tokensOut} tokens"
                        + (if (ok && slice.newCount > 0) " · 新增 ${slice.newCount} 条" else ""),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp, bottom = 6.dp),
                )
                if (failed || (skipped && slice.error != null)) {
                    Text(
                        slice.error ?: "生成失败",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (slice.error?.let(::isModelSetupIssue) == true) {
                        LiquidTextButton(modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp), onClick = onOpenSettings) { Text("设置模型") }
                    }
                }
                if (ok && brief != null) {
                    key(slice.id, slice.createdAt, slice.payloadJson) {
                        SliceFollowupButton(slice, TimelineSummary.of(brief), followup)
                    }
                    // 新版可视化：树状图（谁在说）→ 时间带（什么时候）→ 曲线图（节奏）→ 行动
                    if (onRetryFeedback != null && brief.recommendations.isNotEmpty()) {
                        WorkspaceMessage(
                            title = "暂时读不到反馈",
                            body = "之前的选择没有被改动。请重试读取后再反馈。",
                            actionLabel = "重读反馈",
                            onAction = onRetryFeedback,
                        )
                    }
                    BriefRichView(
                        brief = brief,
                        metrics = metrics,
                        nowMinutes = nowMinutes,
                        onVote = onVote,
                        voteReceipts = voteReceipts,
                        onOpenRefs = onOpenRefs,
                        liveMemos = liveMemos,
                        memoFeedback = memoFeedback,
                        onCompleteMemo = onCompleteMemo,
                        linkedSuggestions = linkedSuggestions,
                        onOpenBriefMemo = onOpenBriefMemo,
                        onDraftSuggestion = onDraftSuggestion,
                    )
                }
                if (ok && loadingDetails) com.infoagent.ui.design.AppSkeleton(lines = 2, label = "正在读取简报…")
                if (ok && !loadingDetails && brief == null) {
                    Text(
                        "这一条的内容解析失败，可重试或查看通知里的纯文本。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    // P3-8④：解析失败但 state=OK 时也要能重试
                    LiquidTextButton(modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp), onClick = onRetry, enabled = retryEnabled) { Text("重试") }
                }
            }
            if (failed) {
                LiquidTextButton(modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp), onClick = onRetry, enabled = retryEnabled) { Text("重试这段") }
            }
            if (!last) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
    }
}

private fun summaryOf(slices: List<com.infoagent.data.db.BriefSliceEntity>): String {
    val ok = slices.filter { it.state == "OK" }
    if (ok.isEmpty()) return ""
    val points = ok.sumOf { it.newCount }
    return "共 ${ok.size} 条片段 · 读了 $points 条新消息"
}

private fun triggerLabel(trigger: String): String = when (trigger) {
    "MORNING" -> "自动 · 上午"
    "AFTERNOON" -> "自动 · 下午"
    "EVENING" -> "自动 · 晚间"
    else -> "手动"
}

private fun nowMinutesOfDay(): Int = java.time.LocalTime.now().let { it.hour * 60 + it.minute }

private fun clock(ts: Long): String =
    java.time.Instant.ofEpochMilli(ts).atZone(java.time.ZoneId.systemDefault())
        .toLocalTime().toString().take(5)

private fun nextAutoText(context: android.content.Context): String {
    val now = java.time.LocalTime.now()
    // P3-8③：跟随设置里的三段时点，不再写死 10:00/13:30/22:00
    val slots = com.infoagent.remind.BriefingPrefs.slots(context)
        .map { java.time.LocalTime.of(it.hour, it.minute) }
        .sorted()
    if (slots.isEmpty()) return "—"
    val next = slots.firstOrNull { it.isAfter(now) } ?: slots.first()
    val prefix = if (next.isAfter(now)) "" else "明天 "
    return "$prefix${"%02d:%02d".format(next.hour, next.minute)}"
}

/**
 * 数据新鲜度条：直接回答「为什么简报里没有新东西」。
 * 三种状态分开显示——没授权 / 授权了但服务没绑上 / 有服务但确实没新通知，
 * 用户不会再把「采不到」误当成「AI 总结得不对」。
 */
@Composable
private fun FreshnessStrip(
    freshness: com.infoagent.data.repo.Freshness,
    onGrant: () -> Unit,
    onReconnect: () -> Unit,
) {
    val blocked = !freshness.listenerOn || !freshness.connected
    Surface(
        color = if (blocked) {
            MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f)
        } else {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
        },
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    if (!freshness.listenerOn) "通知使用权未开启" else freshness.summary(),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (blocked) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "今日收集 ${freshness.todayCount} 条" +
                        (freshness.lastIngestAt?.let { " · 最近更新 ${clock(it)}" } ?: ""),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (!freshness.listenerOn) {
                LiquidTextButton(modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp), onClick = onGrant) { Text("去开启", style = MaterialTheme.typography.labelSmall) }
            } else if (!freshness.connected) {
                LiquidTextButton(modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp), onClick = onReconnect) { Text("重新连接", style = MaterialTheme.typography.labelSmall) }
            }
        }
    }
}
