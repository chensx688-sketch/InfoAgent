package com.infoagent.ui.memos

import androidx.compose.foundation.verticalScroll

import com.infoagent.ui.design.LiquidTextButton
import com.infoagent.ui.design.LiquidIconButton
import com.infoagent.ui.design.LiquidButton
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.DragIndicator
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.infoagent.data.db.MemoItemEntity
import com.infoagent.ui.design.GlassPill
import com.infoagent.ui.design.GlassSurface
import com.infoagent.ui.design.Radius
import com.infoagent.ui.util.TimeFormat
import com.infoagent.ui.theme.AiGradientEnd
import com.infoagent.ui.theme.AiGradientStart
import com.infoagent.ui.theme.WeChatGreen

/**
 * 备忘页（FR-04/05）：今日进度卡 + 每日必做 + 临时事件。
 * - 拖动手柄实时排序（越过阈值立即换位）；
 * - 勾选有颜色/缩放动效；
 * - AI 条目带渐变徽标与来源芯片。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun MemosScreen(vm: MemosViewModel = viewModel()) {
    val daily by vm.daily.collectAsState(initial = emptyList())
    val stage by vm.stage.collectAsState(initial = emptyList())
    val temp by vm.temp.collectAsState(initial = emptyList())
    val facts by vm.facts.collectAsState(initial = emptyList())
    var showExpired by rememberSaveable { mutableStateOf(false) }
    // P4：已完成的默认折叠——一屏里最该看的是「还没做的」
    var showDailyDone by rememberSaveable { mutableStateOf(false) }
    var showStageDone by rememberSaveable { mutableStateOf(false) }
    var showTempDone by rememberSaveable { mutableStateOf(false) }

    var editorVisible by remember { mutableStateOf(false) }
    var editingKind by remember { mutableStateOf("TEMP") }
    var editingId by remember { mutableStateOf<Long?>(null) }
    var editingText by remember { mutableStateOf("") }
    var editingTime by remember { mutableStateOf("") }

    fun openEditor(kind: String, item: MemoItemEntity? = null) {
        editingKind = kind
        editingId = item?.id
        editingText = item?.text.orEmpty()
        editingTime = vm.timeText(item?.assignedTime)
        editorVisible = true
    }

    val dock = com.infoagent.ui.design.LocalDockInset.current
    val memoListState = androidx.compose.foundation.lazy.rememberLazyListState()
    var sourceItem by remember { mutableStateOf<MemoItemEntity?>(null) }
    sourceItem?.let { item ->
        var focus by remember(item.id) { mutableStateOf<com.infoagent.data.repo.RefFocus?>(null) }
        androidx.compose.runtime.LaunchedEffect(item.id) {
            focus = try {
                vm.sources(item)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                com.infoagent.data.repo.RefFocus("", emptyList(), 0, "读取原消息失败，请返回重试")
            }
        }
        Box(Modifier.fillMaxSize().padding(bottom = dock)) {
            com.infoagent.ui.agent.RefFocusScreen(
                focus ?: com.infoagent.data.repo.RefFocus("", emptyList(), 0, "正在读取原消息…"),
                onClose = { sourceItem = null },
            )
        }
        return
    }

    val doneCount = daily.count { it.done == 1L }

    Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), state = memoListState, contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = dock)) {
            item {
                TodayProgressCard(done = doneCount, total = daily.size, temp = temp.count { it.done == 0L })
            }
            item {
                SectionHeader(
                    title = "每日必做",
                    subtitle = if (daily.isEmpty()) "今天还没有安排" else "$doneCount / ${daily.size} 完成",
                    onAdd = { openEditor("DAILY") },
                )
            }
            if (daily.isEmpty()) {
                item { SectionEmpty("每天自动重置完成状态") }
            }
            run {
                // 已完成的沉到折叠行里：一屏最该看的是「还没做的」
                val pending = daily.filter { it.done != 1L }
                val done = daily.filter { it.done == 1L }
                itemsIndexed(pending, key = { _, item -> item.id }) { index, item ->
                    MemoRow(
                        item = item,
                        modifier = Modifier.animateItem(),
                        onToggle = { vm.toggle(item.id, it) },
                        onEdit = { openEditor("DAILY", item) },
                        onDelete = { vm.delete(item.id) },
                        onMoveUp = { vm.moveUp(item.id) },
                        onMoveDown = { vm.moveDown(item.id) },
                        onUpgrade = null,
                        onSource = { sourceItem = item },
                        timeLabel = vm.timeText(item.assignedTime),
                        onDragStep = { delta ->
                            if (delta < 0 && index > 0) vm.moveUp(item.id)
                            if (delta > 0 && index < pending.lastIndex) vm.moveDown(item.id)
                        },
                    )
                }
                if (done.isNotEmpty()) {
                    item(key = "daily-done-toggle") {
                        DoneToggle(count = done.size, expanded = showDailyDone) { showDailyDone = !showDailyDone }
                    }
                    if (showDailyDone) {
                        items(done, key = { it.id }) { item ->
                            MemoRow(
                                item = item,
                                onToggle = { vm.toggle(item.id, it) },
                                onEdit = { openEditor("DAILY", item) },
                                onDelete = { vm.delete(item.id) },
                                onMoveUp = {},
                                onMoveDown = {},
                                onUpgrade = null,
                                onSource = { sourceItem = item },
                                timeLabel = vm.timeText(item.assignedTime),
                                onDragStep = {},
                            )
                        }
                    }
                }
            }
            item {
                SectionHeader(
                    title = "阶段事件",
                    subtitle = if (stage.isEmpty()) "跨天保留，只能手动编辑/删除" else "共 ${stage.size} 条 · 不日清",
                    onAdd = { openEditor("STAGE") },
                )
            }
            if (stage.isEmpty()) {
                item { SectionEmpty("把跨天的任务放在这里") }
            }
            run {
                val pending = stage.filter { it.done != 1L }
                val done = stage.filter { it.done == 1L }
                itemsIndexed(pending, key = { _, item -> item.id }) { index, item ->
                    MemoRow(
                        item = item,
                        modifier = Modifier.animateItem(),
                        onToggle = { vm.toggle(item.id, it) },
                        onEdit = { openEditor("STAGE", item) },
                        onDelete = { vm.delete(item.id) },
                        onMoveUp = { vm.moveUp(item.id) },
                        onMoveDown = { vm.moveDown(item.id) },
                        onUpgrade = null,
                        onSource = { sourceItem = item },
                        timeLabel = vm.timeText(item.assignedTime),
                        onDragStep = { delta ->
                            if (delta < 0 && index > 0) vm.moveUp(item.id)
                            if (delta > 0 && index < pending.lastIndex) vm.moveDown(item.id)
                        },
                    )
                }
                if (done.isNotEmpty()) {
                    item(key = "stage-done-toggle") {
                        DoneToggle(count = done.size, expanded = showStageDone) { showStageDone = !showStageDone }
                    }
                    if (showStageDone) {
                        items(done, key = { it.id }) { item ->
                            MemoRow(
                                item = item,
                                onToggle = { vm.toggle(item.id, it) },
                                onEdit = { openEditor("STAGE", item) },
                                onDelete = { vm.delete(item.id) },
                                onMoveUp = {},
                                onMoveDown = {},
                                onUpgrade = null,
                                onSource = { sourceItem = item },
                                timeLabel = vm.timeText(item.assignedTime),
                                onDragStep = {},
                            )
                        }
                    }
                }
            }
            item {
                SectionHeader(
                    title = "临时事件",
                    subtitle = if (temp.isEmpty()) "随时记一笔" else "共 ${temp.size} 条",
                    onAdd = { openEditor("TEMP") },
                )
            }
            if (temp.isEmpty()) {
                item { SectionEmpty("临时事件不用排序，记下就行；也可以升级成每日必做") }
            }
            run {
                val pending = temp.filter { it.done != 1L }
                val done = temp.filter { it.done == 1L }
                itemsIndexed(pending, key = { _, item -> item.id }) { index, item ->
                    MemoRow(
                        item = item,
                        modifier = Modifier.animateItem(),
                        onToggle = { vm.toggle(item.id, it) },
                        onEdit = { openEditor("TEMP", item) },
                        onDelete = { vm.delete(item.id) },
                        onMoveUp = { vm.moveUp(item.id) },
                        onMoveDown = { vm.moveDown(item.id) },
                        onUpgrade = { vm.upgrade(item.id) },
                        onPromoteToStage = { vm.promoteToStage(item.id) },
                        onSource = { sourceItem = item },
                        timeLabel = vm.timeText(item.assignedTime),
                        onDragStep = { delta ->
                            if (delta < 0 && index > 0) vm.moveUp(item.id)
                            if (delta > 0 && index < pending.lastIndex) vm.moveDown(item.id)
                        },
                    )
                }
                if (done.isNotEmpty()) {
                    item(key = "temp-done-toggle") {
                        DoneToggle(count = done.size, expanded = showTempDone) { showTempDone = !showTempDone }
                    }
                    if (showTempDone) {
                        items(done, key = { it.id }) { item ->
                            MemoRow(
                                item = item,
                                onToggle = { vm.toggle(item.id, it) },
                                onEdit = { openEditor("TEMP", item) },
                                onDelete = { vm.delete(item.id) },
                                onMoveUp = {},
                                onMoveDown = {},
                                onUpgrade = null,
                                onSource = { sourceItem = item },
                                timeLabel = vm.timeText(item.assignedTime),
                                onDragStep = {},
                            )
                        }
                    }
                }
            }
            // ---- 长期记忆（DB v6：只增 + 时间有效性）----
            item {
                val active = facts.count { it.validTo == null && it.status != "DISMISSED" }
                SectionHeaderPlain(
                    title = "长期记忆",
                    subtitle = if (active == 0) "AI 从消息里记下的稳定事实会出现在这里" else "$active 条有效 · 生成简报时会带上",
                )
            }
            run {
                val active = facts.filter { it.validTo == null && it.status != "DISMISSED" }
                if (active.isEmpty()) {
                    item { SectionEmpty("给简报中的建议反馈，帮助助理了解你的偏好。") }
                }
                items(active, key = { "m-${it.id}" }) { fact ->
                    MemoryRow(
                        fact = fact,
                        onExpire = { vm.expireFact(fact.id) },
                        onUp = { vm.feedbackFact(fact.id, true) },
                        onDown = { vm.feedbackFact(fact.id, false) },
                    )
                }
            }
            run {
                val expired = facts.filter { it.validTo != null }
                if (expired.isNotEmpty()) {
                    item {
                        Text(
                            if (showExpired) "已过期 ${expired.size} 条 · 收起" else "已过期 ${expired.size} 条 · 展开",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showExpired = !showExpired }
                                .padding(horizontal = 20.dp, vertical = 10.dp),
                        )
                    }
                    if (showExpired) {
                        items(expired, key = { "e-${it.id}" }) { fact ->
                            MemoryRow(
                                fact = fact,
                                expired = true,
                                onExpire = { vm.restoreFact(fact.id) },
                                onUp = { vm.feedbackFact(fact.id, true) },
                                onDown = { vm.feedbackFact(fact.id, false) },
                            )
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(28.dp)) }
        }
    }

    if (editorVisible) {
        MemoEditorDialog(
            title = when {
                editingId == null && editingKind == "DAILY" -> "新增每日必做"
                editingId == null && editingKind == "STAGE" -> "新增阶段事件"
                editingId == null -> "新增临时事件"
                else -> "编辑"
            },
            text = editingText,
            time = editingTime,
            onDismiss = { editorVisible = false },
            onConfirm = { text, timeText ->
                val ts = vm.parseTime(timeText)
                if (editingId == null) vm.add(editingKind, text, ts) else vm.update(editingId!!, text, ts)
                editorVisible = false
            },
        )
    }
}

@Composable
private fun TodayProgressCard(done: Int, total: Int, temp: Int) {
    val ratio = if (total == 0) 0f else done.toFloat() / total
    val animatedRatio by animateFloatAsState(ratio, spring(stiffness = 300f), label = "ratio")
    com.infoagent.ui.design.AppCard(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth().padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(76.dp), contentAlignment = Alignment.Center) {
                androidx.compose.material3.CircularProgressIndicator(
                    progress = { animatedRatio }, modifier = Modifier.fillMaxSize(), strokeWidth = 7.dp,
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                    strokeCap = androidx.compose.ui.graphics.StrokeCap.Round,
                )
                Text("$done/$total", style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold, maxLines = 1)
            }
            Spacer(Modifier.width(18.dp))
            Column(Modifier.weight(1f)) {
                Text(when {
                    total == 0 -> "安排今天"
                    done == total -> "今日必做已完成"
                    else -> "还剩 ${total - done} 件必做"
                }, style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(5.dp))
                Text(if (temp == 0) "暂无临时待办" else "另有 $temp 件临时待办",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun SectionHeader(title: String, subtitle: String, onAdd: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(subtitle, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        LiquidIconButton(onClick = onAdd) {
            Icon(
                    Icons.Outlined.Add,
                    contentDescription = "添加",
                    tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

@Composable
private fun SectionEmpty(hint: String) {
    Box(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp)) {
        Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** 已完成折叠行：默认收起，只报一个数，点一下才展开 */
@Composable
private fun DoneToggle(count: Int, expanded: Boolean, onToggle: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            if (expanded) "已完成 $count 条 · 收起" else "已完成 $count 条 · 展开",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.weight(1f))
        Icon(
            if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MemoRow(
    item: MemoItemEntity,
    modifier: Modifier = Modifier,
    onToggle: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onUpgrade: (() -> Unit)?,
    onPromoteToStage: (() -> Unit)? = null,
    onSource: () -> Unit,
    timeLabel: String,
    onDragStep: (Int) -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    var dragging by remember { mutableStateOf(false) }
    val density = LocalDensity.current
    val stepPx = with(density) { 64.dp.toPx() }
    val done = item.done == 1L
    val textColor by animateColorAsState(
        targetValue = if (done) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
        label = "textColor",
    )
    val scale by animateFloatAsState(
        targetValue = if (done) 0.985f else 1f,
        animationSpec = spring(stiffness = 500f, dampingRatio = Spring.DampingRatioMediumBouncy),
        label = "scale",
    )

    com.infoagent.ui.design.AppCard(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 3.dp)
            .graphicsLayer {
                translationY = dragOffset
                scaleX = scale
                scaleY = scale
                alpha = if (dragging) 0.92f else 1f
            }
            .combinedClickable(onClick = { onEdit() }, onLongClick = { menu = true }),
        shape = RoundedCornerShape(16.dp),
    ) {
        Row(Modifier.padding(start = 6.dp, end = 6.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = done, onCheckedChange = onToggle, modifier = Modifier.size(48.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    item.text,
                    style = MaterialTheme.typography.bodyLarge,
                    textDecoration = if (done) TextDecoration.LineThrough else null,
                    color = textColor,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (timeLabel.isNotEmpty()) {
                        Icon(Icons.Outlined.Schedule, contentDescription = null, modifier = Modifier.size(13.dp))
                        Spacer(Modifier.width(3.dp))
                        Text(timeLabel, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(8.dp))
                    }
                    if (item.origin == "AI") AiBadge()
                    if (item.sourceConv != null) {
                        Spacer(Modifier.width(6.dp))
                        SourceChip(item.sourceApp ?: "wechat", item.sourceConv, onSource)
                    }
                }
            }
            // 拖动手柄：向上/向下越过阈值即换位
            Box(
                Modifier
                    .size(40.dp)
                    .pointerInput(item.id) {
                        detectDragGestures(
                            onDragStart = { dragging = true; dragOffset = 0f },
                            onDragEnd = { dragging = false; dragOffset = 0f },
                            onDragCancel = { dragging = false; dragOffset = 0f },
                            onDrag = { change, amount ->
                                change.consume()
                                dragOffset += amount.y
                                if (dragOffset > stepPx) {
                                    onDragStep(1)
                                    dragOffset -= stepPx
                                } else if (dragOffset < -stepPx) {
                                    onDragStep(-1)
                                    dragOffset += stepPx
                                }
                            },
                        )
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Outlined.DragIndicator,
                    contentDescription = "拖动排序",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                    modifier = Modifier.size(22.dp),
                )
            }
            Box {
                LiquidIconButton(onClick = { menu = true }) { Text("⋮", style = MaterialTheme.typography.titleMedium) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    if (item.sourceMsgId != null) {
                        DropdownMenuItem(text = { Text("查看原消息") }, onClick = { menu = false; onSource() })
                    }
                    DropdownMenuItem(text = { Text("编辑") }, onClick = { menu = false; onEdit() })
                    DropdownMenuItem(text = { Text("上移") }, onClick = { menu = false; onMoveUp() })
                    DropdownMenuItem(text = { Text("下移") }, onClick = { menu = false; onMoveDown() })
                    if (onUpgrade != null) {
                        DropdownMenuItem(text = { Text("升级为每日必做") }, onClick = { menu = false; onUpgrade() })
                    }
                    if (onPromoteToStage != null) {
                        DropdownMenuItem(text = { Text("升级为阶段事件") }, onClick = { menu = false; onPromoteToStage() })
                    }
                    DropdownMenuItem(text = { Text("删除") }, onClick = { menu = false; onDelete() })
                }
            }
        }
    }
}

@Composable
private fun AiBadge() {
    Row(
        Modifier
            .background(
                Brush.linearGradient(listOf(AiGradientStart, AiGradientEnd)),
                RoundedCornerShape(18.dp),
            )
            .padding(horizontal = 7.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.AutoAwesome, contentDescription = null, tint = Color.White, modifier = Modifier.size(11.dp))
        Spacer(Modifier.width(3.dp))
        Text("AI", style = MaterialTheme.typography.labelSmall, color = Color.White)
    }
}

@Composable
private fun SourceChip(app: String, conv: String, onSource: () -> Unit) {
    Surface(onClick = onSource, shape = Radius.pill, color = MaterialTheme.colorScheme.secondaryContainer) {
        Text(
            "${if (app == "qq") "QQ" else "微信"}·$conv",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun MemoEditorDialog(
    title: String,
    text: String,
    time: String,
    onDismiss: () -> Unit,
    onConfirm: (String, String) -> Unit,
) {
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        var visible by remember { mutableStateOf(false) }
        androidx.compose.runtime.LaunchedEffect(Unit) { visible = true }
        val progress by animateFloatAsState(if (visible) 1f else 0f,
            spring(dampingRatio = 0.85f, stiffness = 480f), label = "editorEnter")
        androidx.compose.material3.Surface(
            modifier = Modifier.fillMaxWidth().graphicsLayer {
                alpha = progress.coerceIn(0f, 1f)
                scaleX = 0.94f + 0.06f * progress
                scaleY = scaleX
                translationY = (1f - progress) * 18.dp.toPx()
            },
            shape = RoundedCornerShape(26.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            MemoEditorForm(title, text, time, onDismiss, onConfirm)
        }
    }
}

@Composable
internal fun MemoEditorForm(
    title: String, text: String, time: String,
    onDismiss: () -> Unit, onConfirm: (String, String) -> Unit,
) {
    var textValue by rememberSaveable { mutableStateOf(text) }
    var timeValue by rememberSaveable { mutableStateOf(time) }
    Column(Modifier.fillMaxWidth().verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(20.dp)) {
        Text(title, style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(16.dp))
        OutlinedTextField(
            value = textValue, onValueChange = { textValue = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("内容") }, placeholder = { Text("例如，整理测量数据") }, maxLines = 3,
        )
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            com.infoagent.ui.util.TimeField(
                label = "提醒时间", value = timeValue,
                onChange = { timeValue = it }, modifier = Modifier.weight(1f),
            )
            if (timeValue.isNotBlank()) LiquidTextButton(onClick = { timeValue = "" }) { Text("清除") }
        }
        Spacer(Modifier.height(16.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.End) {
            LiquidTextButton(onClick = onDismiss) { Text("取消") }
            LiquidButton(enabled = textValue.isNotBlank(), onClick = { onConfirm(textValue.trim(), timeValue) }) {
                Text("保存")
            }
        }
    }
}

/** 不带「+」的段标题：长期记忆是 AI 生成的，不该让用户手动加 */
@Composable
private fun SectionHeaderPlain(title: String, subtitle: String) {
    Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 22.dp, bottom = 6.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Text(
            subtitle,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}

/**
 * 一条长期记忆。
 *
 * 简洁的取舍：只显示「分类 + 事实 + 从哪天起」，证据条数放在第二行的浅灰里，
 * 三个动作（过期/有用/不对）收进 ⋮ 菜单，不占正文视线。
 */
@Composable
private fun MemoryRow(
    fact: com.infoagent.data.db.MemoryFactEntity,
    expired: Boolean = false,
    onExpire: () -> Unit,
    onUp: () -> Unit,
    onDown: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 2.dp)
            .clip(RoundedCornerShape(14.dp))
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            memoryCategoryLabel(fact.category),
            style = MaterialTheme.typography.labelSmall,
            color = if (expired) MaterialTheme.colorScheme.onSurfaceVariant
            else MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .padding(top = 2.dp)
                .clip(RoundedCornerShape(6.dp))
                .padding(horizontal = 6.dp, vertical = 1.dp),
        )
        Column(Modifier.weight(1f).padding(start = 8.dp)) {
            Text(
                fact.factText.orEmpty(),
                style = MaterialTheme.typography.bodyMedium,
                color = if (expired) MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f)
                else MaterialTheme.colorScheme.onSurface,
                textDecoration = if (expired) androidx.compose.ui.text.style.TextDecoration.LineThrough else null,
            )
            Text(
                buildString {
                    append(if (expired) "已失效" else "自 ${TimeFormat.dayLabel(fact.validFrom)} 起")
                    if (fact.evidenceCount > 1) append(" · 出现 ${fact.evidenceCount} 次")
                    if (fact.confidence in 1..100) append(" · 可信 ${fact.confidence}")
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        Box {
            LiquidIconButton(onClick = { menu = true }, modifier = Modifier.size(28.dp)) {
                Text("⋯", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(
                    text = { Text(if (expired) "恢复（其实还有效）" else "这条过期了") },
                    onClick = { menu = false; onExpire() },
                )
                DropdownMenuItem(text = { Text("有用") }, onClick = { menu = false; onUp() })
                DropdownMenuItem(text = { Text("不太对") }, onClick = { menu = false; onDown() })
            }
        }
    }
}

private fun memoryCategoryLabel(category: String): String = when (category) {
    "PREFERENCE" -> "偏好"
    "HABIT" -> "习惯"
    "PATTERN" -> "规律"
    "RELATION" -> "关系"
    else -> "记忆"
}
