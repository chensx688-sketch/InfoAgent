package com.infoagent.ui.agent
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import com.infoagent.ui.design.LiquidSwitch

import com.infoagent.ui.design.LiquidTextButton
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
import com.infoagent.capture.CaptureScopePage
import com.infoagent.agent.BriefRun
import com.infoagent.agent.model.Brief
import com.infoagent.agent.model.TimelineItem
import com.infoagent.data.db.AiConversationPrivacy
import com.infoagent.data.db.MemoryFactEntity
import com.infoagent.ui.util.TimeFormat
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@Composable
internal fun CaptureScopeSection(context: android.content.Context) {
    val db = remember { com.infoagent.data.db.InfoAgentDatabase.get(context.applicationContext) }
    val guard = remember(db) { CaptureScopeGuard(db) }
    val privacy = remember(db) { AiConversationPrivacy(db) }
    val conversations by db.messageDao().observeConversations()
        .collectAsState(initial = emptyList())
    var expanded by remember { mutableStateOf(false) }
    var scopeNotice by remember { mutableStateOf<String?>(null) }
    var scopeBusy by remember { mutableStateOf(false) }
    var sharedResume by remember { mutableStateOf<Pair<String, String>?>(null) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val active = conversations.filter { it.muted != 1L }
    val mutedCount = conversations.size - active.size

    var diagnostics by remember(context) {
        mutableStateOf(com.infoagent.capture.CaptureDiagnostics.read(context))
    }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    androidx.compose.runtime.DisposableEffect(context, lifecycle) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                diagnostics = com.infoagent.capture.CaptureDiagnostics.read(context)
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    Text(diagnostics.headline, style = MaterialTheme.typography.titleSmall)
    fun display(at: Long?): String = at?.let {
        java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT)
            .format(java.util.Date(it))
    } ?: "暂无记录"
    Text(
        "最近新增入库：" + display(diagnostics.lastIngestAt) + "\n最近采集错误：" +
            display(diagnostics.lastFailureAt) + "\n没有新通知不等于断开。系统强行停止应用后，后台采集无法保证。",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (!diagnostics.permission) {
        com.infoagent.ui.design.LiquidTextButton(onClick = { com.infoagent.capture.NotificationAccess.openSettings(context) }) {
            Text("打开通知使用权设置")
        }
    } else {
        com.infoagent.ui.design.LiquidTextButton(onClick = {
            diagnostics = com.infoagent.capture.CaptureDiagnostics.read(context)
        }) { Text("刷新采集状态") }
    }

    Text("采集范围", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
    Text(
        "允许 ${active.size} 个" + if (mutedCount > 0) " · 关闭 $mutedCount 个，已有记录保留" else "",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text(
        "「仅本地」不影响通知采集、搜索和阅读，但不会用于 AI。若该会话没有可靠标识，同一应用的通知都会仅在本机；有可靠标识时，无法确认归属的通知也只留本机。微信和 QQ 互不影响。重新允许后，只整理有可信单条时间的新消息。设置只保存在此设备，已发送的内容不能撤回。",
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

    var query by rememberSaveable { mutableStateOf("") }
    var requestedPage by rememberSaveable { mutableIntStateOf(0) }
    var reload by remember { mutableIntStateOf(0) }
    val page = remember(conversations, query, requestedPage) {
        CaptureScopePage.select(conversations, query, requestedPage)
    }
    OutlinedTextField(
        value = query,
        onValueChange = { query = it.take(160); requestedPage = 0 },
        label = { Text("搜索会话名称") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    if (page.matches == 0) {
        Text("没有匹配的会话", style = MaterialTheme.typography.bodySmall)
    } else {
        Text("匹配 ${page.matches} 个 · 第 ${page.current + 1}/${page.last + 1} 页",
            style = MaterialTheme.typography.labelSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LiquidTextButton(enabled = page.current > 0 && !scopeBusy,
                onClick = { requestedPage = page.current - 1 }) { Text("上一页") }
            LiquidTextButton(enabled = page.current < page.last && !scopeBusy,
                onClick = { requestedPage = page.current + 1 }) { Text("下一页") }
        }
    }
    val visible = page.records
    val peerIds = visible.map { it.peerId }
    val evidenceFlow = remember(guard, peerIds, reload) {
        guard.observe(peerIds).map { Result.success(it) }.catch { emit(Result.failure(it)) }
    }
    val evidence by androidx.compose.runtime.key(peerIds, reload) {
        evidenceFlow.collectAsState(initial = null)
    }
    val privacyRows by androidx.compose.runtime.key(peerIds, reload) {
        val flow = remember(privacy, peerIds, reload) {
            privacy.observe(peerIds).map { Result.success(it) }.catch { emit(Result.failure(it)) }
        }
        flow.collectAsState(initial = null as Result<List<AiConversationPrivacy.View>>?)
    }
    if (evidence?.isFailure == true || privacyRows?.isFailure == true) {
        LiquidTextButton(onClick = { reload++ }) { Text("重新读取通知来源和隐私设置") }
    }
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
                        sources.size > 1 -> "微信和 QQ 有同名记录，旧采集开关不能按应用分别切换"
                        singleSource == null -> "没有可确认的通知来源，保留现有设置"
                        else -> "${singleSource.label} 本地记录 · 采集规则按会话名称"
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
                                    reload++
                                } else {
                                    scopeNotice = "采集设置已保存。"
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
        if (!on && sources == setOf(CaptureScopeGuard.Source.WECHAT, CaptureScopeGuard.Source.QQ)) {
            LiquidTextButton(enabled = !scopeBusy, onClick = {
                sharedResume = conv.peerId to conv.name.ifBlank { conv.peerId }
            }) { Text("恢复此同名项的微信和 QQ 采集") }
        }
        val saved = privacyRows?.getOrNull()?.filter { it.peer == conv.peerId }.orEmpty()
        saved.forEach { privacyView ->
            val app = CaptureScopeGuard.Source.entries.first { it.databaseValue == privacyView.app }
            val local = privacyView.localOnly
            Row(
                Modifier.fillMaxWidth().padding(start = 12.dp, bottom = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    if (privacyView.blockedElsewhere) "${app.label} · 其他仅本地规则仍限制此会话"
                    else "${app.label} · 仅本地，不进 AI",
                    Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                )
                LiquidSwitch(
                    label = "${conv.name}（${app.label}）仅本地，不进 AI",
                    checked = local,
                    enabled = privacyRows?.isSuccess == true && !scopeBusy,
                    onCheckedChange = { checked ->
                        if (!scopeBusy) {
                            scopeBusy = true
                            scopeNotice = null
                            scope.launch {
                                try {
                                    scopeNotice = if (privacy.setLocalOnly(app.databaseValue, conv.peerId, checked, expected = privacyView)) {
                                        if (checked) "已设为仅本地，仍会正常采集。"
                                        else "已更新会话规则。有可信单条时间的新消息还须符合其他仅本地规则。"
                                    } else "会话来源已变化，未更改隐私设置。"
                                } catch (e: kotlinx.coroutines.CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    scopeNotice = "无法保存隐私设置，原设置保留。"
                                } finally {
                                    scopeBusy = false
                                }
                            }
                        }
                    },
                )
            }
        }
    }
    sharedResume?.let { (peer, name) ->
        AlertDialog(
            onDismissRequest = { if (!scopeBusy) sharedResume = null },
            title = { Text("同时恢复微信和 QQ 的采集？") },
            text = { Text("「$name」的两个同名会话共用旧开关。确认后会继续采集两个会话的新通知，不会更改仅本地或 AI 设置。") },
            confirmButton = {
                LiquidTextButton(enabled = !scopeBusy, onClick = {
                    scopeBusy = true
                    scopeNotice = null
                    scope.launch {
                        try {
                            scopeNotice = if (guard.resumeKnownShared(peer) == CaptureScopeGuard.Mutation.APPLIED) {
                                "已恢复微信和 QQ 的采集；AI 设置不变。"
                            } else {
                                reload++
                                "通知来源或采集状态已变化，未恢复采集。"
                            }
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            scopeNotice = "恢复失败，原设置保留。"
                        } finally {
                            scopeBusy = false
                            sharedResume = null
                        }
                    }
                }) { Text("同时恢复两边") }
            },
            dismissButton = {
                LiquidTextButton(enabled = !scopeBusy, onClick = { sharedResume = null }) { Text("取消") }
            },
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
    var result by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    androidx.compose.runtime.LaunchedEffect(Unit) {
        val cfg = settings.load()
        hasSavedKey = cfg.searchEnabled
        if (cfg.searchKey.isNotBlank() && !hasSavedKey) result = "旧搜索 Key 未确认服务地址，请重新填写后保存。"
        endpoint = cfg.searchEndpoint
        loaded = true
    }

    OutlinedTextField(value = keyEntry, onValueChange = { keyEntry = it },
        label = { Text(if (hasSavedKey) "搜索 Key（已保存，可留空）" else "搜索 Key") },
        visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        singleLine = true,
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
    OutlinedTextField(value = endpoint, onValueChange = { endpoint = it },
        label = { Text("搜索接口地址") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        singleLine = true,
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
        LiquidTextButton(enabled = loaded && !busy, onClick = {
            scope.launch {
                try {
                    val saved = settings.load()
                    val valid = com.infoagent.enrich.SearchCredentialPolicy.bind(saved, endpoint, keyEntry)
                    result = if (valid?.searchEnabled == true) "格式与凭证绑定有效，未联网验证。"
                        else "请检查 HTTPS 地址和该服务的搜索 Key。"
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    result = "暂时无法读取搜索配置。"
                }
            }
        }) { Text("校验配置") }
    }
    result?.let { Text(it, style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.padding(top = 8.dp)) }
}
