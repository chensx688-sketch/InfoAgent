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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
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
    onDelete: ((Long) -> Unit)? = null,
    editorHost: MemoryEditorHost = { dismiss, title, body, confirm, cancel ->
        AlertDialog(
            onDismissRequest = dismiss, title = title,
            text = { Column(Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState())) { body() } },
            confirmButton = confirm, dismissButton = cancel, modifier = Modifier.imePadding(),
        )
    },
    onExpire: ((Long) -> Unit)? = null,
    onRestore: ((Long) -> Unit)? = null,
    onFeedback: ((Long, Boolean) -> Unit)? = null,
    showTitle: Boolean = true,
) {
    val paneActive = com.infoagent.ui.nav.LocalWorkspacePaneActive.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    val consent = remember(context) {
        com.infoagent.agent.MemoryExtractionConsent(context, com.infoagent.data.db.InfoAgentDatabase.get(context))
    }
    var generation by remember(consent) { mutableStateOf(consent.current()) }
    var configuring by remember { mutableStateOf(false) }
    var selecting by remember { mutableStateOf(false) }
    var consentError by remember { mutableStateOf(false) }
    val selectedGeneration = generation?.takeIf { paneActive && configuring && selecting }
    val (localCandidates, approvedFingerprints) = if (selectedGeneration != null) {
        val day = com.infoagent.data.util.DayBoundary.today()
        val candidateFlow = remember(consent, day) { consent.candidates(day) }
        val approvalFlow = remember(consent, selectedGeneration) { consent.observe(selectedGeneration) }
        val local = candidateFlow.collectAsState(initial = emptyList()).value
        val approved = androidx.compose.runtime.key(selectedGeneration) {
            approvalFlow.collectAsState(initial = emptyList()).value.associate { it.memoId to it.fingerprint }
        }
        local to approved
    } else emptyList<com.infoagent.data.db.MemoItemEntity>() to emptyMap<Long, String>()
    var editingId by rememberSaveable { mutableStateOf<Long?>(null) }
    var writing by rememberSaveable { mutableStateOf(false) }
    var writingDraft by rememberSaveable { mutableStateOf("") }
    var editingDraft by rememberSaveable { mutableStateOf("") }
    var pendingDismiss by rememberSaveable { mutableStateOf<Long?>(null) }
    var pendingDelete by rememberSaveable { mutableStateOf<Long?>(null) }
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
        modifier = Modifier.fillMaxSize().testTag("memory-list"),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = LocalDockInset.current + 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item("memory-header") {
            if (!showTitle) {
                LiquidTextButton(onClick = ::startWriting) { Text("添加偏好") }
            } else WorkspaceHeader(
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
                    if (onExpire != null) LiquidTextButton(onClick = { onExpire(fact.id) }) {
                        Text("标为过期")
                    }
                    MemoryFeedbackActions(fact.id, onFeedback)
                    if (onDelete != null) LiquidTextButton(
                        onClick = { pendingDelete = fact.id },
                        modifier = Modifier.sizeIn(minWidth = 64.dp, minHeight = 48.dp).testTag("memory-delete:${fact.id}"),
                    ) { Text("删除", color = MaterialTheme.colorScheme.error) }
                }
            }
        }
        item("memory-nightly-consent") {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                WorkspaceRow(title = "夜间提炼", supportingText = if (generation != null) "已开启 · 仅限你当日逐条允许"
                    else "未开启 · 不发送备忘", onClick = { configuring = !configuring })
                if (configuring) {
                    Text(
                        "默认关闭。开启后，仅你在下方明确选择的当日手写临时备忘可能发送到已配置的模型，并消耗额度。" +
                            "不读取聊天、消息转来的待办或归档；记忆页添加偏好不需要开启。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    com.infoagent.ui.design.LiquidSwitch(
                        label = if (generation != null) "夜间提炼已开启" else "夜间提炼已关闭",
                        checked = generation != null,
                        onCheckedChange = { enabled ->
                            scope.launch {
                                consentError = !updateConsent { consent.setEnabled(enabled) }
                                generation = consent.current()
                                if (!enabled) selecting = false
                            }
                        },
                    )
                    if (consentError) Text("没能保存权限选择，请重试。", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error)
                    if (generation != null) {
                        LiquidTextButton(onClick = { selecting = !selecting }) {
                            Text(if (selecting) "收起可授权备忘" else "选择允许提炼的备忘")
                        }
                        if (selecting && localCandidates.isEmpty()) {
                            Text("没有可选的临时备忘。", style = MaterialTheme.typography.bodySmall)
                        }
                        localCandidates.forEach { memo ->
                            androidx.compose.runtime.key(memo.id, memo.createdAt, memo.text) {
                                val exactGeneration = requireNotNull(generation)
                                val approved = approvedFingerprints[memo.id] == consent.fingerprint(memo)
                                var saving by remember(exactGeneration, memo.id) { mutableStateOf(false) }
                                Text(memo.text, style = MaterialTheme.typography.bodyMedium)
                                com.infoagent.ui.design.LiquidSwitch(
                                    label = if (approved) "允许已开启：此备忘" else "允许提炼此备忘",
                                    checked = approved,
                                    enabled = !saving,
                                    onCheckedChange = { newValue ->
                                        if (!saving) {
                                            saving = true
                                            scope.launch {
                                                try {
                                                    consentError = !updateConsent {
                                                        consent.setApproved(exactGeneration, memo, newValue)
                                                    }
                                                } finally {
                                                    saving = false
                                                }
                                            }
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
        if (history.isNotEmpty()) {
            item("memory-history") { WorkspaceSectionHeading("历史记录", detail = "${history.size} 条") }
            items(history, key = { "history:${it.id}" }) { fact ->
                val state = if (fact.status == "DISMISSED") "已停用" else "已结束"
                Column {
                    WorkspaceRow(title = fact.factText.orEmpty(), supportingText = "${memoryLabel(fact)} · $state")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (onRestore != null && fact.validTo != null && fact.status != "DISMISSED") {
                            LiquidTextButton(onClick = { onRestore(fact.id) }) { Text("恢复有效") }
                        }
                        if (fact.validTo != null) MemoryFeedbackActions(fact.id, onFeedback)
                    }
                    if (onDelete != null) LiquidTextButton(
                        onClick = { pendingDelete = fact.id },
                        modifier = Modifier.sizeIn(minWidth = 64.dp, minHeight = 48.dp).testTag("memory-delete:${fact.id}"),
                    ) { Text("删除", color = MaterialTheme.colorScheme.error) }
                }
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

    val deleting = facts.firstOrNull { it.id == pendingDelete }
    if (paneActive && deleting != null && onDelete != null) {
        editorHost(
            { pendingDelete = null },
            { Text("永久删除这条记忆？") },
            {
                Text("删除后无法从历史记录恢复。已知旧来源不会再用于自动提炼；原备忘、既有简报和其他记忆仍保留。来源不明的旧记录或新的独立来源，无法识别为同一条。")
            },
            {
                LiquidTextButton(
                    onClick = { pendingDelete = null; onDelete(deleting.id) },
                    modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                ) { Text("永久删除", color = MaterialTheme.colorScheme.error) }
            },
            { LiquidTextButton(onClick = { pendingDelete = null }, modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)) { Text("取消") } },
        )
    }

}

private suspend fun updateConsent(action: suspend () -> Boolean): Boolean = try {
    action()
} catch (e: kotlinx.coroutines.CancellationException) {
    throw e
} catch (_: Exception) {
    false
}

internal fun isActiveMemory(fact: MemoryFactEntity): Boolean =
    fact.validTo == null && (fact.status == "ACTIVE" || fact.status == "EDITED")

@Composable
private fun MemoryFeedbackActions(id: Long, onFeedback: ((Long, Boolean) -> Unit)?) {
    if (onFeedback != null) {
        LiquidTextButton(onClick = { onFeedback(id, true) }) { Text("有用") }
        LiquidTextButton(onClick = { onFeedback(id, false) }) { Text("不太对") }
    }
}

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
