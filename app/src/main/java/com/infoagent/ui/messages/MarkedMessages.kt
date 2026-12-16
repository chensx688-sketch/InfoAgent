package com.infoagent.ui.messages

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.infoagent.data.db.WechatMessageEntity
import com.infoagent.ui.design.LiquidFilterChip
import com.infoagent.ui.design.LiquidTextButton
import com.infoagent.ui.design.WorkspaceMessage
import com.infoagent.ui.design.WorkspaceRow
import com.infoagent.ui.util.TimeFormat
import kotlinx.coroutines.CancellationException

/** Read local markings by exact message id. This view never invokes model/capture or guesses a conversation. */
@Composable
internal fun MarkedMessages(vm: MessagesViewModel, dock: Dp, onFeedback: (String) -> Unit) {
    var flag by rememberSaveable { mutableStateOf(2L) }
    var limit by rememberSaveable { mutableStateOf(60) }
    var retry by remember { mutableStateOf(0) }
    var focusedId by rememberSaveable { mutableStateOf<Long?>(null) }
    var rows by remember(flag, retry) { mutableStateOf<List<WechatMessageEntity>?>(null) }
    var failed by remember(flag, retry) { mutableStateOf(false) }
    val listState = rememberLazyListState()
    LaunchedEffect(flag, limit, retry) {
        try {
            vm.marked(flag, limit + 1).collect {
                rows = it
                failed = false
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        }
    }
    LaunchedEffect(flag) { listState.scrollToItem(0) }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((value, title) in listOf(2L to "稍后看", 1L to "重要")) {
                LiquidFilterChip(selected = flag == value, onClick = { flag = value; limit = 60 },
                    label = { Text(title) })
            }
        }
        val list = rows
        when {
            failed -> WorkspaceMessage("没能读取标记", "你的标记没有改动。",
                modifier = Modifier.padding(horizontal = 20.dp), actionLabel = "重试",
                onAction = { retry++ })
            list == null -> WorkspaceMessage("正在读取标记", "仅查看本机标记的消息。",
                modifier = Modifier.padding(horizontal = 20.dp))
            list.isEmpty() -> WorkspaceMessage(
                if (flag == 2L) "还没有稍后看" else "还没有重要消息",
                "长按一条消息就能标记，前几天的标记也会留在这里。",
                modifier = Modifier.padding(horizontal = 20.dp),
            )
            else -> LazyColumn(Modifier.fillMaxSize(), state = listState,
                contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = dock + 16.dp)) {
                items(list.take(limit), key = { it.id }) { message ->
                    Column(Modifier.fillMaxWidth()) {
                        WorkspaceRow(
                            title = listOf(message.peerName.ifBlank { message.peerId },
                                historySourceLabel(message.appSource, message.source), TimeFormat.listTime(message.ts))
                                .joinToString(" · "),
                            onClick = { focusedId = message.id },
                        ) {
                            Text("原话", style = MaterialTheme.typography.labelMedium)
                        }
                        Text(message.content, Modifier.padding(top = 5.dp),
                            style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        LiquidTextButton(onClick = { vm.clearMarked(message.id, flag, onFeedback) }) { Text("取消标记") }
                    }
                }
                if (list.size > limit) item {
                    LiquidTextButton(onClick = { limit += 60 }) { Text("加载更早的标记") }
                }
            }
        }
    }
    focusedId?.let { id ->
        // Re-read this exact row so a recalled/deleted message does not survive in the dialog.
        val observed = remember(id) { vm.markedOriginal(id) }
        val messages by observed.collectAsState(initial = null)
        val body = messages?.firstOrNull()?.let(::visibleOriginal)
        AlertDialog(
            onDismissRequest = { focusedId = null },
            title = { Text("消息原话") },
            text = {
                LazyColumn(Modifier.heightIn(max = 300.dp)) {
                    item { Text(body ?: if (messages == null) "读取中…" else "这条消息已不在本机") }
                }
            },
            confirmButton = { LiquidTextButton(onClick = { focusedId = null }) { Text("关闭") } },
        )
    }
}
