package com.infoagent.ui.today

import com.infoagent.ui.design.LiquidTextButton
import com.infoagent.ui.design.LiquidIconButton
import androidx.activity.compose.BackHandler
import com.infoagent.capture.Attention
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
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
fun TodayScreen(
    onCapture: () -> Unit, vm: TodayViewModel = viewModel(), onOpenMemo: ((Long) -> Unit)? = null,
    onOwnHeader: (Boolean) -> Unit = {},
    onMemos: () -> Unit,
    agendaScroll: androidx.compose.foundation.lazy.LazyListState = rememberLazyListState(),
) {
    val paneActive = LocalWorkspacePaneActive.current
    var adding by rememberSaveable { mutableStateOf(false) }
    var source by rememberSaveable { mutableStateOf<Long?>(null) }
    SideEffect { onOwnHeader(source != null) }
    val openMemo = onOpenMemo ?: { _: Long -> onMemos() }
    val state by vm.state.collectAsState()
    val pendingReminders by vm.pendingReminders.collectAsState()
    var showPending by rememberSaveable { mutableStateOf(true) }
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
    var replyTarget by remember { mutableStateOf<AgendaItem.Note?>(null) }
    replyTarget?.let { note ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { replyTarget = null },
            title = { Text("处理待回复") },
            text = {
                Column {
                    Text("只处理这条消息，不会合并会话或判断新消息是否已回复。")
                    listOf(
                        com.infoagent.data.repo.ReplyChoice.REPLIED to "已回复",
                        com.infoagent.data.repo.ReplyChoice.NO_REPLY to "无需回复",
                        com.infoagent.data.repo.ReplyChoice.LATER to "稍后（暂隐藏 1 小时）",
                    ).forEach { (choice, label) ->
                        LiquidTextButton(onClick = {
                            replyTarget = null
                            scope.launch {
                                val saved = try {
                                    vm.chooseReply(note, choice)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) { null }
                                if (saved == null) {
                                    snackbar.showSnackbar("无法更新这条消息")
                                } else {
                                    snackbar.currentSnackbarData?.dismiss()
                                    if (snackbar.showSnackbar(label, "撤销",
                                            duration = SnackbarDuration.Short) == SnackbarResult.ActionPerformed) {
                                        try {
                                            if (!vm.undoReply(saved)) snackbar.showSnackbar("这条状态已有更新，未撤销")
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (_: Exception) {
                                            snackbar.showSnackbar("无法撤销这次处理")
                                        }
                                    }
                                }
                            }
                        }) { Text(label) }
                    }
                }
            },
            confirmButton = { LiquidTextButton(onClick = { replyTarget = null }) { Text("取消") } },
        )
    }
    val day = Instant.ofEpochMilli(current.now).atZone(ZoneId.systemDefault())
    val stamp = day.format(DateTimeFormatter.ofPattern("M月d日  EEEE", Locale.CHINA))
    val shownPending = if (showPending) pendingReminders.mapTo(hashSetOf()) { it.memoId } else emptySet()
    val tasks = current.items.filterIsInstance<AgendaItem.Task>().filterNot { it.memo.id in shownPending }
    val shelf = todayMemoShelf(tasks, current.freshAiMemos, current.now)
    val displayedMemoIds = shelf.mapTo(shownPending.toMutableSet()) { it.memo.id }
    val representedSources = shelf.mapNotNullTo(hashSetOf()) { it.memo.sourceMsgId }
    val sections = remember(current.items, displayedMemoIds, representedSources) {
        splitTodayAgenda(current.items.filterNot {
            when (it) {
                is AgendaItem.Task -> it.memo.id in displayedMemoIds
                is AgendaItem.Note -> it.receipt.message.id in representedSources
            }
        }, compact = true)
    }
    val access = NotificationAccess.isGranted(context)
    val connected = NotifyCaptureService.isConnected

    if (paneActive && adding) {
        val editor: com.infoagent.ui.memos.MemosViewModel = viewModel()
        com.infoagent.ui.memos.PlannedTempMemoDialog(
            title = "添加今日待办",
            onDismiss = { adding = false },
            onSave = editor::addPlannedTemp,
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
    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            state = agendaScroll,
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = bottom + 20.dp),
        ) {
            item("today-memos-shelf") {
                TodayMemoShelfHeader(stamp, onMemos, onAdd = { adding = true })
            }
            if (pendingReminders.isNotEmpty()) {
                item("today-due-reminders-heading") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("待处理提醒", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        LiquidTextButton(onClick = { showPending = !showPending }) {
                            Text(if (showPending) "收起提醒" else "展开提醒")
                        }
                    }
                }
                if (showPending) items(pendingReminders, key = { "pending:${it.epoch}:${it.reminderId}" }) { row ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(row.title, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                        LiquidTextButton(onClick = {
                            scope.launch {
                                val saved = try { vm.finishPending(row) }
                                catch (e: CancellationException) { throw e }
                                catch (_: Exception) { false }
                                if (!saved) snackbar.showSnackbar("这条待办已变化，请核对现在的提醒")
                            }
                        }) { Text("完成这条") }
                    }
                }
            }
            fun androidx.compose.foundation.lazy.LazyListScope.agendaRows(entries: List<AgendaItem>, hero: Boolean) {
                items(entries, key = { it.key }) { item ->
                    AgendaRow(item, hero, current.now, Modifier.animateItem(), onSource = { source = it }, onMemo = openMemo, onDone = done@{
                        if (item is AgendaItem.Note && item.receipt.kind == Attention.Kind.REPLY) {
                            replyTarget = item
                            return@done
                        }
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
                    })
                    if (!hero) HorizontalDivider()
                }
            }
            if (shelf.isEmpty()) {
                item("today-memos-empty") {
                    Text("今天还没有待办，可以手动添加。",
                        style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 10.dp))
                }
            } else {
                agendaRows(shelf.take(1), hero = true)
                agendaRows(shelf.drop(1), hero = false)
            }
            if (sections.lead != null) {
                item("today-other-priority") { AgendaHeading("其余要事") }
                agendaRows(listOf(sections.lead), hero = shelf.isEmpty())
            }
            if (sections.next.isNotEmpty()) agendaRows(sections.next, hero = false)
            for (group in sections.remaining) {
                item("agenda-section-" + group.title) { AgendaHeading(group.title, group.items.size) }
                agendaRows(group.items, hero = false)
            }
                item {
                    Spacer(Modifier.height(16.dp))
                    if (!access || !connected) LiquidTextButton(onClick = onCapture) {
                        Text(if (!access) "开启微信和 QQ 通知读取" else "通知监听已断开，点此检查")
                    }
                }
        }
        TodayFeedbackHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = bottom))
    }
}

@Composable
internal fun TodayFeedbackHost(state: SnackbarHostState, modifier: Modifier = Modifier) {
    SnackbarHost(state, modifier) { data ->
        BoxWithConstraints {
            val belowText = data.visuals.actionLabel != null &&
                (maxWidth < 350.dp || LocalDensity.current.fontScale >= 1.25f)
            Snackbar(data, actionOnNewLine = belowText)
        }
    }
}

/** Slots represent distinct real memos. If both kinds exist, neither crowds the other out. */
internal fun todayMemoShelf(
    ranked: List<AgendaItem.Task>, recentAiMemos: List<MemoItemEntity>, now: Long,
): List<AgendaItem.Task> {
    val candidates = (ranked + recentAiMemos.filter { it.done == 0L }.map { AgendaItem.Task(it, now) })
        .distinctBy { it.memo.id }
    val first = candidates.firstOrNull() ?: return emptyList()
    val firstAi = com.infoagent.ui.memos.isAiMemo(first.memo.origin)
    val second = candidates.firstOrNull { com.infoagent.ui.memos.isAiMemo(it.memo.origin) != firstAi }
        ?: candidates.getOrNull(1)
    return listOfNotNull(first, second)
}

@Composable
private fun TodayMemoShelfHeader(stamp: String, onMemos: () -> Unit, onAdd: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 8.dp).testTag("today-memos-shelf")) {
        Text(stamp, style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("备忘", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            LiquidTextButton(onClick = onMemos) { Text("全部备忘", maxLines = 1) }
            Spacer(Modifier.weight(1f))
            LiquidIconButton(onClick = onAdd) {
                Icon(Icons.Outlined.Add, "添加待办", tint = colors.primary, modifier = Modifier.size(22.dp))
            }
        }
    }
}

@Composable
private fun AgendaHeading(title: String, count: Int? = null) {
    Row(Modifier.fillMaxWidth().padding(top = 22.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
        if (count != null) Text("$count 项", style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun AgendaRow(item: AgendaItem, lead: Boolean, now: Long, modifier: Modifier, onSource: (Long) -> Unit,
    onMemo: (Long) -> Unit, onDone: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val dark = colors.background.luminance() < 0.5f
    val task = (item as? AgendaItem.Task)?.memo
    val note = (item as? AgendaItem.Note)?.receipt
    val due = task?.assignedTime
    val label = when {
        due == null -> if (task?.kind == "DAILY") "每日必做" else "待办"
        due < now -> "已到期  ·  " + TimeFormat.listTime(due)
        due - now <= 3_600_000L -> "即将到期  ·  " + TimeFormat.clock(due)
        else -> "待办  ·  " + TimeFormat.listTime(due)
    }
    val source = note?.message?.id ?: task?.sourceMsgId
    val accent = when {
        item.order == 0 -> if (dark) Color(0xFFFFB16B) else Color(0xFF934300)
        note?.kind == Attention.Kind.REPLY -> colors.primary
        else -> colors.onSurfaceVariant
    }
    val surface = if (lead) Modifier.clip(RoundedCornerShape(24.dp))
        .background(if (dark) Color(0xFF181818) else colors.surfaceContainer)
        .testTag("today-primary-agenda") else Modifier
    Row(modifier.fillMaxWidth().then(surface).clickable {
        if (task != null) onMemo(task.id) else source?.let(onSource)
    }.padding(start = if (lead) 20.dp else 2.dp, end = if (lead) 8.dp else 0.dp,
        top = if (lead) 14.dp else 8.dp,
        bottom = if (lead) 14.dp else 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            if (note == null) {
                Text(label, color = accent, fontSize = 13.sp, fontWeight = FontWeight.Medium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            } else {
                val metaStyle = LocalTextStyle.current.copy(fontSize = 13.sp, fontWeight = FontWeight.Medium)
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // The weighted left cluster cannot consume the fixed clock's allocation.
                    Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(7.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(note.kind.label, color = accent, style = metaStyle, maxLines = 1)
                        Text(note.message.peerName,
                            modifier = Modifier.weight(1f).testTag("today-note-peer-${note.message.id}"),
                            color = accent, style = metaStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Text(TimeFormat.clock(note.message.ts), color = accent, style = metaStyle,
                        maxLines = 1, softWrap = false,
                        modifier = Modifier.testTag("today-note-time-${note.message.id}"))
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(task?.text ?: note?.message?.content.orEmpty(),
                style = MaterialTheme.typography.bodyLarge.copy(fontSize = if (lead) 21.sp else 16.sp,
                    lineHeight = if (lead) 26.sp else 21.sp),
                fontWeight = if (lead) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            val ai = task != null && com.infoagent.ui.memos.isAiMemo(task.origin)
            if (source != null) {
                val origin = note?.message?.let {
                    if (it.source == "paste") "粘贴" else if (it.appSource == "qq") "QQ" else "微信"
                } ?: when (task?.sourceApp) {
                    "qq" -> "QQ"
                    "wechat" -> "微信"
                    else -> "消息"
                }
                val sourceLabel = if (ai) "AI 整理 · $origin · 查看原话" else "$origin · 查看原话"
                if (task == null) {
                    Text(sourceLabel, style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant, modifier = Modifier.padding(top = 3.dp))
                } else {
                    LiquidTextButton(onClick = { onSource(source) }) { Text(sourceLabel) }
                }
            } else if (ai) {
                Text("AI 整理", modifier = Modifier.padding(top = 3.dp),
                    style = MaterialTheme.typography.labelMedium, color = colors.primary)
            }
        }
        LiquidIconButton(onClick = onDone) {
            Icon(Icons.Outlined.CheckCircleOutline, if (task != null) "完成待办" else if (note?.kind == Attention.Kind.REPLY) "处理待回复" else "标为已处理",
                tint = colors.onSurfaceVariant, modifier = Modifier.size(26.dp))
        }
    }
}
