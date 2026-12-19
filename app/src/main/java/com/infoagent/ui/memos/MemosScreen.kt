package com.infoagent.ui.memos
import androidx.compose.ui.platform.testTag
import com.infoagent.ui.design.WorkspaceForm
import com.infoagent.ui.design.WorkspaceDraftField
import com.infoagent.ui.design.LiquidMenuItem
import com.infoagent.ui.design.LiquidCheckbox

import com.infoagent.ui.design.LiquidFilterChip
import kotlinx.coroutines.launch

import com.infoagent.ui.design.LiquidTextButton
import com.infoagent.ui.design.LiquidIconButton
import com.infoagent.ui.design.liquidAction
import com.infoagent.ui.design.LiquidButton
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.systemBarsPadding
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
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import com.infoagent.ui.design.WorkspaceToolbarAction
import com.infoagent.ui.util.TimeFormat
import com.infoagent.ui.theme.WeChatGreen

/**
 * 备忘页（FR-04/05）：今日进度卡 + 每日必做 + 临时事件。
 * - 拖动手柄实时排序（越过阈值立即换位）；
 * - 勾选有颜色/缩放动效；
 * - AI 条目带渐变徽标与来源芯片。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
fun MemosScreen(vm: MemosViewModel = viewModel(), onOwnHeader: (Boolean) -> Unit = {}, initialAiOnly: Boolean = false, onOpenMemory: () -> Unit = {}) {
    val allDaily by vm.daily.collectAsState(initial = emptyList())
    val allStage by vm.stage.collectAsState(initial = emptyList())
    val allTemp by vm.temp.collectAsState(initial = emptyList())
    val allCrossDayOpenTemp by vm.crossDayOpenTemp.collectAsState(initial = CrossDayOpenMemos())
    val allUpcoming by vm.upcomingTemp.collectAsState(initial = emptyList())
    var showOlderUndated by rememberSaveable { mutableStateOf(false) }
    var visibleKind by rememberSaveable(initialAiOnly) { mutableStateOf(if (initialAiOnly) "AI" else "ALL") }
    val aiOnly = visibleKind == "AI"
    fun filterMemos(items: List<MemoItemEntity>) = if (aiOnly) items.filter { isAiMemo(it.origin) } else items
    val daily = filterMemos(allDaily)
    val stage = filterMemos(allStage)
    val temp = filterMemos(allTemp)
    val upcoming = filterMemos(allUpcoming)
    val crossDayOpenTemp = allCrossDayOpenTemp.let {
        CrossDayOpenMemos(filterMemos(it.nearby), filterMemos(it.olderUndated))
    }
    // P4：已完成的默认折叠——一屏里最该看的是「还没做的」
    var showDailyDone by rememberSaveable { mutableStateOf(false) }
    var showStageDone by rememberSaveable { mutableStateOf(false) }
    var showTempDone by rememberSaveable { mutableStateOf(false) }

    val editorContext = androidx.compose.ui.platform.LocalContext.current
    var editorVisible by remember { mutableStateOf(false) }
    var editingKind by remember { mutableStateOf("TEMP") }
    var editingId by remember { mutableStateOf<Long?>(null) }
    var editingText by remember { mutableStateOf("") }
    var editingTime by remember { mutableStateOf("") }
    var editingFutureDate by remember { mutableStateOf<String?>(null) }
    var editingLead by rememberSaveable { mutableStateOf(-1) }
    var originalLead by rememberSaveable { mutableStateOf(-1) }
    var editingAssignedTime by remember { mutableStateOf<Long?>(null) }
    var editingAiDeadline by remember { mutableStateOf(false) }

    fun openEditor(kind: String, item: MemoItemEntity? = null) {
        if (item == null && aiOnly) visibleKind = "ALL"
        editingKind = kind
        editingId = item?.id
        editingText = item?.text.orEmpty()
        editingFutureDate = item?.cycleDate?.takeIf { it > vm.today }
        editingLead = item?.reminderLeadMinutes?.takeIf { item.assignedTime != null } ?: -1
        originalLead = editingLead
        editingAssignedTime = item?.assignedTime
        editingTime = vm.timeText(editingAssignedTime)
        editingAiDeadline = item?.origin == "AI"
        editorVisible = true
    }

    val dock = com.infoagent.ui.design.LocalDockInset.current
    val memoListState = androidx.compose.foundation.lazy.rememberLazyListState()
    val filterScope = androidx.compose.runtime.rememberCoroutineScope()
    var sourceItem by remember { mutableStateOf<MemoItemEntity?>(null) }
    androidx.compose.runtime.SideEffect { onOwnHeader(sourceItem != null) }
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

    var historyOpen by rememberSaveable { mutableStateOf(false) }
    if (historyOpen) MemoHistoryDialog(onClose = { historyOpen = false })

    var weeklyOpen by rememberSaveable { mutableStateOf(false) }
    if (weeklyOpen) WeeklyMemoDialog(onClose = { weeklyOpen = false })

    val doneCount = daily.count { it.done == 1L }

    Column(Modifier.fillMaxSize().testTag("memo-library")) {
        LazyColumn(Modifier.fillMaxSize(), state = memoListState, contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = dock)) {
            item("memo-top") {
                Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
                    MemoOverview(
                        pending = daily.count { it.done == 0L } + stage.count { it.done == 0L } +
                            temp.count { it.done == 0L } + crossDayOpenTemp.nearby.size,
                        onAdd = { openEditor(if (visibleKind == "ALL" || aiOnly) "TEMP" else visibleKind) },
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        LiquidTextButton(onClick = { historyOpen = true }) { Text("备忘归档") }
                        LiquidTextButton(onClick = { weeklyOpen = true }) { Text("每周重复") }
                    }
                    Spacer(Modifier.height(6.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for ((kind, name) in listOf("ALL" to "全部", "AI" to "仅 AI 整理", "TEMP" to "临时", "DAILY" to "每日", "STAGE" to "阶段")) {
                            LiquidFilterChip(visibleKind == kind, onClick = {
                                visibleKind = kind
                                filterScope.launch { memoListState.scrollToItem(0) }
                            }) { Text(name) }
                        }
                    }
                    if (aiOnly) {
                        LiquidTextButton(onClick = { AiBatchReviewActivity.openInbox(editorContext) }) {
                            Text("待核对的 AI 批次")
                        }
                    }
                }
            }
            if (visibleKind == "ALL" || aiOnly || visibleKind == "DAILY") {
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
                        onMoveUp = if (aiOnly) null else pending.getOrNull(index - 1)?.id?.let { neighbor -> { vm.move(item.id, -1, neighbor); Unit } },
                        onMoveDown = if (aiOnly) null else pending.getOrNull(index + 1)?.id?.let { neighbor -> { vm.move(item.id, 1, neighbor); Unit } },
                        onUpgrade = null,
                        onSource = { sourceItem = item },
                        timeLabel = vm.timeText(item.assignedTime),
                        onConfirmReminder = if (canRequestAiReminder(item, System.currentTimeMillis())) { { vm.confirmAiReminder(item.id) } } else null,
                        onDragStep = { delta ->
                            if (!aiOnly) pending.getOrNull(index + delta)?.let { vm.move(item.id, delta, it.id) }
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
                                onMoveUp = null,
                                onMoveDown = null,
                                onUpgrade = null,
                                onSource = { sourceItem = item },
                                timeLabel = vm.timeText(item.assignedTime),
                                onDragStep = {},
                            )
                        }
                    }
                }
            }
            }
            if (visibleKind == "ALL" || aiOnly || visibleKind == "STAGE") {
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
                        onMoveUp = if (aiOnly) null else pending.getOrNull(index - 1)?.id?.let { neighbor -> { vm.move(item.id, -1, neighbor); Unit } },
                        onMoveDown = if (aiOnly) null else pending.getOrNull(index + 1)?.id?.let { neighbor -> { vm.move(item.id, 1, neighbor); Unit } },
                        onUpgrade = null,
                        onSource = { sourceItem = item },
                        timeLabel = vm.timeText(item.assignedTime),
                        onConfirmReminder = if (canRequestAiReminder(item, System.currentTimeMillis())) { { vm.confirmAiReminder(item.id) } } else null,
                        onDragStep = { delta ->
                            if (!aiOnly) pending.getOrNull(index + delta)?.let { vm.move(item.id, delta, it.id) }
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
                                onMoveUp = null,
                                onMoveDown = null,
                                onUpgrade = null,
                                onSource = { sourceItem = item },
                                timeLabel = vm.timeText(item.assignedTime),
                                onDragStep = {},
                            )
                        }
                    }
                }
            }
            }
            if (visibleKind == "ALL" || aiOnly || visibleKind == "TEMP") {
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
                        onMoveUp = if (aiOnly) null else pending.getOrNull(index - 1)?.id?.let { neighbor -> { vm.move(item.id, -1, neighbor); Unit } },
                        onMoveDown = if (aiOnly) null else pending.getOrNull(index + 1)?.id?.let { neighbor -> { vm.move(item.id, 1, neighbor); Unit } },
                        onUpgrade = { vm.upgrade(item.id) },
                        onPromoteToStage = { vm.promoteToStage(item.id) },
                        onSource = { sourceItem = item },
                        timeLabel = vm.timeText(item.assignedTime),
                        onConfirmReminder = if (canRequestAiReminder(item, System.currentTimeMillis())) { { vm.confirmAiReminder(item.id) } } else null,
                        onDragStep = { delta ->
                            if (!aiOnly) pending.getOrNull(index + delta)?.let { vm.move(item.id, delta, it.id) }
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
                                onMoveUp = null,
                                onMoveDown = null,
                                onUpgrade = null,
                                onSource = { sourceItem = item },
                                timeLabel = vm.timeText(item.assignedTime),
                                onDragStep = {},
                            )
                        }
                    }
                }
            }
            if (upcoming.isNotEmpty()) {
                item(key = "future-temp-header") {
                    SectionHeaderPlain("以后要做", "到了所选日期才进入今日；只选日期不会提醒")
                }
                items(upcoming, key = { "future-${it.id}" }) { item ->
                    MemoRow(
                        item = item,
                        onToggle = { vm.toggle(item.id, it) },
                        onEdit = { openEditor("TEMP", item) },
                        onDelete = { vm.delete(item.id) },
                        onMoveUp = null, onMoveDown = null, onUpgrade = null,
                        onSource = { sourceItem = item },
                        timeLabel = vm.datedTimeText(item.assignedTime).ifBlank { item.cycleDate },
                        onDragStep = {},
                    )
                }
            }
            if (crossDayOpenTemp.nearby.isNotEmpty()) {
                item(key = "cross-day-temp-header") {
                    SectionHeaderPlain("跨日待办", "之前记下、仍未完成的待办")
                }
                items(crossDayOpenTemp.nearby, key = { "cross-day-${it.id}" }) { item ->
                    MemoRow(
                        item = item,
                        onToggle = { vm.toggle(item.id, it) },
                        onEdit = { openEditor("TEMP", item) },
                        onDelete = { vm.delete(item.id) },
                        onMoveUp = null,
                        onMoveDown = null,
                        onUpgrade = null,
                        onSource = { sourceItem = item },
                        timeLabel = vm.datedTimeText(item.assignedTime),
                        onConfirmReminder = if (canRequestAiReminder(item, System.currentTimeMillis())) {
                            { vm.confirmAiReminder(item.id) }
                        } else null,
                        onDragStep = {},
                    )
                }
            }
            val older = crossDayOpenTemp.olderUndated
            if (older.isNotEmpty()) {
                item(key = "older-temp-header") {
                    LiquidTextButton(
                        onClick = { showOlderUndated = !showOlderUndated },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("memos-older-tasks"),
                    ) {
                        Text("较早未完成 · ${older.size} 条", modifier = Modifier.weight(1f))
                        Text(if (showOlderUndated) "收起" else "展开")
                    }
                }
                if (showOlderUndated) {
                    items(older, key = { "older-temp-${it.id}" }) { item ->
                        MemoRow(
                            item = item,
                            onToggle = { vm.toggle(item.id, it) },
                            onEdit = { openEditor("TEMP", item) },
                            onDelete = { vm.delete(item.id) },
                            onMoveUp = null,
                            onMoveDown = null,
                            onUpgrade = null,
                            onSource = { sourceItem = item },
                            onPlaceOnToday = { vm.moveOlderUndatedToToday(item.id) },
                            timeLabel = item.cycleDate,
                            onDragStep = {},
                        )
                    }
                }
            }
            }
            if (visibleKind == "ALL") {
                item("memory-shortcut") {
                    LiquidTextButton(onClick = onOpenMemory,
                        modifier = Modifier.padding(horizontal = 16.dp)) { Text("管理长期记忆") }
                }
            }
            item { Spacer(Modifier.height(28.dp)) }
        }
    }

    if (editorVisible && editingId == null && editingKind == "TEMP") {
        PlannedTempMemoDialog("新增临时事件", { editorVisible = false }, vm::addPlannedTemp)
    } else if (editorVisible) {
        MemoEditorDialog(
            title = when {
                editingId == null && editingKind == "DAILY" -> "新增每日必做"
                editingId == null && editingKind == "STAGE" -> "新增阶段事件"
                editingId == null -> "新增临时事件"
                else -> "编辑"
            },
            text = editingText,
            time = editingTime,
            aiDeadline = editingAiDeadline,
            reminderControl = if (editingAiDeadline) null else ({ MemoReminderChoice(editingLead, true) { editingLead = it } }),
            dateLabel = editingAssignedTime?.let { com.infoagent.data.util.DayBoundary.dayOf(it) } ?: editingFutureDate,
            onDismiss = { editorVisible = false },
            onConfirm = confirm@{ text, timeText ->
                val ts = if (editingAssignedTime == null && editingFutureDate != null)
                    vm.parseTime(timeText, requireNotNull(editingFutureDate))
                else vm.parseEditedTime(timeText, editingAssignedTime)
                if (timeText.isNotBlank() && ts == null) {
                    android.widget.Toast.makeText(editorContext, "时间无效，请重新选择", android.widget.Toast.LENGTH_SHORT).show()
                    return@confirm
                }
                val lead = if (editingAiDeadline) null else editingLead
                if (lead != null && lead >= 0 && (ts != editingAssignedTime || lead != originalLead) && !validReminderTime(ts, lead)) {
                    android.widget.Toast.makeText(editorContext, "提醒时间须晚于现在，或选不提醒", android.widget.Toast.LENGTH_SHORT).show()
                    return@confirm
                }
                if (editingId == null) vm.add(editingKind, text, ts, lead ?: -1) else vm.update(editingId!!, text, ts, lead)
                editorVisible = false
            },
        )
    }
}

@Composable
private fun MemoOverview(pending: Int, onAdd: () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val compact = maxWidth / LocalDensity.current.fontScale < 238.dp
        val label: @Composable () -> Unit = {
            Text("待处理 $pending 件", style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold)
        }
        val add: @Composable () -> Unit = {
            LiquidButton(onClick = onAdd) {
                Icon(Icons.Outlined.Add, null, Modifier.size(18.dp))
                Text("新增备忘")
            }
        }
        if (compact) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) { label(); add() }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.weight(1f)) { label() }
                add()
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
        Box(
            Modifier.size(48.dp).liquidAction(onClick = onAdd, restingGlass = false),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Outlined.Add,
                contentDescription = "添加$title",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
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
    LiquidTextButton(
        onClick = onToggle,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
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

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun MemoRow(
    item: MemoItemEntity,
    modifier: Modifier = Modifier,
    onToggle: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onMoveUp: (() -> Unit)?,
    onMoveDown: (() -> Unit)?,
    onUpgrade: (() -> Unit)?,
    onPromoteToStage: (() -> Unit)? = null,
    onPlaceOnToday: (() -> Unit)? = null,
    onSource: () -> Unit,
    timeLabel: String,
    onDragStep: (Int) -> Unit,
    onConfirmReminder: (suspend () -> com.infoagent.remind.ReminderReceipt)? = null,
) {
    var menu by remember(item.id) { mutableStateOf(false) }
    var confirmDelete by remember(item.id) { mutableStateOf(false) }
    if (confirmDelete) {
        MemoDeleteDialog(
            onDismiss = { confirmDelete = false },
            onConfirm = { confirmDelete = false; onDelete() },
        )
    }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    val currentDragStep by androidx.compose.runtime.rememberUpdatedState(onDragStep)
    var dragging by remember { mutableStateOf(false) }
    val density = LocalDensity.current
    val stepPx = with(density) { 64.dp.toPx() }
    val done = item.done == 1L
    val actionScope = androidx.compose.runtime.rememberCoroutineScope()
    val actionContext = androidx.compose.ui.platform.LocalContext.current
    var confirmingReminder by remember(item.id) { mutableStateOf(false) }
    var reminderReceipt by remember(item.id, item.assignedTime) {
        mutableStateOf<com.infoagent.remind.ReminderReceipt?>(null)
    }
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
            .combinedClickable(
                onClickLabel = "编辑备忘", onClick = { onEdit() },
                onLongClickLabel = "备忘操作", onLongClick = { menu = true },
            ),
        shape = RoundedCornerShape(16.dp),
    ) {
        Row(Modifier.padding(start = 6.dp, end = 6.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            LiquidCheckbox(checked = done, onCheckedChange = onToggle, label = item.text)
            Column(Modifier.weight(1f)) {
                Text(
                    item.text,
                    style = MaterialTheme.typography.bodyLarge,
                    textDecoration = if (done) TextDecoration.LineThrough else null,
                    color = textColor,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (timeLabel.isNotEmpty()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Outlined.Schedule, contentDescription = null, modifier = Modifier.size(13.dp))
                            Spacer(Modifier.width(3.dp))
                            Text(if (item.origin == "AI") "截止 $timeLabel" else timeLabel,
                                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    if (isAiMemo(item.origin)) AiBadge()
                }
                if (item.sourceConv != null) SourceChip(item.sourceApp, item.sourceConv, onSource)
                if (onConfirmReminder != null) {
                    LiquidButton(enabled = !confirmingReminder, onClick = {
                        if (!confirmingReminder) {
                            confirmingReminder = true
                            actionScope.launch {
                                val receipt = try {
                                    onConfirmReminder()
                                } catch (e: kotlinx.coroutines.CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    null
                                } finally {
                                    confirmingReminder = false
                                }
                                reminderReceipt = receipt
                                if (receipt == null) android.widget.Toast.makeText(
                                    actionContext, "无法确认提醒状态，请重新打开备忘后重试",
                                    android.widget.Toast.LENGTH_SHORT,
                                ).show()
                            }
                        }
                    }) { Text(if (item.origin == "AI_CONFIRMED") "重试安排提醒" else "确认设置提醒") }
                }
                reminderReceipt?.let { receipt ->
                    Text(receipt.feedback, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 6.dp))
                    val blocked = receipt.channel
                    if (blocked == com.infoagent.remind.ReminderChannel.APP_BLOCKED ||
                        blocked == com.infoagent.remind.ReminderChannel.CHANNEL_BLOCKED) {
                        LiquidTextButton(onClick = {
                            val channel = blocked == com.infoagent.remind.ReminderChannel.CHANNEL_BLOCKED
                            val intent = android.content.Intent(
                                if (channel) android.provider.Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS
                                else android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS
                            ).putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, actionContext.packageName)
                            if (channel) intent.putExtra(android.provider.Settings.EXTRA_CHANNEL_ID,
                                com.infoagent.remind.NotificationChannels.KEY_TIME)
                            runCatching { actionContext.startActivity(intent) }.onFailure {
                                android.widget.Toast.makeText(actionContext, "请前往系统设置检查通知权限",
                                    android.widget.Toast.LENGTH_SHORT).show()
                            }
                        }) { Text("打开通知设置") }
                    }
                }
            }
            // 拖动手柄：向上/向下越过阈值即换位
            if (onMoveUp != null || onMoveDown != null) Box(
                Modifier
                    .size(48.dp)
                    .testTag("memo-drag-" + item.id)
                    .pointerInput(item.id) {
                        detectDragGestures(
                            onDragStart = { dragging = true; dragOffset = 0f },
                            onDragEnd = { dragging = false; dragOffset = 0f },
                            onDragCancel = { dragging = false; dragOffset = 0f },
                            onDrag = { change, amount ->
                                change.consume()
                                dragOffset += amount.y
                                if (dragOffset > stepPx) {
                                    currentDragStep(1)
                                    dragOffset -= stepPx
                                } else if (dragOffset < -stepPx) {
                                    currentDragStep(-1)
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
                WorkspaceToolbarAction("更多备忘操作", onClick = { menu = true }) {
                    Icon(Icons.Outlined.MoreVert, contentDescription = null, modifier = Modifier.size(20.dp))
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    if (item.sourceMsgId != null) {
                        LiquidMenuItem(text = { Text("查看原消息") }, onClick = { menu = false; onSource() })
                    }
                    LiquidMenuItem(text = { Text("编辑") }, onClick = { menu = false; onEdit() })
                    if (onMoveUp != null) {
                        LiquidMenuItem(text = { Text("上移") }, onClick = { menu = false; onMoveUp() })
                    }
                    if (onMoveDown != null) {
                        LiquidMenuItem(text = { Text("下移") }, onClick = { menu = false; onMoveDown() })
                    }
                    if (onPlaceOnToday != null) {
                        LiquidMenuItem(text = { Text("放到今日") }, onClick = { menu = false; onPlaceOnToday() })
                    }
                    if (onUpgrade != null) {
                        LiquidMenuItem(text = { Text("升级为每日必做") }, onClick = { menu = false; onUpgrade() })
                    }
                    if (onPromoteToStage != null) {
                        LiquidMenuItem(text = { Text("升级为阶段事件") }, onClick = { menu = false; onPromoteToStage() })
                    }
                    LiquidMenuItem(text = { Text("删除…", color = MaterialTheme.colorScheme.error) },
                        onClick = { menu = false; confirmDelete = true })
                }
            }
        }
    }
}

@Composable
internal fun MemoDeleteDialog(onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("删除备忘？") },
        text = { Text("删除后可从回收站恢复。") },
        dismissButton = { LiquidTextButton(onClick = onDismiss) { Text("取消") } },
        confirmButton = {
            LiquidTextButton(onClick = onConfirm) {
                Text("删除", color = MaterialTheme.colorScheme.error)
            }
        },
    )
}

@Composable
private fun AiBadge() {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier
            .background(
                colors.secondaryContainer,
                RoundedCornerShape(18.dp),
            )
            .padding(horizontal = 7.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.AutoAwesome, contentDescription = null, tint = colors.onSecondaryContainer, modifier = Modifier.size(11.dp))
        Spacer(Modifier.width(3.dp))
        Text("AI", style = MaterialTheme.typography.labelSmall, color = colors.onSecondaryContainer)
    }
}

@Composable
private fun SourceChip(app: String?, conv: String, onSource: () -> Unit) {
    val name = when (app) { "qq" -> "QQ"; "wechat" -> "微信"; else -> "原消息" }
    LiquidTextButton(onClick = onSource,
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 4.dp, vertical = 2.dp)) {
        Text(
            "$name · $conv",
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

internal enum class SourceDraftAccess { Checking, Available, Unavailable }

internal typealias MemoEditorHost = @Composable (dismiss: () -> Unit, content: @Composable () -> Unit) -> Unit

/** Native dialog stays the production default; a one-root host makes its real form testable. */
internal val LocalMemoEditorHost = androidx.compose.runtime.compositionLocalOf<MemoEditorHost> {
    { dismiss, content ->
        androidx.compose.ui.window.Dialog(
            onDismissRequest = dismiss,
            properties = androidx.compose.ui.window.DialogProperties(decorFitsSystemWindows = false),
        ) {
            Box(Modifier.systemBarsPadding().imePadding()) { content() }
        }
    }
}

@Composable
internal fun MemoEditorDialog(
    title: String,
    text: String,
    time: String,
    onDismiss: () -> Unit,
    onConfirm: (String, String) -> Unit,
    aiDeadline: Boolean = false,
    dateLabel: String? = null,
    showTime: Boolean = true,
    busy: Boolean = false,
    feedback: String? = null,
    reminderControl: (@Composable () -> Unit)? = null,
    saveNote: String? = null,
    sourceDraftAccess: SourceDraftAccess? = null,
) {
    LocalMemoEditorHost.current(onDismiss) {
        var visible by remember { mutableStateOf(false) }
        androidx.compose.runtime.LaunchedEffect(Unit) { visible = true }
        val progress by animateFloatAsState(if (visible) 1f else 0f,
            spring(dampingRatio = 0.85f, stiffness = 480f), label = "editorEnter")
        MemoEditorForm(
            title, text, time, onDismiss, onConfirm, aiDeadline,
            dateLabel = dateLabel,
            showTime = showTime,
            busy = busy,
            feedback = feedback,
            reminderControl = reminderControl,
            saveNote = saveNote,
            sourceDraftAccess = sourceDraftAccess,
            modifier = Modifier.graphicsLayer {
                alpha = progress.coerceIn(0f, 1f)
                scaleX = 0.94f + 0.06f * progress
                scaleY = scaleX
                translationY = (1f - progress) * 18.dp.toPx()
            },
        )
    }
}

@Composable
internal fun MemoEditorForm(
    title: String, text: String, time: String,
    onDismiss: () -> Unit, onConfirm: (String, String) -> Unit,
    aiDeadline: Boolean = false,
    modifier: Modifier = Modifier,
    dateLabel: String? = null,
    showTime: Boolean = true,
    busy: Boolean = false,
    feedback: String? = null,
    dateControl: (@Composable () -> Unit)? = null,
    reminderControl: (@Composable () -> Unit)? = null,
    saveNote: String? = null,
    sourceDraftAccess: SourceDraftAccess? = null,
) {
    val linked = sourceDraftAccess != null
    // The keyboard never receives the original. The linked title starts empty
    // and stays independent of source availability and preview updates.
    var textValue by when {
        linked -> remember { mutableStateOf("") }
        showTime -> rememberSaveable(text) { mutableStateOf(text) }
        else -> remember(text) { mutableStateOf(text) }
    }
    var sourceLost by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(sourceDraftAccess) {
        if (sourceDraftAccess == SourceDraftAccess.Unavailable) sourceLost = true
    }
    val sourceBlocked = sourceLost || sourceDraftAccess == SourceDraftAccess.Unavailable
    val sourceChecking = !sourceBlocked && sourceDraftAccess == SourceDraftAccess.Checking
    val canSave = if (linked) !sourceBlocked && sourceDraftAccess == SourceDraftAccess.Available
        else textValue.isNotBlank()
    var timeValue by rememberSaveable(time) { mutableStateOf(time) }
    WorkspaceForm(
        title = title,
        actionLabel = if (busy) "保存中…" else "保存",
        busy = busy,
        canSubmit = canSave,
        onCancel = onDismiss,
        onSubmit = { if (canSave) onConfirm(textValue.trim(), if (showTime) timeValue else "") },
        modifier = modifier,
    ) {
        if (linked && canSave) {
            androidx.compose.foundation.text.selection.DisableSelection {
                Text(
                    text,
                    modifier = Modifier.fillMaxWidth().testTag("memo-source-preview"),
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 5,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        WorkspaceDraftField(
            value = textValue, onValueChange = { textValue = it },
            label = if (linked) "自定义标题（选填）" else "内容",
            placeholder = if (linked) "留空使用原文" else "例如，周五前交实训报告",
            modifier = Modifier.testTag("memo-draft"),
            enabled = !busy,
        )
        dateControl?.invoke()
        if (showTime && !dateLabel.isNullOrBlank() && (!aiDeadline || timeValue.isNotBlank())) {
            Text("日期 · $dateLabel", color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelMedium)
        }
        if (showTime) BoxWithConstraints(Modifier.fillMaxWidth()) {
            val stack = maxWidth / LocalDensity.current.fontScale < 256.dp
            val label = if (aiDeadline) "截止时间（不自动提醒）" else if (reminderControl != null) "截止时间" else "提醒时间"
            if (stack) {
                Column(Modifier.fillMaxWidth()) {
                    com.infoagent.ui.util.TimeField(label, timeValue, { timeValue = it }, Modifier.fillMaxWidth())
                    if (timeValue.isNotBlank()) LiquidTextButton(onClick = { timeValue = "" }) { Text("清除") }
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    com.infoagent.ui.util.TimeField(label, timeValue, { timeValue = it }, Modifier.weight(1f))
                    if (timeValue.isNotBlank()) LiquidTextButton(onClick = { timeValue = "" }) { Text("清除") }
                }
            }
        }
        reminderControl?.invoke()
        feedback?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        Text(saveNote ?: when {
            sourceBlocked -> "原消息已撤回或删除，不能保存这条关联备忘。"
            sourceChecking -> "正在核对本机原消息…"
            !showTime -> "保存会关联这条原消息，不会设置提醒。"
            aiDeadline -> "保存只会更改截止时间。需要通知，在备忘里点「确认设置提醒」。"
            timeValue.isBlank() -> "只保存待办，不会设置提醒。"
            else -> "提醒使用你选的时间；已过去的时间不会触发。"
        },
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall)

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
