package com.infoagent.ui.memos

import android.widget.Toast
import androidx.room.withTransaction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.MemoItemEntity
import com.infoagent.data.repo.MemoRepository
import com.infoagent.data.repo.RefFocus
import com.infoagent.data.util.DayBoundary
import com.infoagent.remind.ReminderScheduler
import com.infoagent.ui.agent.RefFocusScreen
import com.infoagent.ui.design.LiquidButton
import com.infoagent.ui.design.LiquidOutlinedButton
import com.infoagent.ui.design.LiquidTextButton
import com.infoagent.ui.design.LocalDockInset
import com.infoagent.ui.design.WorkspaceMessage
import com.infoagent.ui.util.TimeFormat
import java.time.LocalDate
import java.time.LocalTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MemoDetailScreen(target: String, id: Long, onMemos: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext
    val db = remember(app) { InfoAgentDatabase.get(app) }
    val dao = remember(db) { db.memoDao() }
    val repo = remember(db) { MemoRepository(db) }
    val scope = rememberCoroutineScope()
    val dock = LocalDockInset.current
    var readFailed by remember(target, id) { mutableStateOf(false) }
    val observed = remember(dao, target, id) {
        when {
            target == "brief" && id > 0L -> db.briefMemoLinkDao().observeTarget(id)
            target == "item" && id > 0L -> dao.observeExactMemo(id)
            // Keep resolving the current ordinary relation; never promote it to a bare memo ID.
            target == "reminder" && id > 0L -> dao.observeMemoForReminder(id)
            else -> flowOf(emptyList())
        }
            .catch { error ->
                if (error is CancellationException) throw error
                readFailed = true
                emit(emptyList())
            }
    }
    val rows by observed.collectAsState(initial = null)
    val memo = rows?.singleOrNull()
    var edit by remember { mutableStateOf<MemoItemEntity?>(null) }
    var focus by remember { mutableStateOf<RefFocus?>(null) }
    var feedback by remember { mutableStateOf<String?>(null) }
    // A success receipt carries only status text, never a memo ID or a fallback link.
    var legacySaved by rememberSaveable(target, id) { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var canShowSource by remember(memo?.id) { mutableStateOf(false) }
    LaunchedEffect(memo?.id) {
        val item = memo ?: return@LaunchedEffect
        canShowSource = item.sourceMsgId != null || try {
            dao.sourcesOfMemo(item.id).isNotEmpty()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    fun save(memo: MemoItemEntity, changingText: Boolean, write: suspend (Long) -> Int) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                val now = maxOf(System.currentTimeMillis(), memo.updatedAt + 1)
                val affected = when (target) {
                    "brief" -> db.withTransaction {
                        // A stale editor cannot write to an unrelated restored memo with the same ID.
                        if (db.briefMemoLinkDao().forMemo(memo.id)?.id != id) 0 else write(now)
                    }
                    "reminder" -> db.withTransaction {
                        if (dao.memoForLegacyReminder(id) != memo) 0 else write(now)
                    }
                    else -> write(now)
                }
                if (affected != 1) {
                    feedback = "这条待办已变化，请返回详情确认后再操作"
                    return@launch
                }
                if (changingText) edit = null
                feedback = try {
                    val currentReminder = ReminderScheduler.sync(app, memo.id)
                    val message = when {
                        changingText -> "待办已保存"
                        memo.done == 0L -> "待办已完成"
                        else -> "已恢复为未完成"
                    }
                    if (target == "reminder" && currentReminder != id) legacySaved = message
                    if (changingText) "已保存" else "状态已更新"
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    if (target == "reminder") legacySaved = "待办已更新，提醒未同步"
                    "待办已更新，提醒未同步，请核对提醒设置"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                feedback = "待办没有保存成功，请重试"
            } finally {
                feedback?.takeIf { edit != null }?.let {
                    Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
                }
                busy = false
            }
        }
    }
    focus?.let { screen ->
        Box(Modifier.fillMaxSize().padding(bottom = dock)) {
            RefFocusScreen(screen, onClose = { focus = null })
        }
        return
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())
        .padding(start = 20.dp, end = 20.dp, bottom = dock + 20.dp).testTag("exact-memo-detail"),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        val completed = legacySaved
        if (target == "reminder" && completed != null) {
            // Once completing or moving supersedes the old schedule, show what happened instead
            // of redirecting to an ID that might now refer to a different task.
            WorkspaceMessage(completed, "可返回全部备忘查看。",
                actionLabel = "查看全部备忘", onAction = onMemos)
        } else if (memo == null) {
            if (target == "reminder" && busy) WorkspaceMessage("正在保存待办", "正在同步提醒。")
            else if (readFailed) WorkspaceMessage("没能读取待办", "请返回重试。")
            else if (rows == null) WorkspaceMessage("正在读取待办", "正在查找这条待办。")
            else WorkspaceMessage("找不到这条待办", "它可能已删除、归档，或这条提醒已失效。",
                actionLabel = "查看全部备忘", onAction = onMemos)
        } else {
            val due = memo.assignedTime
            Text(memo.text, style = MaterialTheme.typography.headlineSmall)
            Text(
                if (due == null) "没有设定截止时间" else {
                    val label = if (memo.origin == "AI") "截止时间（不自动设提醒）" else "截止时间"
                    label + " · " + DayBoundary.dayOf(due) + " " + TimeFormat.clock(due)
                },
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (due != null && memo.done == 0L && memo.origin != "AI") {
                val requested = com.infoagent.data.db.MemoScheduleTime.at(memo)
                Text(if (requested == null) "不提醒" else "计划提醒 · ${DayBoundary.dayOf(requested)} ${TimeFormat.clock(requested)}",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(if (memo.done == 0L) "待完成" else "已完成", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                LiquidButton(onClick = { edit = memo; feedback = null }, enabled = !busy) { Text("编辑待办") }
                LiquidOutlinedButton(onClick = {
                    save(memo, changingText = false) { now ->
                        dao.finishExactMemo(memo.id, memo.updatedAt, if (memo.done == 0L) 1L else 0L, now)
                    }
                }, enabled = !busy) { Text(if (memo.done == 0L) "标为完成" else "恢复为未完成") }
                if (canShowSource) LiquidTextButton(onClick = {
                    scope.launch {
                        try {
                            focus = repo.sourceFocus(memo)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            feedback = "未能读取原话，请重试"
                        }
                    }
                }) { Text("查看原话") }
            }
        }
        if (completed == null) feedback?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
    }
    edit?.let { draft ->
        var lead by remember(draft.id, draft.updatedAt) {
            mutableStateOf(draft.reminderLeadMinutes.takeIf { draft.assignedTime != null } ?: -1)
        }
        val day = draft.assignedTime?.let(DayBoundary::dayOf) ?: maxOf(draft.cycleDate, DayBoundary.today())
        MemoEditorDialog("编辑待办", draft.text, draft.assignedTime?.let(TimeFormat::clock).orEmpty(),
            onDismiss = { if (!busy) edit = null },
            onConfirm = { text, input ->
                val displayed = draft.assignedTime?.let(TimeFormat::clock)
                val time = if (displayed != null && input.trim().replace('：', ':') == displayed) {
                    draft.assignedTime
                } else parseDetailTime(day, input)
                if (input.isNotBlank() && time == null) {
                    Toast.makeText(context, "请输入正确时间，例如 08:30", Toast.LENGTH_SHORT).show()
                } else if (draft.origin != "AI" && lead >= 0 &&
                    (time != draft.assignedTime || lead != draft.reminderLeadMinutes) && !validReminderTime(time, lead)) {
                    Toast.makeText(context, "提醒时间须晚于现在，或选不提醒", Toast.LENGTH_SHORT).show()
                } else {
                    save(draft, changingText = true) { now ->
                        dao.editExactMemo(draft.id, draft.updatedAt, text.trim(), time, now, lead.takeUnless { draft.origin == "AI" })
                    }
                }
            },
            aiDeadline = draft.origin == "AI", dateLabel = day,
            reminderControl = if (draft.origin == "AI") null else ({ MemoReminderChoice(lead, !busy) { lead = it } }),
        )
    }
}

private fun parseDetailTime(day: String, raw: String): Long? {
    val normalized = raw.trim().replace('：', ':')
    val parts = normalized.split(':')
    if (parts.size != 2) return null
    val hour = parts[0].toIntOrNull() ?: return null
    val minute = parts[1].toIntOrNull() ?: return null
    if (hour !in 0..23 || minute !in 0..59) return null
    return LocalDate.parse(day).atTime(LocalTime.of(hour, minute)).atZone(DayBoundary.zone).toInstant().toEpochMilli()
}
