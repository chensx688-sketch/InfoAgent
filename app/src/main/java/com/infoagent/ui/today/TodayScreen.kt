package com.infoagent.ui.today

import com.infoagent.ui.design.LiquidTextButton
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
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.infoagent.data.util.DayBoundary
import com.infoagent.capture.Attention
import com.infoagent.capture.NotificationAccess
import com.infoagent.capture.NotifyCaptureService
import com.infoagent.data.repo.AgendaItem
import com.infoagent.data.repo.RefFocus
import com.infoagent.ui.agent.RefFocusScreen
import com.infoagent.ui.design.LocalDockInset
import com.infoagent.ui.util.TimeFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
fun TodayScreen(onMemos: () -> Unit, onCapture: () -> Unit, vm: TodayViewModel = viewModel()) {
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
    var adding by rememberSaveable { mutableStateOf(false) }
    var log by rememberSaveable { mutableStateOf(false) }
    var source by rememberSaveable { mutableStateOf<Long?>(null) }
    val agendaScroll = rememberLazyListState()
    val logScroll = rememberLazyListState()
    val bottom = LocalDockInset.current
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val day = Instant.ofEpochMilli(current.now).atZone(ZoneId.systemDefault())
    val stamp = day.format(DateTimeFormatter.ofPattern("M月d日  EEEE", Locale.CHINA))
    val rows = current.receipts
    val tasks = current.items.count { it is AgendaItem.Task }
    val replies = current.items.count { it is AgendaItem.Note && it.receipt.kind == Attention.Kind.REPLY }
    val access = NotificationAccess.isGranted(context)
    val connected = NotifyCaptureService.isConnected

    if (adding) {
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
        Box(Modifier.fillMaxSize().padding(bottom = bottom)) {
            RefFocusScreen(focus, onClose = { source = null })
        }
        return
    }
    BackHandler(log) { log = false }

    Box(Modifier.fillMaxSize()) {
        androidx.compose.animation.AnimatedContent(targetState = log, label = "receiptTransition") { showingLog ->
            LazyColumn(
                state = if (showingLog) logScroll else agendaScroll,
                contentPadding = PaddingValues(start = 18.dp, end = 18.dp, bottom = bottom + 20.dp),
            ) {
                item {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(if (showingLog) "收录明细" else stamp, color = colors.onSurfaceVariant, modifier = Modifier.weight(1f))
                        LiquidTextButton(onClick = { if (showingLog) log = false else onMemos() }) {
                            Text(if (showingLog) "返回今日" else "全部备忘")
                            Icon(Icons.Outlined.ChevronRight, null, Modifier.size(18.dp))
                        }
                        if (!showingLog) {
                            LiquidIconButton(onClick = { adding = true }) {
                                Icon(Icons.Outlined.Add, "添加今日待办", tint = colors.primary)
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
                            Text(row.kind.label, style = MaterialTheme.typography.labelMedium,
                                color = if (row.kind == Attention.Kind.REPLY || row.kind == Attention.Kind.IMPORTANT)
                                    colors.primary else colors.onSurfaceVariant)
                        }
                        HorizontalDivider()
                    }
                } else {
                    item {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("待办 $tasks   可能待回复 $replies   值得看 ${current.items.size - tasks - replies}",
                                modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                                color = colors.onSurfaceVariant)
                            LiquidTextButton(onClick = { log = true }) {
                                Text("收录 ${rows.size}")
                                Icon(Icons.Outlined.ChevronRight, "查看收录明细", Modifier.size(18.dp))
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                    }
                    if (current.items.isEmpty()) item {
                        Text(if (rows.isEmpty()) "今天还没有待处理的事项" else "已筛选，暂时没有要紧的事",
                            style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(vertical = 24.dp))
                    }
                    items(current.items, key = { it.key }) { item ->
                        val lead = item == current.items.first()
                        AgendaRow(item, lead, current.now, Modifier.animateItem(), onSource = { source = it }, onMemos = onMemos) {
                            scope.launch {
                                suspend fun save(done: Boolean): Boolean = try {
                                    vm.setDone(item, done)
                                    true
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    snackbar.showSnackbar("更新未完成，请核对事项与提醒状态")
                                    false
                                }
                                if (!save(true)) return@launch
                                snackbar.currentSnackbarData?.dismiss()
                                if (snackbar.showSnackbar("已处理", "撤销", duration = SnackbarDuration.Short) == SnackbarResult.ActionPerformed) {
                                    save(false)
                                }
                            }
                        }
                        if (!lead) HorizontalDivider()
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
    val surface = if (lead) Modifier.clip(RoundedCornerShape(26.dp))
        .background(Brush.linearGradient(listOf(accent.copy(alpha = 0.16f), colors.surfaceContainerLow)))
        else Modifier
    Row(modifier.fillMaxWidth().then(surface).clickable {
        if (source != null) onSource(source) else onMemos()
    }.padding(start = if (lead) 20.dp else 2.dp, end = if (lead) 8.dp else 0.dp,
        top = if (lead) 22.dp else 16.dp, bottom = if (lead) 22.dp else 16.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, color = accent, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(7.dp))
            Text(task?.text ?: note?.message?.content.orEmpty(),
                style = if (lead) MaterialTheme.typography.titleLarge else MaterialTheme.typography.bodyLarge,
                fontWeight = if (lead) FontWeight.Bold else FontWeight.Medium,
                maxLines = if (lead) 4 else 2, overflow = TextOverflow.Ellipsis)
            if (source != null) {
                val origin = note?.message?.let { if (it.source == "paste") "粘贴" else if (it.appSource == "qq") "QQ" else "微信" }
                    ?: task?.sourceConv?.takeIf { it.isNotBlank() } ?: "消息"
                Text("$origin  ·  查看原话", style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
            }
        }
        LiquidIconButton(onClick = onDone) {
            Icon(Icons.Outlined.CheckCircleOutline, if (task == null) "标为已处理" else "完成待办",
                tint = colors.onSurfaceVariant, modifier = Modifier.size(26.dp))
        }
    }
}
