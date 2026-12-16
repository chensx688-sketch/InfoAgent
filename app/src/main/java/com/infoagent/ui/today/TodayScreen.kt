package com.infoagent.ui.today

import com.infoagent.ui.design.LiquidTextButton
import com.infoagent.ui.design.LiquidButton
import com.infoagent.ui.design.LiquidIconButton
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.infoagent.data.util.DayBoundary
import com.infoagent.capture.Attention
import com.infoagent.capture.NotificationAccess
import com.infoagent.capture.NotifyCaptureService
import com.infoagent.data.db.MemoItemEntity
import com.infoagent.data.repo.AgendaItem
import com.infoagent.data.repo.RefFocus
import com.infoagent.ui.agent.RefFocusScreen
import com.infoagent.ui.design.LocalDockInset
import com.infoagent.ui.memos.MemosScreen
import com.infoagent.ui.util.TimeFormat
import com.infoagent.ui.nav.LocalWorkspacePaneActive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
fun TodayScreen(onCapture: () -> Unit, vm: TodayViewModel = viewModel()) {
    val paneActive = LocalWorkspacePaneActive.current
    var memosOpen by rememberSaveable { mutableStateOf(false) }
    val memosState = rememberSaveableStateHolder()
    val agendaScroll = rememberLazyListState()
    val logScroll = rememberLazyListState()
    var adding by rememberSaveable { mutableStateOf(false) }
    var log by rememberSaveable { mutableStateOf(false) }
    var source by rememberSaveable { mutableStateOf<Long?>(null) }
    val onMemos = { memosOpen = true }
    if (memosOpen) {
        BackHandler(enabled = paneActive) { memosOpen = false }
        Column(Modifier.fillMaxSize().testTag("today-inline-memos")) {
            Row(Modifier.fillMaxWidth().padding(start = 19.dp, end = 19.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LiquidTextButton(onClick = { memosOpen = false }) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, null, Modifier.size(18.dp))
                    Text("返回今日")
                }
                Text("备忘", style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            }
            Box(Modifier.weight(1f)) {
                memosState.SaveableStateProvider("today-memos-content") { MemosScreen() }
            }
        }
        return
    }
    val state by vm.state.collectAsState()
    val current = state ?: return Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator()
    }
    if (current.failed) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("今日内容读取失败，正在自动重试…")
        }
        return
    }
    val bottom = LocalDockInset.current
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val day = Instant.ofEpochMilli(current.now).atZone(ZoneId.systemDefault())
    val stamp = day.format(DateTimeFormatter.ofPattern("M月d日  EEEE", Locale.CHINA))
    val rows = current.receipts
    val sections = remember(current.items) { splitTodayAgenda(current.items) }
    val htmlLight = colors.background.luminance() >= 0.5f
    val taskCount = current.items.count { it is AgendaItem.Task }
    val priorityIds = (listOfNotNull(sections.lead) + sections.next)
        .filterIsInstance<AgendaItem.Task>().map { it.memo.id }.toSet()
    val aiPreview = current.freshAiMemos.filterNot { it.id in priorityIds }.take(2)
    val displayedMemoIds = aiPreview.map { it.id }.toSet()
    val replyCount = current.items.count { it is AgendaItem.Note && it.receipt.kind == Attention.Kind.REPLY }
    val worthReading = current.items.size - taskCount - replyCount
    val access = NotificationAccess.isGranted(context)
    val connected = NotifyCaptureService.isConnected

    if (paneActive && adding) {
        val editor: com.infoagent.ui.memos.MemosViewModel = viewModel()
        com.infoagent.ui.memos.MemoEditorDialog(
            title = "添加今日待办", text = "", time = "",
            onDismiss = { adding = false },
            onConfirm = { text, time ->
                if (adding) {
                    adding = false
                    editor.add("TEMP", text, editor.parseTime(time, DayBoundary.today()))
                }
            },
        )
    }

    source?.let { id ->
        var focus by remember(id) { mutableStateOf(RefFocus("", emptyList(), 0, "正在读取…")) }
        LaunchedEffect(id) {
            focus = try { vm.original(id) } catch (e: CancellationException) { throw e }
                catch (_: Exception) { RefFocus("", emptyList(), 0, "读取失败，请返回重试") }
        }
        RefFocusScreen(focus, onClose = { source = null })
        return
    }
    BackHandler(paneActive && log) { log = false }

    Box(Modifier.fillMaxSize()) {
        androidx.compose.animation.AnimatedContent(targetState = log, label = "receiptTransition") { showingLog ->
            LazyColumn(
                state = if (showingLog) logScroll else agendaScroll,
                contentPadding = PaddingValues(start = if (htmlLight) 19.dp else 18.dp,
                    end = if (htmlLight) 19.dp else 18.dp, bottom = bottom + 20.dp),
            ) {
                item {
                    if (htmlLight && !showingLog) {
                        LightTodayActions(stamp, taskCount, replyCount, worthReading, rows.size,
                            onMemos = onMemos, onAdd = { adding = true }, onReceipts = { log = true })
                    } else Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 18.dp)) {
                        Text(if (showingLog) "收录明细" else stamp, color = colors.onSurfaceVariant,
                            style = MaterialTheme.typography.labelLarge)
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (showingLog) {
                                LiquidTextButton(onClick = { log = false }) { Text("返回今日") }
                            } else {
                                LiquidButton(onClick = { adding = true }) {
                                    Icon(Icons.Outlined.Add, null, Modifier.size(18.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("添加待办")
                                }
                                LiquidTextButton(onClick = onMemos) {
                                    Text("全部备忘")
                                    Icon(Icons.Outlined.ChevronRight, null, Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                }
                if (showingLog) {
                    item {
                        val notifications = rows.count { it.message.source == "notification" }
                        Text("通知 $notifications 条  ·  其他来源 ${rows.size - notifications} 条",
                            style = MaterialTheme.typography.titleMedium)
                        val last = NotifyCaptureService.state(context).getString(NotifyCaptureService.KEY_LAST_OUTCOME, "").orEmpty()
                        val outcome = when {
                            last.startsWith("新增") -> last
                            last.startsWith("folded:") -> "应用仅提供了消息数量"
                            last == "withdraw" -> "检测到消息撤回"
                            last == "ignored" -> "通知缺少可识别正文"
                            else -> ""
                        }
                        if (outcome.isNotEmpty()) Text("最近一次通知  $outcome", color = colors.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
                        LiquidTextButton(onClick = onCapture) { Text("管理消息来源") }
                    }
                    items(rows, key = { it.message.id }) { row ->
                        val m = row.message
                        val app = when {
                            m.source == "paste" -> "粘贴"
                            m.appSource == "qq" -> "QQ"
                            else -> "微信"
                        }
                        Column(Modifier.fillMaxWidth().clickable(enabled = m.recalled == 0L) { source = m.id }
                            .padding(vertical = 12.dp)) {
                            Text("$app · ${m.peerName}    ${TimeFormat.clock(m.ts)}", color = colors.onSurfaceVariant,
                                style = MaterialTheme.typography.bodySmall)
                            Text(if (m.recalled == 1L) "消息已撤回" else m.content,
                                modifier = Modifier.padding(vertical = 4.dp), maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(if (row.hiddenFromAgenda) "不主动提醒" else row.kind.label,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (!row.hiddenFromAgenda &&
                                    (row.kind == Attention.Kind.REPLY || row.kind == Attention.Kind.IMPORTANT))
                                    colors.primary else colors.onSurfaceVariant)
                        }
                        HorizontalDivider()
                    }
                } else {
                    fun androidx.compose.foundation.lazy.LazyListScope.agendaRows(entries: List<AgendaItem>, hero: Boolean) {
                        items(entries, key = { it.key }) { item ->
                            AgendaRow(item, hero, current.now, Modifier.animateItem(), onSource = { source = it }, onMemos = onMemos) {
                                scope.launch {
                                    suspend fun save(done: Boolean): Boolean = try {
                                        vm.setDone(item, done)
                                        true
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (_: Exception) {
                                        snackbar.showSnackbar("更新失败，请核对待办与提醒状态")
                                        false
                                    }
                                    if (!save(true)) return@launch
                                    snackbar.currentSnackbarData?.dismiss()
                                    if (snackbar.showSnackbar("已处理", "撤销", duration = SnackbarDuration.Short) == SnackbarResult.ActionPerformed) {
                                        save(false)
                                    }
                                }
                            }
                            if (!hero) HorizontalDivider()
                        }
                    }
                    if (sections.lead == null) {
                        item("agenda-empty") {
                            Text(if (rows.isEmpty()) "今天还没有待处理的事项" else "已筛选，暂时没有要紧的事",
                                style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(vertical = 18.dp))
                        }
                    } else {
                        if (!htmlLight) item("agenda-lead-title") { AgendaHeading("先做这一件") }
                        agendaRows(listOf(sections.lead), hero = true)
                    }
                    if (sections.next.isNotEmpty()) {
                        if (!htmlLight) item("agenda-next-title") { AgendaHeading("接下来") }
                        agendaRows(sections.next, hero = false)
                    }
                    item("today-memos-shelf") {
                        TodayMemosShelf(total = taskCount, previews = aiPreview, onOpen = onMemos,
                            onSource = { source = it })
                    }
                    for (group in sections.remaining) {
                        val remaining = group.items.filterNot { it is AgendaItem.Task && it.memo.id in displayedMemoIds }
                        if (remaining.isEmpty()) continue
                        item("agenda-section-" + group.title) { AgendaHeading(group.title, remaining.size) }
                        agendaRows(remaining, hero = false)
                    }
                    if (!htmlLight) item("agenda-receipts") {
                        LiquidTextButton(onClick = { log = true }, modifier = Modifier.padding(top = 20.dp)) {
                            Text("查看收录 · ${rows.size}")
                            Icon(Icons.Outlined.ChevronRight, null, Modifier.size(18.dp))
                        }
                    }
                }
                item {
                    Spacer(Modifier.height(16.dp))
                    if (!access || !connected) LiquidTextButton(onClick = onCapture) {
                        Text(if (!access) "开启微信和 QQ 通知读取" else "通知监听已断开，点此检查")
                    }
                }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = bottom))
    }
}

@Composable
private fun TodayMemosShelf(
    total: Int, previews: List<MemoItemEntity>, onOpen: () -> Unit, onSource: (Long) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 3.dp).testTag("today-memos-shelf")) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Column(Modifier.weight(1f)) {
                Text("备忘", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    if (total == 0) "今天没有到期待办" else "今日待处理 $total 条",
                    color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
                )
            }
            LiquidTextButton(onClick = onOpen) {
                Text("打开备忘")
                Icon(Icons.Outlined.ChevronRight, null, Modifier.size(16.dp))
            }
        }
        previews.forEach { memo ->
            HorizontalDivider(color = colors.outlineVariant.copy(alpha = .45f))
            Column(Modifier.fillMaxWidth().clickable {
                val anchor = memo.sourceMsgId
                if (anchor != null) onSource(anchor) else onOpen()
            }.padding(horizontal = 2.dp, vertical = 10.dp)) {
                Text(memo.text, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyLarge)
                val deadline = memo.assignedTime?.let {
                    "截止 " + TimeFormat.dayLabel(it) + " " + TimeFormat.clock(it)
                } ?: "无明确截止时间"
                Text("AI 整理 · $deadline", style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun LightTodayActions(
    stamp: String, tasks: Int, replies: Int, reading: Int, receipts: Int,
    onMemos: () -> Unit, onAdd: () -> Unit, onReceipts: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 8.dp)) {
        val fontScale = LocalDensity.current.fontScale
        val stack = maxWidth < 300.dp || fontScale >= 1.3f
        val size = if (maxWidth <= 345.dp && fontScale < 1.25f) 12.sp else 14.sp
        val actions: @Composable () -> Unit = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                LiquidTextButton(onClick = onMemos, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 5.dp)) {
                    Text("全部备忘", fontSize = size)
                    Icon(Icons.Outlined.ChevronRight, null, Modifier.size(15.dp))
                }
                LiquidIconButton(onClick = onAdd) {
                    Icon(Icons.Outlined.Add, "添加待办", tint = colors.primary, modifier = Modifier.size(22.dp))
                }
            }
        }
        val counter = "待办 $tasks　待回复 $replies　值得看 $reading"
        Column {
            if (stack) {
                Text(stamp, color = colors.onSurfaceVariant, fontSize = size)
                actions()
            } else Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stamp, Modifier.weight(1f), color = colors.onSurfaceVariant, fontSize = size)
                actions()
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(counter, Modifier.weight(1f), color = colors.onSurfaceVariant, fontSize = size)
                LiquidTextButton(onClick = onReceipts, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
                    Text("收录 $receipts", fontSize = size)
                    Icon(Icons.Outlined.ChevronRight, null, Modifier.size(15.dp))
                }
            }
        }
    }
}

@Composable
private fun AgendaHeading(title: String, count: Int? = null) {
    Row(Modifier.fillMaxWidth().padding(top = 20.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
        if (count != null) Text("$count 项", style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun AgendaRow(item: AgendaItem, lead: Boolean, now: Long, modifier: Modifier, onSource: (Long) -> Unit,
    onMemos: () -> Unit, onDone: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val dark = colors.background.luminance() < 0.5f
    val task = (item as? AgendaItem.Task)?.memo
    val note = (item as? AgendaItem.Note)?.receipt
    val due = task?.assignedTime
    val label = when {
        note != null -> note.kind.label + "  ·  " + note.message.peerName + "  " + TimeFormat.clock(note.message.ts)
        due == null -> if (task?.kind == "DAILY") "每日必做" else "待办"
        due < now -> "已到期  ·  " + TimeFormat.listTime(due)
        due - now <= 3_600_000L -> "即将到期  ·  " + TimeFormat.clock(due)
        else -> "待办  ·  " + TimeFormat.clock(due)
    }
    val source = note?.message?.id ?: task?.sourceMsgId
    val accent = when {
        item.order == 0 -> if (dark) Color(0xFFFFB16B) else Color(0xFF934300)
        note?.kind == Attention.Kind.REPLY -> colors.primary
        else -> colors.onSurfaceVariant
    }
    val surface = if (lead) Modifier.clip(RoundedCornerShape(26.dp)).then(
        if (dark) Modifier.background(Brush.linearGradient(listOf(accent.copy(alpha = 0.16f), colors.surfaceContainerLow)))
        else Modifier.background(colors.surfaceContainerLow),
    ) else Modifier
    Row(modifier.fillMaxWidth().then(surface).clickable {
        if (source != null) onSource(source) else onMemos()
    }.padding(start = if (lead) 20.dp else 2.dp, end = if (lead) 8.dp else 0.dp,
        top = if (lead) if (dark) 22.dp else 20.dp else if (dark) 16.dp else 12.dp,
        bottom = if (lead) if (dark) 22.dp else 20.dp else if (dark) 16.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, color = accent, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(if (dark) 7.dp else 4.dp))
            Text(task?.text ?: note?.message?.content.orEmpty(),
                style = if (dark) {
                    if (lead) MaterialTheme.typography.titleLarge else MaterialTheme.typography.bodyLarge
                } else MaterialTheme.typography.bodyLarge.copy(fontSize = if (lead) 22.sp else 17.sp,
                    lineHeight = if (lead) 28.sp else 24.sp),
                fontWeight = if (lead) if (dark) FontWeight.Bold else FontWeight.SemiBold else FontWeight.Medium,
                maxLines = if (lead) 4 else 2, overflow = TextOverflow.Ellipsis)
            if (task != null) {
                Text(if (com.infoagent.ui.memos.isAiMemo(task.origin)) "AI 根据消息整理" else "手动待办",
                    modifier = Modifier.padding(top = 5.dp), style = MaterialTheme.typography.labelMedium,
                    color = if (com.infoagent.ui.memos.isAiMemo(task.origin)) colors.primary else colors.onSurfaceVariant)
            }
            if (source != null) {
                val origin = note?.message?.let { if (it.source == "paste") "粘贴" else if (it.appSource == "qq") "QQ" else "微信" }
                    ?: task?.sourceConv?.takeIf { it.isNotBlank() } ?: "消息"
                if (dark) LiquidTextButton(onClick = { onSource(source) }, modifier = Modifier.padding(top = 6.dp)) {
                    Text("$origin · 查看原话")
                } else Text("$origin · 查看原话", style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
            }
        }
        if (lead && dark) {
            LiquidTextButton(onClick = onDone) { Text(if (task == null) "已处理" else "完成") }
        } else LiquidIconButton(onClick = onDone) {
            Icon(Icons.Outlined.CheckCircleOutline, if (task == null) "标为已处理" else "完成待办",
                tint = colors.onSurfaceVariant, modifier = Modifier.size(26.dp))
        }
    }
}
