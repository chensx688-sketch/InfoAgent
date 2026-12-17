package com.infoagent.ui.messages

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.infoagent.data.db.MemoItemEntity
import com.infoagent.data.db.WechatMessageEntity
import com.infoagent.ui.design.AppCard
import com.infoagent.ui.design.LiquidTextButton
import com.infoagent.ui.util.TimeFormat
import kotlinx.coroutines.CancellationException

internal enum class QuerySource(val label: String, val app: String?) {
    All("全部来源", null), Wechat("微信", "wechat"), Qq("QQ", "qq"),
}

internal data class AiProcessingRecord(val id: Long, val updatedAt: Long, val attempts: Int)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AiInbox(
    loadHistory: suspend () -> List<AiProcessingRecord>,
    memos: List<MemoItemEntity>,
    expanded: Boolean,
    onToggle: () -> Unit,
    onOpenAiMemos: (() -> Unit)?,
    onOriginals: (Long) -> Unit,
) {
    var showHistory by remember { mutableStateOf(false) }
    if (showHistory) AiProcessingHistory(loadHistory) { showHistory = false }
    AppCard(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
            Text("AI 整理", style = MaterialTheme.typography.titleMedium)
            memos.firstOrNull()?.let { Text(it.text, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                LiquidTextButton(onClick = { showHistory = true }) { Text("处理记录") }
                if (memos.isNotEmpty()) LiquidTextButton(onClick = onToggle) { Text(if (expanded) "收起" else "已生成的待办") }
                if (memos.isNotEmpty() && onOpenAiMemos != null) LiquidTextButton(onClick = onOpenAiMemos) { Text("去备忘") }
            }
            if (expanded) LazyColumn(Modifier.fillMaxWidth().heightIn(max = 180.dp)) {
                items(memos, key = { it.id }) { memo ->
                    Text(memo.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    LiquidTextButton(onClick = { onOriginals(memo.id) }) { Text("看原话") }
                }
            }
        }
    }
}

@Composable
internal fun AiProcessingHistory(
    load: suspend () -> List<AiProcessingRecord>,
    onClose: () -> Unit,
) {
    var reload by remember { mutableStateOf(0) }
    var result by remember { mutableStateOf<Result<List<AiProcessingRecord>>?>(null) }
    LaunchedEffect(reload) {
        result = null
        result = try {
            Result.success(load())
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Result.failure(IllegalStateException("History unavailable"))
        }
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("AI 整理处理记录") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("仅显示近期已记录的失败批次，不显示原话，也不代表某条消息正在处理。旧批次不支持安全重发。")
                val current = result
                val records = current?.getOrNull()
                when {
                    current == null -> Text("正在读取处理记录…")
                    current.isFailure -> Text("读取失败，请重新读取。")
                    records.isNullOrEmpty() -> Text("没有读到近期已记录的失败批次。")
                    else -> LazyColumn(Modifier.heightIn(max = 240.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(records, key = { it.id }) { row ->
                            Text("批次 #${row.id} · ${TimeFormat.listTime(row.updatedAt)}" +
                                if (row.attempts > 0) " · 失败 ${row.attempts} 次" else " · 已记录失败")
                        }
                    }
                }
            }
        },
        dismissButton = { LiquidTextButton(onClick = { reload++ }) { Text("重新读取") } },
        confirmButton = { LiquidTextButton(onClick = onClose) { Text("关闭") } },
    )
}

@Composable
internal fun AiMessageOriginals(
    vm: MessagesViewModel,
    id: Long,
    onDismiss: () -> Unit,
    onOpen: (WechatMessageEntity) -> Unit,
) {
    var messages by remember(id) { mutableStateOf<List<WechatMessageEntity>?>(null) }
    var error by remember(id) { mutableStateOf(false) }
    LaunchedEffect(id) {
        try {
            messages = vm.aiMemoOriginals(id)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = true
        }
    }
    val originalIds = remember(messages) { messages.orEmpty().map { it.id } }
    val liveIds = key(originalIds) {
        val ids by remember(vm, originalIds) { vm.visibleOriginalIds(originalIds) }.collectAsState(initial = null)
        ids
    }
    val currentIds = remember(liveIds) { liveIds?.value.orEmpty().toHashSet() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("生成待办的原话") },
        text = {
            val rows = messages
            when {
                error -> Text("原话读取失败")
                rows == null -> Text("正在读取原话…")
                rows.isEmpty() -> Text("这条待办关联的原话已不存在")
                else -> LazyColumn(Modifier.heightIn(max = 280.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(rows, key = { it.id }) { message ->
                        AppCard(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(sourceTitle(message), style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                val visible = message.id in currentIds
                                Text(
                                    when {
                                        liveIds == null -> "正在读取原话…"
                                        liveIds.failed -> "未能读取原话，请关闭后重试"
                                        !visible -> "原话已撤回或删除"
                                        else -> visibleOriginal(message)
                                    },
                                    maxLines = 3, overflow = TextOverflow.Ellipsis,
                                )
                                if (visible) LiquidTextButton(onClick = { onOpen(message) }) { Text("展开原话") }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { LiquidTextButton(onClick = onDismiss) { Text("关闭") } },
    )
}

@Composable
internal fun OriginalMessageDialog(
    message: WechatMessageEntity,
    onDismiss: () -> Unit,
    onOpenConversation: () -> Unit,
    onCopy: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("消息原话") },
        text = {
            LazyColumn(Modifier.heightIn(max = 300.dp)) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(sourceTitle(message), style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(visibleOriginal(message), style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        },
        confirmButton = { LiquidTextButton(onClick = onOpenConversation) { Text(if (message.source == "notification" && message.appSource in setOf("wechat", "qq")) "打开会话" else "查看此条") } },
        dismissButton = {
            if (message.recalled == 0L) LiquidTextButton(onClick = onCopy) { Text("复制") }
        },
    )
}

private fun sourceTitle(message: WechatMessageEntity): String {
    return listOf(historySourceLabel(message.appSource, message.source), message.peerName.ifBlank { message.peerId }, MessageTranscript.speakerOf(message), TimeFormat.clock(message.ts))
        .filter { it.isNotBlank() }.joinToString(" · ")
}

internal fun visibleOriginal(message: WechatMessageEntity): String =
    if (message.recalled != 0L) "这条消息已撤回" else message.content
