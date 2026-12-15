package com.infoagent.ui.agent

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
import androidx.compose.runtime.DisposableEffect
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.infoagent.agent.BriefRun
import com.infoagent.agent.model.Brief
import com.infoagent.agent.model.TimelineItem
import com.infoagent.data.db.MemoryFactEntity
import com.infoagent.ui.util.TimeFormat
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(
    section: String? = null,
    vm: SettingsViewModel,
) {
    val draft by vm.draft.collectAsState()
    val toast by vm.toast.collectAsState()
    val loading by vm.loading.collectAsState()
    if (loading) {
        com.infoagent.ui.design.AppSkeleton(lines = 6, label = "正在读取设置…", modifier = androidx.compose.ui.Modifier.padding(16.dp))
        return
    }
    // P1-3：section 缺失只显示空态，不 fallback 成全部区块
    if (section == null) {
        com.infoagent.ui.design.AppEmptyState(
            icon = null,
            title = "未选择分区",
            description = "请从设置首页进入具体分组",
            modifier = androidx.compose.ui.Modifier.fillMaxSize(),
        )
        return
    }
    SettingsTab(
        section = section,
        draft = draft,
        toast = toast,
        onUpdate = vm::updateDraft,
        onSave = vm::saveSettings,
        onToastClear = vm::clearToast,
    )
}

@Composable
private fun SettingsTab(
    section: String? = null,
    draft: AgentSettingsDraft,
    toast: String?,
    onUpdate: (String?, String?, String?, Double?, Int?) -> Unit,
    onSave: (String) -> Unit,
    onToastClear: () -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val show = fun(name: String) = section == null || section == name
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var ioMessage by remember { mutableStateOf<String?>(null) }
    val exportLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                ioMessage = try {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        requireNotNull(context.contentResolver.openOutputStream(uri)).use { out ->
                            com.infoagent.data.export.ExportService(
                                com.infoagent.data.db.InfoAgentDatabase.get(context),
                            ).exportTo(out)
                        }
                    }
                    "已导出备份（不含 API Key）"
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    "导出失败，请检查文件权限和剩余空间"
                }
            }
        }
    }
    val importLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                ioMessage = try {
                    val report = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        val data = requireNotNull(context.contentResolver.openInputStream(uri)).use { input ->
                            com.infoagent.data.export.ImportService.readBackup(input)
                        }
                        com.infoagent.data.export.ImportService(
                            com.infoagent.data.db.InfoAgentDatabase.get(context),
                        ).restore(data)
                    }
                    val summary = "导入完成，新增消息 ${report.messagesImported} 条，跳过 ${report.messagesSkipped} 条，备忘 ${report.memosImported} 条"
                    try {
                        com.infoagent.remind.ReminderScheduler.rescheduleAll(context.applicationContext)
                        summary
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        "$summary。部分提醒未恢复，请检查系统权限"
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: com.infoagent.data.export.ImportService.TooLarge) {
                    "备份超过 12 MB，暂不支持导入"
                } catch (e: com.infoagent.data.export.ImportService.UnsupportedSchema) {
                    e.message
                } catch (_: Exception) {
                    "导入失败，请检查文件格式和读取权限"
                }
            }
        }
    }
    var baseUrl by remember { mutableStateOf(draft.baseUrl) }
    var endpoint by remember { mutableStateOf(draft.endpoint) }
    var model by remember { mutableStateOf(draft.model) }
    var apiKey by remember { mutableStateOf("") }
    var checkJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val checking = checkJob != null
    var checkText by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(baseUrl, endpoint, model, apiKey) {
        checkJob?.cancel()
        checkJob = null
        checkText = null
    }
    LaunchedEffect(toast) {
        if (toast == "已保存") apiKey = ""
    }
    var temperature by remember { mutableStateOf(draft.temperature.toFloat()) }
    var maxTokens by remember { mutableStateOf(draft.maxTokens.toString()) }

        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)
            .background(MaterialTheme.colorScheme.surfaceContainerLow, RoundedCornerShape(22.dp)).padding(16.dp)) {
        if (show("model")) {
        Text("接口（OpenAI 兼容）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        OutlinedTextField(
            value = baseUrl,
            onValueChange = { baseUrl = it },
            label = { Text("接口地址（https）") },
            placeholder = { Text("https://api.deepseek.com/v1") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        )
        OutlinedTextField(
            value = endpoint,
            onValueChange = { endpoint = it },
            label = { Text("路径") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        )
        OutlinedTextField(
            value = model,
            onValueChange = { model = it },
            label = { Text("模型名") },
            placeholder = { Text("deepseek-chat") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        )
        OutlinedTextField(
            value = apiKey,
            onValueChange = { apiKey = it },
            label = { Text(if (draft.apiKeyPresent) "API Key（已保存，留空则不修改）" else "API Key") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        )
        Text(
            "密钥加密保存在本机。设置后，自动整理、简报和记忆会将所需内容发送至此接口。",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 6.dp),
        )
        Text("温度：${"%.2f".format(temperature)}", style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 12.dp))
        Slider(
            value = temperature,
            onValueChange = { temperature = it },
            valueRange = 0f..1f,
        )
        OutlinedTextField(
            value = maxTokens,
            onValueChange = { maxTokens = it.filter { c -> c.isDigit() } },
            label = { Text("max_tokens") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        )
        Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            LiquidButton(onClick = {
                onUpdate(baseUrl, model, endpoint, temperature.toDouble(), maxTokens.toIntOrNull() ?: 0)
                onSave(apiKey)
            }) { Text("保存设置") }
            LiquidTextButton(onClick = {
                if (!checking) {
                    checkJob = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                        try {
                            checkText = com.infoagent.agent.ModelCheck.test(
                                context.applicationContext, baseUrl, endpoint, model, apiKey,
                            )
                        } finally {
                            if (checkJob == coroutineContext[kotlinx.coroutines.Job]) checkJob = null
                        }
                    }
                    checkJob?.start()
                }
            }, enabled = !checking) { Text(if (checking) "测试中…" else "测试连接") }
        }
        Text(checkText ?: "测试会向当前接口发一条简短请求，可能产生少量费用，不含聊天记录。",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        toast?.let {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.secondaryContainer,
                modifier = Modifier.padding(top = 10.dp),
            ) {
                Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.CheckCircle, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(it, style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.width(8.dp))
                    LiquidTextButton(onClick = onToastClear) { Text("知道了") }
                }
            }
        }

        }
        if (show("enrich")) {
            EnrichSettingsSection(context)
        }
        if (show("cloud")) {
            CloudSettingsSection(context)
        }

        if (show("capture")) {
        Spacer(Modifier.height(20.dp))
        Text("权限状态", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        var granted by remember { mutableStateOf(com.infoagent.capture.NotificationAccess.isGranted(context)) }
        val lifecycleOwner = LocalLifecycleOwner.current
        DisposableEffect(lifecycleOwner) {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    granted = com.infoagent.capture.NotificationAccess.isGranted(context)
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
        }
        Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (granted) "通知使用权已开启" else "通知使用权未开启",
                style = MaterialTheme.typography.bodySmall,
                color = if (granted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
            )
            Spacer(Modifier.width(8.dp))
            if (!granted) {
                LiquidTextButton(onClick = { com.infoagent.capture.NotificationAccess.openSettings(context) }) { Text("去开启") }
            }
        }
        Spacer(Modifier.height(16.dp))
        CaptureScopeSection(context = context)
        }

        if (show("capture")) {
        Spacer(Modifier.height(16.dp))
        Text("系统岛提示", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Text(
            "只发系统通知：Android 16 会尝试 Live Updates（状态栏胶囊/进度条），" +
                "是否显示成岛由系统决定；不会再画悬浮窗贴图。",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val islandPrefs = context.getSharedPreferences("ui_state", android.content.Context.MODE_PRIVATE)
        var islandOn by remember { mutableStateOf(islandPrefs.getBoolean("island_enabled", false)) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.material3.Switch(checked = islandOn, onCheckedChange = { on ->
                islandOn = on
                scope.launch {
                    runCatching { com.infoagent.data.settings.SettingsRepository(context.applicationContext).setIslandEnabled(on) }
                }
            })
            Spacer(Modifier.width(8.dp))
            Text(if (islandOn) "已开启岛装饰（澎湃可能显示为浮窗）" else "未开启：只发普通通知", style = MaterialTheme.typography.bodySmall)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            LiquidTextButton(onClick = {
                scope.launch {
                    // 装饰一条真实通知再发：验证「只 +1 条」且岛能力生效
                    val db = com.infoagent.data.db.InfoAgentDatabase.get(context.applicationContext)
                    val factory = com.infoagent.island.NotificationFactory(context.applicationContext, db.scheduleDao())
                    val (id, builder) = factory.buildReminder(0L, "系统岛测试：由系统通知展示", "测试")
                    com.infoagent.island.IslandRouter.decorate(
                        context.applicationContext,
                        builder,
                        com.infoagent.island.IslandPayload(
                            key = "island-test",
                            title = "☀ 信息小agent",
                            content = "系统岛测试：由系统通知展示",
                            progress = 40,
                            deepLink = com.infoagent.island.IslandIntents.openApp(context, "agent"),
                        ),
                    )
                    com.infoagent.island.NotificationPoster.notify(context.applicationContext, id, builder)
                }
            }) { Text("测试系统岛") }
        }
        }

        if (show("brief")) {
        Spacer(Modifier.height(16.dp))
        Text("简报时间", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Text(
            "到点自动生成并推送；改完点「保存并重排」立即生效。",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val morningTime = remember { androidx.compose.runtime.mutableStateOf(com.infoagent.remind.BriefingPrefs.time(context, "MORNING").text()) }
        val afternoonTime = remember { androidx.compose.runtime.mutableStateOf(com.infoagent.remind.BriefingPrefs.time(context, "AFTERNOON").text()) }
        val eveningTime = remember { androidx.compose.runtime.mutableStateOf(com.infoagent.remind.BriefingPrefs.time(context, "EVENING").text()) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
            com.infoagent.ui.util.TimeField(
                label = "上午",
                value = morningTime.value,
                onChange = { morningTime.value = it },
                modifier = Modifier.weight(1f),
            )
            com.infoagent.ui.util.TimeField(
                label = "下午",
                value = afternoonTime.value,
                onChange = { afternoonTime.value = it },
                modifier = Modifier.weight(1f),
            )
            com.infoagent.ui.util.TimeField(
                label = "晚间",
                value = eveningTime.value,
                onChange = { eveningTime.value = it },
                modifier = Modifier.weight(1f),
            )
        }
        LiquidTextButton(onClick = {
            val ok = listOf(
                "MORNING" to morningTime.value,
                "AFTERNOON" to afternoonTime.value,
                "EVENING" to eveningTime.value,
            ).all { (_, t) -> com.infoagent.remind.BriefingPrefs.parse(t) != null }
            if (!ok) {
                android.widget.Toast.makeText(context, "时间格式应为 HH:mm", android.widget.Toast.LENGTH_SHORT).show()
            } else {
                com.infoagent.remind.BriefingPrefs.setTime(context, "MORNING", morningTime.value)
                com.infoagent.remind.BriefingPrefs.setTime(context, "AFTERNOON", afternoonTime.value)
                com.infoagent.remind.BriefingPrefs.setTime(context, "EVENING", eveningTime.value)
                // A2：时点先后 + 窗口长度校验（不合法则回滚提示，不重排）
                val invalid = com.infoagent.remind.BriefingPrefs.validate(context)
                if (invalid != null) {
                    android.widget.Toast.makeText(context, invalid, android.widget.Toast.LENGTH_LONG).show()
                } else {
                    com.infoagent.remind.BriefingScheduler.scheduleAll(context)
                    android.widget.Toast.makeText(context, "已保存，定时已重排", android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        }) { Text("保存并重排") }
        // A2：把窗口覆盖范围直接写出来（按当前输入实时计算，不必先保存）
        val coverage = remember(
            morningTime.value, afternoonTime.value, eveningTime.value,
        ) {
            val m = com.infoagent.remind.BriefingPrefs.parse(morningTime.value)
            val e = com.infoagent.remind.BriefingPrefs.parse(eveningTime.value)
            if (m == null || e == null) {
                "时间格式应为 HH:mm"
            } else {
                val mMin = m.hour * 60 + m.minute
                val eMin = e.hour * 60 + e.minute
                val len = (24 * 60 - eMin + mMin + 24 * 60) % (24 * 60)
                "上午简报覆盖：昨日 ${"%02d:%02d".format(e.hour, e.minute)} – 今日 ${"%02d:%02d".format(m.hour, m.minute)}（${len / 60} 小时 ${len % 60} 分）"
            }
        }
        Text(
            coverage,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 4.dp),
        )
        }

        if (show("brief")) {
        Spacer(Modifier.height(16.dp))
        Text("提醒", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Text(
            "到点用系统通知横幅提醒（高优先级渠道），不再自绘悬浮窗。",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val exactOk = remember { com.infoagent.remind.ReminderScheduler.hasExactAlarmPermission(context) }
        Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (exactOk) "精确提醒权限：已授予" else "精确提醒权限：未授予（提醒可能延迟）",
                style = MaterialTheme.typography.labelSmall,
                color = if (exactOk) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                modifier = Modifier.weight(1f),
            )
            if (!exactOk) {
                LiquidTextButton(onClick = {
                    runCatching {
                        context.startActivity(
                            android.content.Intent(
                                android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                                android.net.Uri.parse("package:${context.packageName}"),
                            ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }
                }) { Text("去开启") }
            }
        }
        }

        if (show("data")) {
        Spacer(Modifier.height(16.dp))
        Text(
            "导入是「合并」：同 dedup_key 的消息会跳过，本地已有数据不会被清空。",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(4.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LiquidOutlinedButton(
                onClick = { exportLauncher.launch("infoagent-backup.json") },
                modifier = Modifier.weight(1f),
            ) { Text("导出备份") }
            LiquidOutlinedButton(
                onClick = { importLauncher.launch(arrayOf("application/json", "text/plain")) },
                modifier = Modifier.weight(1f),
            ) { Text("导入恢复") }
        }
        Text(
            "备份为本地 JSON（不含 API Key）；导入会做 schema 版本校验，重复消息按 dedup_key 跳过。",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 6.dp),
        )
        ioMessage?.let {
            Text(it, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 4.dp))
            LiquidTextButton(onClick = { ioMessage = null }) { Text("知道了") }
        }

        Spacer(Modifier.height(20.dp))
        Text("自动整理失败记录", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Text(
            "连续失败 3 次的批次会被跳过（死信）；可以在这里单批重试。",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val autoMemoDb = remember { com.infoagent.data.db.InfoAgentDatabase.get(context) }
        var deadBatches by remember {
            mutableStateOf<List<com.infoagent.agent.AutoMemoPipeline.DeadBatch>>(emptyList())
        }
        androidx.compose.runtime.LaunchedEffect(Unit) {
            deadBatches = runCatching {
                com.infoagent.agent.AutoMemoPipeline.deadBatchesOf(autoMemoDb)
            }.getOrDefault(emptyList())
        }
        if (deadBatches.isEmpty()) {
            Text(
                "没有失败的批次",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 4.dp),
            )
        } else {
            deadBatches.forEach { batch ->
                Column(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                    Text(
                        if (batch.fromMsgId < 0) {
                            "批次 #${batch.jobId} · 失败 ${batch.attempts} 次 · 截止消息 #${batch.maxMsgId}（旧记录）"
                        } else {
                            "批次 #${batch.jobId} · 失败 ${batch.attempts} 次 · " +
                                "消息 #${batch.fromMsgId + 1}–#${batch.maxMsgId}"
                        },
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        batch.reason,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (batch.fromMsgId < 0) {
                        Text(
                            "旧版本记录没有批次起点，无法单批重试；新消息会正常整理。",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        LiquidTextButton(onClick = {
                            scope.launch {
                                val pipeline = com.infoagent.agent.AutoMemoPipeline(
                                    autoMemoDb,
                                    com.infoagent.agent.OpenAiCompatibleClient(),
                                    { null },
                                )
                                if (pipeline.retryDead(batch.jobId)) {
                                    com.infoagent.agent.AutoMemoWorker.retryNow(context)
                                    deadBatches = runCatching {
                                        com.infoagent.agent.AutoMemoPipeline.deadBatchesOf(autoMemoDb)
                                    }.getOrDefault(emptyList())
                                    ioMessage = "已重试该批次，整理完成后会出现在临时事件里"
                                } else {
                                    ioMessage = "该批次缺少起点信息，无法重试"
                                }
                            }
                        }) { Text("重试这一批") }
                    }
                }
            }
        }

        Spacer(Modifier.height(20.dp))
        Text("回收站", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Text(
            "删除的消息/备忘会先放这里，30 天后自动清理。",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val db = remember { com.infoagent.data.db.InfoAgentDatabase.get(context) }
        var recycleOpen by remember { mutableStateOf(false) }
        var recycleItems by remember {
            mutableStateOf<List<com.infoagent.data.db.RecycleEntity>>(emptyList())
        }
        androidx.compose.runtime.LaunchedEffect(recycleOpen) {
            if (recycleOpen) {
                recycleItems = db.memoryDao().recycleList(System.currentTimeMillis(), 50)
            }
        }
        LiquidTextButton(onClick = { recycleOpen = true }) {
            Text(if (recycleItems.isEmpty()) "打开回收站" else "打开回收站（${recycleItems.size} 条）")
        }
        if (recycleOpen) {
            AlertDialog(
                onDismissRequest = { recycleOpen = false },
                title = { Text("回收站") },
                text = {
                    Column(Modifier.height(240.dp).verticalScroll(rememberScrollState())) {
                        if (recycleItems.isEmpty()) {
                            Text("回收站是空的", style = MaterialTheme.typography.bodySmall)
                        } else {
                            recycleItems.forEach { item ->
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        if (item.kind == "wechat_message") "消息" else "备忘",
                                        style = MaterialTheme.typography.labelMedium,
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        TimeFormat.listTime(item.deletedAt),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.weight(1f),
                                    )
                                    LiquidTextButton(onClick = {
                                        scope.launch {
                                            com.infoagent.data.export.RecycleController(db).restore(item.id)
                                            com.infoagent.remind.ReminderScheduler.syncMissing(context.applicationContext)
                                            recycleItems = db.memoryDao().recycleList(System.currentTimeMillis(), 50)
                                        }
                                    }) { Text("恢复") }
                                }
                            }
                        }
                    }
                },
                confirmButton = {
                    LiquidTextButton(onClick = {
                        scope.launch {
                            db.memoryDao().clearRecycle()
                            recycleItems = emptyList()
                            ioMessage = "回收站已清空"
                        }
                    }) { Text("清空") }
                },
                dismissButton = { LiquidTextButton(onClick = { recycleOpen = false }) { Text("关闭") } },
            )
        }
        }

        if (show("about")) {
        Spacer(Modifier.height(20.dp))
        Text("关于", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Text(
            "信息小agent ${com.infoagent.BuildConfig.VERSION_NAME} · 数据只存本机",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        var privacyOpen by remember { mutableStateOf(false) }
        LiquidTextButton(onClick = { privacyOpen = true }) { Text("隐私说明") }
        if (privacyOpen) {
            AlertDialog(
                onDismissRequest = { privacyOpen = false },
                title = { Text("隐私说明") },
                text = {
                    Text(
                        "1. 消息来自系统通知，只在本机 SQLite 保存；\n" +
                            "2. API Key 存在 EncryptedSharedPreferences（Keystore 加密）；\n" +
                            "3. 自动整理、简报和记忆会将相关消息、备忘和反馈发送到你配置的模型接口；\n" +
                            "4. 导出备份不含 API Key，且默认关闭系统云备份；\n" +
                            "5. 删除的消息进入回收站，过期自动清理。",
                        style = MaterialTheme.typography.bodySmall,
                    )
                },
                confirmButton = { LiquidTextButton(onClick = { privacyOpen = false }) { Text("知道了") } },
            )
        }
        }
        Spacer(Modifier.height(24.dp))
    }
}

/**
 * 采集范围：逐会话开关（写 conversation.muted）。
 *
 * 为什么要这个：现在通知是实时收的，但并不是每个群都值得进简报——
 * 小区群、家长群、广告群一天几百条，会把真正重要的事淹掉。
 * 关掉之后 NotificationListenerService 直接丢弃该会话的通知（不入库、不进 prompt、不花钱）。
 */









