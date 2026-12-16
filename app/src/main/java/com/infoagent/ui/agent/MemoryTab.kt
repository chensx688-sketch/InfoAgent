package com.infoagent.ui.agent
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.saveable.rememberSaveable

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
        AlertDialog(
            onDismissRequest = dismiss, title = title,
            text = { Column(Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState())) { body() } },
            confirmButton = confirm, dismissButton = cancel, modifier = Modifier.imePadding(),
        )
    },
) {
    val paneActive = com.infoagent.ui.nav.LocalWorkspacePaneActive.current
    var editingId by rememberSaveable { mutableStateOf<Long?>(null) }
    var writing by rememberSaveable { mutableStateOf(false) }
    var writingDraft by rememberSaveable { mutableStateOf("") }
    var editingDraft by rememberSaveable { mutableStateOf("") }
    var pendingDismiss by rememberSaveable { mutableStateOf<Long?>(null) }
    fun startWriting() { writingDraft = ""; writing = true }
    if (paneActive && writing) {
        val draft = writingDraft
        editorHost(
            { writing = false },
            { Text("记住一条偏好") },
            {
                Column {
                    OutlinedTextField(value = draft, onValueChange = { writingDraft = it.take(160) },
                        modifier = Modifier.fillMaxWidth().testTag("memory-add-input"),
                        label = { Text("简报偏好") },
                        placeholder = { Text("例如，优先摘要老师发的实训安排") })
                    Text("近期主动记录的偏好会优先供简报参考，不会创建待办或闹钟。",
                        style = MaterialTheme.typography.bodySmall)
                }
            },
            {
                LiquidTextButton(enabled = draft.isNotBlank(), modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp), onClick = { onRemember(draft.trim()); writing = false }) { Text("记住") }
            },
            { LiquidTextButton(onClick = { writing = false }, modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)) { Text("取消") } },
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
            ) {
                WorkspaceToolbarAction("添加偏好", onClick = ::startWriting) {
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
            if (active.isNotEmpty()) {
                WorkspaceSectionHeading("生效中", detail = "${active.size} 条")
            } else {
                WorkspaceMessage(
                    title = "还没有生效的记忆",
                    body = "添加一条偏好，让以后的简报知道你更关心什么。",
                    actionLabel = "添加偏好",
                    onAction = ::startWriting,
                )
            }
        }
        items(active, key = { "active:${it.id}" }) { fact ->
            Column {
                WorkspaceRow(
                    title = fact.factText.orEmpty(),
                    supportingText = memoryLabel(fact),
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    LiquidTextButton(
                        onClick = { editingDraft = fact.factText.orEmpty(); editingId = fact.id },
                        modifier = Modifier.sizeIn(minWidth = 64.dp, minHeight = 48.dp),
                    ) { Text("编辑") }
                    LiquidTextButton(
                        onClick = { pendingDismiss = fact.id },
                        modifier = Modifier.sizeIn(minWidth = 64.dp, minHeight = 48.dp),
                    ) { Text("停用", color = MaterialTheme.colorScheme.error) }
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
    active.firstOrNull { it.id == editingId }?.takeIf { paneActive }?.let { fact ->
        editorHost(
            { editingId = null },
            { Text("编辑记忆") },
            {
                OutlinedTextField(value = editingDraft, onValueChange = { editingDraft = it.take(160) },
                    modifier = Modifier.fillMaxWidth().testTag("memory-edit-input"),
                    label = { Text("事实描述") })
            },
            {
                LiquidTextButton(enabled = editingDraft.isNotBlank(),
                    onClick = { onEdit(fact.id, editingDraft.trim()); editingId = null },
                    modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)) { Text("保存") }
            },
            { LiquidTextButton(onClick = { editingId = null },
                modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)) { Text("取消") } },
        )
    }
    active.firstOrNull { it.id == pendingDismiss }?.takeIf { paneActive }?.let { fact ->
        editorHost(
            { pendingDismiss = null },
            { Text("停用这条记忆？") },
            { Text("停用后这条记忆不再生效，原记录仍在历史记录中。") },
            { LiquidTextButton(onClick = { pendingDismiss = null; onDismiss(fact.id) },
                modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)) {
                Text("确认停用", color = MaterialTheme.colorScheme.error)
            } },
            { LiquidTextButton(onClick = { pendingDismiss = null },
                modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)) { Text("取消") } },
        )
    }

}

internal fun isActiveMemory(fact: MemoryFactEntity): Boolean =
    fact.validTo == null && (fact.status == "ACTIVE" || fact.status == "EDITED")

private fun memoryLabel(fact: MemoryFactEntity): String =
    if (fact.sourceRefs == "user") "你添加的偏好" else {
        val sources = fact.sourceRefs.orEmpty().split(',').map { it.trim() }.distinct()
            .count { ref -> ref.substringBefore(':') in setOf("memo", "archive") &&
                ref.substringAfter(':', "").toLongOrNull()?.let { it > 0 } == true }
        val category = when (fact.category) {
            "HABIT" -> "习惯"
            "PREFERENCE" -> "偏好"
            "RELATION" -> "关系"
            else -> "规律"
        }
        "自动提取 · $category · 仅本机" + if (sources == 0) "" else " · $sources 条备忘依据"
    }
