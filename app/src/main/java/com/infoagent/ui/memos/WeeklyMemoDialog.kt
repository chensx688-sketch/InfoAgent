package com.infoagent.ui.memos

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.repo.WeeklyMemoRepository
import com.infoagent.ui.design.LiquidTextButton
import com.infoagent.ui.design.NestedActionGroup
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun WeeklyMemoDialog(onClose: () -> Unit) {
    val app = LocalContext.current.applicationContext
    val repo = remember(app) { WeeklyMemoRepository(InfoAgentDatabase.get(app)) }
    val scope = rememberCoroutineScope()
    val rules by remember(repo) { repo.observeEnabled() }.collectAsState(initial = emptyList())
    val weekdays = listOf("一", "二", "三", "四", "五", "六", "日")
    var title by remember { mutableStateOf("") }
    var weekday by remember { mutableIntStateOf(1) }
    val listState = rememberLazyListState()
    var choose by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<com.infoagent.data.db.ManualWeeklyMemo?>(null) }
    fun save(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try { action() } catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = "未能保存，请重试" } finally { busy = false }
        }
    }
    AlertDialog(
        onDismissRequest = { if (!busy) onClose() },
        title = { Text("每周重复") },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 390.dp), state = listState, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    Column {
                        Text("从下一次匹配的星期开始，打开今日或备忘时添加当天条目。不补过去日期，不自动设提醒。")
                        OutlinedTextField(value = title, onValueChange = { if (it.length <= 120) title = it },
                            label = { Text("备忘内容") }, enabled = !busy)
                        LiquidTextButton(enabled = !busy, onClick = { choose = true }) { Text("每周${weekdays[weekday - 1]}") }
                        DropdownMenu(expanded = choose, onDismissRequest = { choose = false }) {
                            weekdays.forEachIndexed { index, label ->
                                DropdownMenuItem(text = { Text("每周$label") },
                                    onClick = { weekday = index + 1; choose = false })
                            }
                        }
                        LiquidTextButton(enabled = !busy && title.isNotBlank(), onClick = {
                            val text = title
                            val selected = weekday
                            val current = editing
                            save {
                                val result = if (current == null) {
                                    repo.add(text, selected)
                                    WeeklyMemoRepository.Edit.SAVED
                                } else repo.edit(current, text, selected)
                                when (result) {
                                    WeeklyMemoRepository.Edit.SAVED -> { editing = null; title = "" }
                                    WeeklyMemoRepository.Edit.DUPLICATE -> error = "已有相同的每周规则"
                                    WeeklyMemoRepository.Edit.UNAVAILABLE -> error = "这条规则已变更，请重新打开编辑"
                                }
                            }
                        }) { Text(if (editing == null) "添加每周规则" else "保存规则修改") }
                        if (editing != null) {
                            Text("仅修改之后的条目，已经生成的备忘不变。")
                            LiquidTextButton(enabled = !busy, onClick = {
                                editing = null; title = ""; error = null
                            }) { Text("取消编辑") }
                        }
                        error?.let { Text(it) }
                    }
                }
                items(rules, key = { it.id }) { rule ->
                    WeeklyRuleRow("每周${weekdays[rule.weekday - 1]}", rule.title, busy, onEdit = {
                        editing = rule; title = rule.title; weekday = rule.weekday; error = null
                        scope.launch { listState.scrollToItem(0) }
                    }) {
                        save {
                            repo.disable(rule.id)
                            if (editing?.id == rule.id) { editing = null; title = "" }
                        }
                    }
                }
            }
        },
        confirmButton = { LiquidTextButton(enabled = !busy, onClick = onClose) { Text("关闭") } },
    )
}

/** On narrow text layouts, a long title gets the full width before its own labeled action. */
@Composable
internal fun WeeklyRuleRow(
    dayLabel: String, title: String, busy: Boolean, onEdit: (() -> Unit)? = null, onStop: () -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val stack = maxWidth / LocalDensity.current.fontScale < if (onEdit == null) 240.dp else 300.dp
        val description = "$dayLabel · $title"
        val stop: @Composable () -> Unit = {
            LiquidTextButton(
                enabled = !busy,
                onClick = onStop,
                modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).semantics {
                    contentDescription = "停止重复：$description"
                },
            ) { Text("停止重复") }
        }
        val edit: @Composable () -> Unit = {
            if (onEdit != null) LiquidTextButton(
                enabled = !busy,
                onClick = onEdit,
                modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).semantics {
                    contentDescription = "编辑：$description"
                },
            ) { Text("编辑") }
        }
        if (stack) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(description, Modifier.fillMaxWidth())
                NestedActionGroup { edit(); stop() }
            }
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(description, Modifier.weight(1f))
                edit()
                stop()
            }
        }
    }
}
