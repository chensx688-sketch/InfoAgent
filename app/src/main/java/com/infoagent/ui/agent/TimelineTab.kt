package com.infoagent.ui.agent

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.graphics.luminance
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowForward
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.platform.LocalLifecycleOwner
import com.infoagent.agent.model.Brief
import com.infoagent.ui.design.Motion
import com.infoagent.ui.design.pressScale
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

    // 切 Tab 再回来要记住展开在哪一条（配合 MainActivity 的 SaveableStateHolder）
    var expandedId by rememberSaveable { mutableStateOf<Long?>(null) }
    // P3-8①：默认展开只做一次，用户手动收起后不再被列表刷新弹回
    var autoExpanded by rememberSaveable(date) { mutableStateOf(false) }
    LaunchedEffect(slices, date) {
        if (!autoExpanded && slices.isNotEmpty()) {
            expandedId = slices.lastOrNull { it.state == "OK" }?.id ?: slices.lastOrNull()?.id
            autoExpanded = true
        }
    }
    // P0：深链目标变化时也要响应（页面已打开时点通知不能丢）
    var pendingTarget by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(initialSliceId) {
        if (initialSliceId != null) pendingTarget = initialSliceId
    }
    LaunchedEffect(slices, pendingTarget) {
        val target = pendingTarget ?: return@LaunchedEffect
        val index = slices.indexOfFirst { it.id == target }
        if (index >= 0) {
            expandedId = target
            listState.animateScrollToItem(index + if (generating) 1 else 0)
            pendingTarget = null
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            DateHeader(
                date = date,
                summary = summaryOf(slices),
                onPrev = { vm.shiftDate(-1) },
                onNext = { vm.shiftDate(1) },
                nextAuto = if (date == com.infoagent.data.util.DayBoundary.today()) {
                    "下次自动：${nextAutoText(context)}"
                } else {
                    null
                },
            )
            var showUsage by rememberSaveable { mutableStateOf(false) }
            if (date == com.infoagent.data.util.DayBoundary.today()) {
                Text(
                    if (showUsage) "手动剩 ${usage.manualRemaining} 次 · 自动剩 ${usage.briefRemaining} 次 · 估算成本 ${"%.4f".format(usage.todayCost)}"
                    else "查看今日用量 ›",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.clickable { showUsage = !showUsage }.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            error?.let {
                com.infoagent.ui.design.AppErrorBar(
                    message = it,
                    actionLabel = if ("API" in it || "凭证" in it) "设置模型" else "知道了",
                    onAction = {
                        vm.dismissSliceError()
                        if ("API" in it || "凭证" in it) onOpenSettings()
                    },
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
            }

            // 数据新鲜度：简报「没跟上最新消息」时，先让用户知道卡在哪一环
            freshness?.let { f ->
                FreshnessStrip(
                    freshness = f,
                    onGrant = { com.infoagent.capture.NotificationAccess.openSettings(context) },
                    onReconnect = { com.infoagent.capture.NotifyCaptureService.requestRebind(context) },
                )
            }

            if (slices.isEmpty() && !generating) {
                val autoSlots = remember(context) {
                    runCatching {
                        com.infoagent.remind.BriefingPrefs.slots(context).joinToString(" / ") {
                            "%02d:%02d".format(it.hour, it.minute)
                        }
                    }.getOrDefault("")
                }
                EmptyDay(
                    isToday = date == com.infoagent.data.util.DayBoundary.today(),
                    autoTimes = autoSlots,
                    onAppend = vm::appendSlice,
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.weight(1f),
                    // 底部留出悬浮条的高度，最后一条不会被挡
                    contentPadding = PaddingValues(start = 12.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    if (generating) {
                        item("generating") {
                            Row(Modifier.fillMaxWidth()) {
                                TimelineRail(first = true, last = false, nodeColor = MaterialTheme.colorScheme.primary, filled = true)
                                Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                                    Text(
                                        "正在生成本次增量…",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    com.infoagent.ui.design.AppSkeleton(lines = 2)
                                }
                            }
                        }
                    }
                    itemsIndexed(slices, key = { _, slice -> slice.id }) { index, slice ->
                        val expanded = expandedId == slice.id
                        // P1-3：JSON 解析放到 Default 线程并按内容缓存，重组/滚动不再重复解析。
                        // 这里用 remember + LaunchedEffect 而不是 produceState：后者在「折叠置空、
                        // 展开再解析」的写法上会被 lint 判为 ProduceStateDoesNotAssignValue（误报），
                        // 两者语义一致，选不会被误判的那个。
                        val briefState = remember(slice.id, slice.payloadJson, expanded) {
                            mutableStateOf<Brief?>(null)
                        }
                        LaunchedEffect(slice.id, slice.payloadJson, expanded) {
                            briefState.value = if (expanded) {
                                withContext(Dispatchers.Default) { vm.briefOf(slice) }
                            } else {
                                null
                            }
                        }
                        val brief = briefState.value
                        // 折叠行的一句话：同样在后台算，首帧先显示状态兜底文案
                        val summary by produceState(
                            initialValue = TimelineSummary.fallback(slice),
                            slice.id, slice.payloadJson, slice.state, slice.newCount,
                        ) {
                            value = withContext(Dispatchers.Default) { vm.sliceSummary(slice) }
                        }
                        SliceRow(
                            slice = slice,
                            expanded = expanded,
                            brief = brief,
                            summary = summary,
                            first = index == 0 && !generating,
                            last = index == slices.lastIndex,
                            metrics = metrics,
                            nowMinutes = nowMinutes,
                            onVote = { voteIndex, refs, up -> vm.voteRecommendation(voteIndex, refs, up, slice.id) },
                            onToggle = {
                                expandedId = if (expandedId == slice.id) null else slice.id
                                if (expandedId == slice.id) vm.markRead(slice.id)
                            },
                            onRetry = { vm.retrySlice(slice.id) },
                            onOpenRefs = onOpenRefs,
                        )
                    }
                }
            }
        }

        // 生成入口固定在底部（空态时不显示，空态自己带按钮）
        if (slices.isNotEmpty() && date == com.infoagent.data.util.DayBoundary.today()) {
            AppendBar(
                count = slices.size,
                lastText = slices.lastOrNull()?.let { clock(it.toTs) }.orEmpty(),
                generating = generating,
                onAppend = vm::appendSlice,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
    }
}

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
    summary: String,
    first: Boolean,
    last: Boolean,
    metrics: com.infoagent.data.repo.DayMetrics?,
    nowMinutes: Int?,
    onVote: (Int, List<Long>, Boolean) -> Unit,
    onToggle: () -> Unit,
    onRetry: () -> Unit,
    onOpenRefs: ((List<Long>) -> Unit)? = null,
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

    val cardShape = com.infoagent.ui.design.Radius.card
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 5.dp)
            .clip(cardShape)
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .clickable(onClick = onToggle),
    ) {
        TimelineRail(first = first, last = last, nodeColor = nodeColor, filled = unread || failed)
        Column(
            Modifier
                .weight(1f)
                .padding(top = 14.dp, bottom = 14.dp, end = 8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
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
                    maxLines = 1,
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
                Icon(
                    Icons.Outlined.ExpandMore,
                    contentDescription = if (expanded) "收起" else "展开",
                    modifier = Modifier.size(18.dp).rotate(chevron),
                )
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
                if (failed) {
                    Text(
                        slice.error ?: "生成失败",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    TextButton(onClick = onRetry, modifier = Modifier.padding(start = 0.dp)) { Text("重试") }
                }
                if (ok && brief != null) {
                    // 新版可视化：树状图（谁在说）→ 时间带（什么时候）→ 曲线图（节奏）→ 行动
                    BriefRichView(
                        brief = brief,
                        metrics = metrics,
                        nowMinutes = nowMinutes,
                        onVote = onVote,
                        onOpenRefs = onOpenRefs,
                    )
                }
                if (ok && brief == null) {
                    Text(
                        "这一条的内容解析失败，可重试或查看通知里的纯文本。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    // P3-8④：解析失败但 state=OK 时也要能重试
                    TextButton(onClick = onRetry, modifier = Modifier.padding(start = 0.dp)) { Text("重试") }
                }
            }
        }
    }
}

/** 底部固定生成入口：不再藏在列表最后一行 */
@Composable
private fun AppendBar(
    count: Int,
    lastText: String,
    generating: Boolean,
    onAppend: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = remember { MutableInteractionSource() }
    Surface(
        modifier = modifier
            .padding(horizontal = 24.dp, vertical = 8.dp)
            .fillMaxWidth()
            .pressScale(interaction)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = !generating,
                onClick = onAppend,
            ),
        shape = com.infoagent.ui.design.Radius.pill,
        color = MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.96f),
        shadowElevation = 4.dp,
    ) {
        Row(
            Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Outlined.AutoAwesome,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    if (generating) "正在生成…" else "现在补一份",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    "今日 $count 条片段" + if (lastText.isNotBlank()) " · 最近 $lastText" else "",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (!generating) {
                Box(
                    Modifier
                        .size(22.dp)
                        .background(MaterialTheme.colorScheme.primary, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Filled.ArrowForward,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                        tint = MaterialTheme.colorScheme.onPrimary,
                    )
                }
            }
        }
    }
}

@Composable
private fun DateHeader(
    date: String,
    summary: String,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    nextAuto: String?,
) {
    val today = com.infoagent.data.util.DayBoundary.today()
    val label = when (date) {
        today -> "今天"
        java.time.LocalDate.parse(today).minusDays(1).toString() -> "昨天"
        else -> date
    }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onPrev) { Icon(Icons.Filled.ArrowBack, contentDescription = "前一天") }
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                "$label · ${date.substring(5).replace("-", "月")}日",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            if (summary.isNotBlank()) {
                Text(summary, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            nextAuto?.let {
                Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        IconButton(
            onClick = onNext,
            enabled = date < today,
        ) { Icon(Icons.Filled.ArrowForward, contentDescription = "后一天") }
    }
}

@Composable
private fun EmptyDay(isToday: Boolean, autoTimes: String, onAppend: () -> Unit) {
    com.infoagent.ui.design.AppEmptyState(
        icon = Icons.Outlined.AutoAwesome,
        title = if (isToday) "今天还没有简报" else "这一天没有记录",
        description = if (isToday) "自动生成时间  " + autoTimes.ifBlank { "未设置" } else "",
        modifier = Modifier.fillMaxSize(),
        action = if (isToday) {
            {
                Button(onClick = onAppend) {
                    Icon(Icons.Outlined.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("生成简报")
                }
            }
        } else {
            null
        },
    )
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
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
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
                TextButton(onClick = onGrant) { Text("去开启", style = MaterialTheme.typography.labelSmall) }
            } else if (!freshness.connected) {
                TextButton(onClick = onReconnect) { Text("重新连接", style = MaterialTheme.typography.labelSmall) }
            }
        }
    }
}



