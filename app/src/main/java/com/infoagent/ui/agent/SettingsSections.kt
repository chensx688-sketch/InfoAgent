package com.infoagent.ui.agent
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import com.infoagent.ui.design.LiquidSwitch

import com.infoagent.ui.design.LiquidTextButton
import com.infoagent.ui.design.LiquidButton
import com.infoagent.ui.design.LiquidOutlinedButton
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.ThumbDown
import androidx.compose.material.icons.outlined.ThumbUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.infoagent.capture.CaptureScopeGuard
import com.infoagent.agent.BriefRun
import com.infoagent.agent.model.Brief
import com.infoagent.agent.model.TimelineItem
import com.infoagent.data.db.MemoryFactEntity
import com.infoagent.ui.util.TimeFormat
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@Composable
internal fun CaptureScopeSection(context: android.content.Context) {
    val db = remember { com.infoagent.data.db.InfoAgentDatabase.get(context.applicationContext) }
    val guard = remember(db) { CaptureScopeGuard(db) }
    val conversations by db.messageDao().observeConversations()
        .collectAsState(initial = emptyList())
    var expanded by remember { mutableStateOf(false) }
    var scopeNotice by remember { mutableStateOf<String?>(null) }
    var scopeBusy by remember { mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val active = conversations.filter { it.muted != 1L }
    val mutedCount = conversations.size - active.size

    Text("采集范围", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
    Text(
        "决定哪些会话的通知可以采集。关闭某个群聊或个人后，不再采集其新通知，已存历史保留。" +
            "允许 ${active.size} 个" + if (mutedCount > 0) "，关闭 $mutedCount 个" else "",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (conversations.isEmpty()) {
        Text(
            "还没有会话记录，等收到通知后再来设置。",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp),
        )
        return
    }
    LiquidTextButton(onClick = { expanded = !expanded }, modifier = Modifier.padding(top = 2.dp)) {
        Text(if (expanded) "收起列表" else "选择要采集的群聊 / 个人（${conversations.size}）")
    }
    if (!expanded) return

    val visible = conversations.take(60)
    val peerIds = visible.map { it.peerId }
    val evidenceFlow = remember(guard, peerIds) {
        guard.observe(peerIds).map { Result.success(it) }.catch { emit(Result.failure(it)) }
    }
    val evidence by evidenceFlow.collectAsState(initial = null)
    scopeNotice?.let {
        Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    visible.forEach { conv ->
        val sources = evidence?.getOrNull()?.get(conv.peerId).orEmpty()
        val singleSource = sources.singleOrNull()
        val on = conv.muted != 1L
        Row(
            Modifier.fillMaxWidth().padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    conv.name.ifBlank { conv.peerId },
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
                Text(
                    when {
                        evidence == null -> "正在核对通知来源"
                        evidence?.isFailure == true -> "通知来源读取失败，保留现有设置"
                        sources.size > 1 -> "微信和 QQ 有同名记录，保留现有设置，不可在这里切换"
                        singleSource == null -> "没有可确认的通知来源，保留现有设置"
                        else -> "仅有 ${singleSource.label} 通知记录 · 旧规则按会话名称"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            LiquidSwitch(
                label = "采集 ${conv.name} 的通知",
                checked = on,
                enabled = singleSource != null && !scopeBusy,
                onCheckedChange = { checked ->
                    val source = singleSource
                    if (source != null && !scopeBusy) {
                        scopeBusy = true
                        scopeNotice = null
                        scope.launch {
                            try {
                                if (guard.change(conv.peerId, source, muted = !checked) != CaptureScopeGuard.Mutation.APPLIED) {
                                    scopeNotice = "通知来源已变化，未更改采集设置。"
                                }
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                scopeNotice = "无法更改采集设置，原设置保留。"
                            } finally {
                                scopeBusy = false
                            }
                        }
                    }
                },
            )
        }
    }
    if (conversations.size > 60) {
        Text(
            "这里仅列出前 60 个会话，其余保持原有设置。",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Explicit requests only; this screen never reads messages or starts a lookup by itself. */
@Composable
internal fun EnrichSettingsSection(context: android.content.Context) {
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val settings = remember { com.infoagent.enrich.EnrichSettings(context.applicationContext) }
    var loaded by remember { mutableStateOf(false) }
    var hasSavedKey by remember { mutableStateOf(false) }
    var keyEntry by remember { mutableStateOf("") }
    var endpoint by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    androidx.compose.runtime.LaunchedEffect(Unit) {
        val cfg = settings.load()
        hasSavedKey = cfg.searchEnabled
        if (cfg.searchKey.isNotBlank() && !hasSavedKey) result = "旧搜索 Key 未确认服务地址，请重新填写后保存。"
        endpoint = cfg.searchEndpoint
        loaded = true
    }

    Text("只提交你在这里输入的关键词。简报不会自动联网查天气或搜索。",
        style = MaterialTheme.typography.bodySmall)
    OutlinedTextField(value = keyEntry, onValueChange = { keyEntry = it },
        label = { Text(if (hasSavedKey) "搜索 Key（已保存，可留空）" else "搜索 Key") },
        visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        singleLine = true,
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
    OutlinedTextField(value = endpoint, onValueChange = { endpoint = it },
        label = { Text("搜索接口地址") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        singleLine = true,
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
    OutlinedTextField(value = query, onValueChange = { query = it },
        label = { Text("要查什么") }, singleLine = true,
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
    SettingsActions(Modifier.padding(top = 10.dp)) {
        LiquidOutlinedButton(enabled = loaded && !busy, onClick = {
            focusManager.clearFocus()
            scope.launch {
                busy = true
                try {
                    val stored = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        settings.save(keyEntry, endpoint)
                    }
                    if (!stored) {
                        result = "请输入有效的 HTTPS 地址，切换服务需重填搜索 Key。"
                        return@launch
                    }
                    hasSavedKey = settings.load().searchEnabled
                    keyEntry = ""
                    result = "已保存"
                } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) { result = "无法保存搜索配置，请重试。" }
                finally { busy = false }
            }
        }) { Text("保存配置") }
        LiquidOutlinedButton(enabled = loaded && !busy, onClick = {
            scope.launch {
                busy = true
                try {
                    val cleared = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { settings.clearSearchKey() }
                    if (cleared) { hasSavedKey = false; keyEntry = "" }
                    result = if (cleared) "搜索 Key 已清除" else "无法清除搜索 Key，请重试。"
                } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) { result = "无法清除搜索 Key，请重试。" }
                finally { busy = false }
            }
        }) { Text("清除搜索 Key") }
        LiquidButton(enabled = loaded && !busy && query.isNotBlank() && (hasSavedKey || keyEntry.isNotBlank()),
            onClick = {
                focusManager.clearFocus()
                val requested = query.trim().take(160)
                val requestKey = keyEntry
                val requestEndpoint = endpoint
                scope.launch {
                    busy = true
                    try {
                        val saved = settings.load()
                        val config = com.infoagent.enrich.SearchCredentialPolicy.bind(saved, requestEndpoint, requestKey)
                        if (config == null) {
                            result = "请输入有效的 HTTPS 地址，切换服务需重填搜索 Key。"
                            return@launch
                        }
                        val outcome = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            com.infoagent.enrich.SearchClient().searchDetailed(config, requested)
                        }
                        result = outcome.line ?: outcome.error ?: "没有查到结果"
                    } finally { busy = false }
                }
            }) { Text(if (busy) "请稍候" else "联网搜索") }
    }
    result?.let { Text(it, style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.padding(top = 8.dp)) }
}
