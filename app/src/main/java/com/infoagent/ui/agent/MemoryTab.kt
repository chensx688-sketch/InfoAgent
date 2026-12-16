package com.infoagent.ui.agent

import com.infoagent.ui.design.LiquidTextButton
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import com.infoagent.ui.design.WorkspaceHeader
import com.infoagent.ui.design.WorkspaceMessage
import com.infoagent.ui.design.WorkspaceSectionHeading
import com.infoagent.ui.design.WorkspaceToolbarAction
import com.infoagent.ui.design.WorkspaceRow
import androidx.compose.material.icons.outlined.Add
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import com.infoagent.ui.design.LocalDockInset
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.infoagent.data.db.MemoryFactEntity

internal typealias MemoryEditorHost = @Composable (
    onDismiss: () -> Unit,
    title: @Composable () -> Unit,
    body: @Composable () -> Unit,
    confirm: @Composable () -> Unit,
    cancel: @Composable () -> Unit,
) -> Unit

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MemoryTab(
    facts: List<MemoryFactEntity>,
    message: String?,
    onDismiss: (Long) -> Unit,
    onEdit: (Long, String) -> Unit,
    onRemember: (String) -> Unit,
    onClearMessage: () -> Unit,
    editorHost: MemoryEditorHost = { dismiss, title, body, confirm, cancel ->
        AlertDialog(onDismissRequest = dismiss, title = title, text = body, confirmButton = confirm, dismissButton = cancel)
    },
) {
    val paneActive = com.infoagent.ui.nav.LocalWorkspacePaneActive.current
    var editing by remember { mutableStateOf<MemoryFactEntity?>(null) }
    var writing by remember { mutableStateOf(false) }
    if (paneActive && writing) {
        var draft by remember { mutableStateOf("") }
        editorHost(
            { writing = false },
            { Text("记住一条偏好") },
            {
                Column {
                    OutlinedTextField(value = draft, onValueChange = { draft = it.take(160) },
                        modifier = Modifier.testTag("memory-add-input"),
                        label = { Text("简报偏好") },
                        placeholder = { Text("例如，优先摘要老师发的实训安排") })
                    Text("近期主动记录的偏好会优先供简报参考，不会创建待办或闹钟。",
                        style = MaterialTheme.typography.bodySmall)
                }
            },
            {
                LiquidTextButton(enabled = draft.isNotBlank(), onClick = { onRemember(draft); writing = false }) { Text("记住") }
            },
            { LiquidTextButton(onClick = { writing = false }) { Text("取消") } },
        )
    }
    val active = remember(facts) { facts.filter(::isActiveMemory) }
    val history = remember(facts) { facts.filterNot(::isActiveMemory) }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = LocalDockInset.current + 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item("memory-header") {
            WorkspaceHeader(
                title = "长期记忆",
                subtitle = "告诉简报平时什么值得关注。",
            ) {
                WorkspaceToolbarAction("添加偏好", onClick = { writing = true }) {
                    Icon(Icons.Outlined.Add, contentDescription = null)
                }
            }
        }
        message?.let { status ->
            item("memory-feedback") {
                WorkspaceMessage(
                    title = "记忆更新",
                    body = status,
                    actionLabel = "知道了",
                    onAction = onClearMessage,
                )
            }
        }
        item("memory-active") {
            WorkspaceSectionHeading("生效中", detail = "${active.size} 条")
            if (active.isEmpty()) {
                WorkspaceMessage(
                    title = "还没有生效的记忆",
                    body = "可以添加偏好，也可以让简报从重复出现的习惯中学习。",
                    actionLabel = "添加偏好",
                    onAction = { writing = true },
                )
            }
        }
        items(active, key = { "active:${it.id}" }) { fact ->
            Column {
                WorkspaceRow(
                    title = fact.factText.orEmpty(),
                    supportingText = memoryLabel(fact),
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LiquidTextButton(onClick = { editing = fact }) { Text("编辑") }
                    LiquidTextButton(onClick = { onDismiss(fact.id) }) { Text("停用") }
                }
            }
        }
        if (history.isNotEmpty()) {
            item("memory-history") { WorkspaceSectionHeading("历史记录", detail = "${history.size} 条") }
            items(history, key = { "history:${it.id}" }) { fact ->
                val state = if (fact.status == "DISMISSED") "已停用" else "已结束"
                WorkspaceRow(title = fact.factText.orEmpty(), supportingText = "${memoryLabel(fact)} · $state")
            }
        }
    }
    editing?.takeIf { paneActive }?.let { fact ->
        var text by remember(fact.id) { mutableStateOf(fact.factText.orEmpty()) }
        editorHost(
            { editing = null },
            { Text("编辑记忆") },
            {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it.take(160) },
                    modifier = Modifier.fillMaxWidth().testTag("memory-edit-input"),
                    label = { Text("事实描述") },
                )
            },
            {
                LiquidTextButton(enabled = text.isNotBlank(), onClick = { onEdit(fact.id, text); editing = null }) { Text("保存") }
            },
            { LiquidTextButton(onClick = { editing = null }) { Text("取消") } },
        )
    }
}

internal fun isActiveMemory(fact: MemoryFactEntity): Boolean =
    fact.validTo == null && (fact.status == "ACTIVE" || fact.status == "EDITED")

private fun memoryLabel(fact: MemoryFactEntity): String =
    if (fact.sourceRefs == "user") "你添加的偏好" else when (fact.category) {
        "HABIT" -> "自动提取 · 习惯"
        "PREFERENCE" -> "自动提取 · 偏好"
        "RELATION" -> "自动提取 · 关系"
        else -> "自动提取 · 规律"
    }
