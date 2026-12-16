package com.infoagent.ui.agent
import com.infoagent.ui.design.LiquidSwitch

import com.infoagent.ui.design.LiquidTextButton
import com.infoagent.ui.design.LiquidButton
import com.infoagent.ui.design.LiquidOutlinedButton
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import com.infoagent.ui.design.WorkspaceHeader
import com.infoagent.ui.design.WorkspaceToolbarAction
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalFocusManager
import com.infoagent.ui.util.TimeFormat
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(
    section: String? = null,
    vm: SettingsViewModel,
    onBack: (() -> Unit)? = null,
) {
    val draft by vm.draft.collectAsState()
    val toast by vm.toast.collectAsState()
    val loading by vm.loading.collectAsState()
    Column(Modifier.fillMaxSize().imePadding()) {
        WorkspaceHeader(
            title = when (section) {
                "model" -> "模型"
                "capture" -> "消息采集"
                "brief" -> "定时简报"
                "enrich" -> "按需联网搜索"
                "data" -> "备份与回收站"
                "cloud" -> "检查更新"
                "about" -> "关于"
                else -> "设置"
            },
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            onBack?.let { back ->
                WorkspaceToolbarAction("返回", onClick = back) {
                    Icon(Icons.Filled.ArrowBack, contentDescription = null)
                }
            }
        }
        if (loading) {
            com.infoagent.ui.design.AppSkeleton(lines = 6, label = "正在读取设置…", modifier = Modifier.padding(16.dp))
        } else if (section !in setOf("model", "capture", "brief", "enrich", "data", "cloud", "about")) {
            com.infoagent.ui.design.WorkspaceMessage(
                title = "没有这个设置分区",
                body = "请返回设置首页选择分组。",
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        } else {
            SettingsTab(
                section = section,
                draft = draft,
                toast = toast,
                onUpdate = vm::updateDraft,
                onSave = vm::saveSettings,
                onToastClear = vm::clearToast,
            )
        }
    }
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
                } catch (e: com.infoagent.data.export.ImportService.RestoreConflict) {
                    e.message
                } catch (e: com.infoagent.data.export.ImportService.UnsupportedSchema) {
                    e.message
                } catch (_: Exception) {
                    "导入失败，请检查文件格式和读取权限"
                }
            }
        }
    }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)
            .background(MaterialTheme.colorScheme.surfaceContainerLow, RoundedCornerShape(22.dp)).padding(16.dp)) {
        if (show("model")) {
            ModelConnectionForm(
                draft = draft,
                saveFeedback = toast,
                onSave = { address, model, path, temperature, tokens, key ->
                    onUpdate(address, model, path, temperature, tokens)
                    onSave(key)
                },
                onCheck = { address, path, model, key ->
                    com.infoagent.agent.ModelCheck.test(context.applicationContext, address, path, model, key)
                },
                onClearSaveFeedback = onToastClear,
            )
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
        Row(
            Modifier.padding(top = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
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

        if (show("brief")) {
        Spacer(Modifier.height(16.dp))
        Text("简报时间", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold)
        var briefConfigurationChanged by remember { mutableStateOf(0) }
        Text(
            "按保存的时间安排生成；系统可能延迟，通知关闭不影响在应用内查看。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 6.dp),
        )
        val savedBriefingTimes = remember { com.infoagent.remind.BriefingPrefs.times(context) }
        val morningTime = remember { androidx.compose.runtime.mutableStateOf(savedBriefingTimes.morning.text()) }
        val afternoonTime = remember { androidx.compose.runtime.mutableStateOf(savedBriefingTimes.afternoon.text()) }
        val eveningTime = remember { androidx.compose.runtime.mutableStateOf(savedBriefingTimes.evening.text()) }
        BriefTimeScheduleFields(
            morning = morningTime.value, onMorning = { morningTime.value = it },
            afternoon = afternoonTime.value, onAfternoon = { afternoonTime.value = it },
            evening = eveningTime.value, onEvening = { eveningTime.value = it },
            modifier = Modifier.padding(top = 14.dp),
        )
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
            modifier = Modifier.padding(top = 10.dp, bottom = 14.dp),
        )
        LiquidButton(onClick = {
            val morning = morningTime.value
            val afternoon = afternoonTime.value
            val evening = eveningTime.value
            scope.launch {
                val invalid = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    com.infoagent.remind.BriefingPrefs.saveTimes(context, morning, afternoon, evening)
                }
                if (invalid != null) {
                    val duration = if (invalid == "时间格式应为 HH:mm") android.widget.Toast.LENGTH_SHORT
                        else android.widget.Toast.LENGTH_LONG
                    android.widget.Toast.makeText(context, invalid, duration).show()
                } else {
                    com.infoagent.remind.BriefingScheduler.scheduleAll(context)
                    briefConfigurationChanged++
                    android.widget.Toast.makeText(context, "已保存简报时间", android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        }, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text("保存并重排") }
        HorizontalDivider(Modifier.padding(top = 18.dp, bottom = 8.dp),
            color = MaterialTheme.colorScheme.outlineVariant)
        ScheduledBriefHealthSection(context, briefConfigurationChanged)
        }

        if (show("brief")) {
        Spacer(Modifier.height(16.dp))
        Text("备忘提醒", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Text(
            "以下权限只影响备忘的精确提醒，不决定定时简报能否启动。",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val exactOk = remember { com.infoagent.remind.ReminderScheduler.hasExactAlarmPermission(context) }
        Row(
            Modifier.padding(top = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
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
            "导入会跳过重复数据。若备份与本地记录冲突，会停止导入并保留本地数据。",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(4.dp))
        SettingsActions {
            LiquidButton(onClick = { exportLauncher.launch("infoagent-backup.json") }) { Text("导出备份") }
            LiquidOutlinedButton(onClick = { importLauncher.launch(arrayOf("application/json", "text/plain")) }) {
                Text("导入恢复")
            }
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
                                when (pipeline.retryDead(batch.jobId)) {
                                    com.infoagent.agent.AutoMemoPipeline.DeadRetry.QUEUED -> {
                                        com.infoagent.agent.AutoMemoWorker.retryNow(context)
                                        deadBatches = runCatching {
                                            com.infoagent.agent.AutoMemoPipeline.deadBatchesOf(autoMemoDb)
                                        }.getOrDefault(emptyList())
                                        ioMessage = "已加入重试队列，整理完成后会出现在临时事件里"
                                    }
                                    com.infoagent.agent.AutoMemoPipeline.DeadRetry.BUSY ->
                                        ioMessage = "正在整理另一批消息，稍后再试这一批"
                                    com.infoagent.agent.AutoMemoPipeline.DeadRetry.UNAVAILABLE ->
                                        ioMessage = "这批记录已变化或缺少起点，无法重试"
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
        var confirmRecycleClear by remember { mutableStateOf(false) }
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
        if (recycleOpen && confirmRecycleClear) {
            AlertDialog(
                onDismissRequest = { confirmRecycleClear = false },
                title = { Text("永久清空回收站？") },
                text = { Text("回收站中的消息和备忘将无法恢复。现有未删除的记录不受影响。") },
                confirmButton = {
                    LiquidTextButton(onClick = {
                        confirmRecycleClear = false
                        scope.launch {
                            db.memoryDao().clearRecycle()
                            recycleItems = emptyList()
                            ioMessage = "回收站已清空"
                        }
                    }) { Text("永久清空", color = MaterialTheme.colorScheme.error) }
                },
                dismissButton = { LiquidTextButton(onClick = { confirmRecycleClear = false }) { Text("取消") } },
            )
        } else if (recycleOpen) {
            AlertDialog(
                onDismissRequest = { recycleOpen = false },
                title = { Text("回收站") },
                text = {
                    Column(
                        Modifier.heightIn(max = 250.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (recycleItems.isEmpty()) {
                            Text("回收站是空的", style = MaterialTheme.typography.bodySmall)
                        } else {
                            recycleItems.forEach { item ->
                                SettingsActions {
                                    Column(Modifier.padding(top = 5.dp)) {
                                        Text(if (item.kind == "wechat_message") "消息" else "备忘",
                                            style = MaterialTheme.typography.labelMedium)
                                        Text(TimeFormat.listTime(item.deletedAt), style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    LiquidTextButton(onClick = {
                                        scope.launch {
                                            com.infoagent.data.export.RecycleController(db).restore(item.id)
                                            com.infoagent.remind.ReminderScheduler.syncMissing(context.applicationContext)
                                            recycleItems = db.memoryDao().recycleList(System.currentTimeMillis(), 50)
                                        }
                                    }) { Text("恢复") }
                                }
                            }
                            LiquidTextButton(
                                modifier = Modifier.padding(top = 10.dp),
                                onClick = { confirmRecycleClear = true },
                            ) { Text("清空回收站…", color = MaterialTheme.colorScheme.error) }
                        }
                    }
                },
                confirmButton = { LiquidButton(onClick = { recycleOpen = false }) { Text("关闭") } },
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
                        modifier = Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState()),
                        style = MaterialTheme.typography.bodyMedium,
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


@Composable
internal fun BriefTimeScheduleFields(
    morning: String, onMorning: (String) -> Unit,
    afternoon: String, onAfternoon: (String) -> Unit,
    evening: String, onEvening: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        com.infoagent.ui.util.TimeField("上午", morning, onMorning, roomyRow = true)
        com.infoagent.ui.util.TimeField("下午", afternoon, onAfternoon, roomyRow = true)
        com.infoagent.ui.util.TimeField("晚间", evening, onEvening, roomyRow = true)
    }
}

internal enum class ConnectionFeedbackTone { Success, Warning, Error }

internal fun modelCheckFeedbackTone(message: String): ConnectionFeedbackTone = when (message) {
    "连接成功，模型已响应" -> ConnectionFeedbackTone.Success
    "已连接，但模型未返回正文" -> ConnectionFeedbackTone.Warning
    else -> ConnectionFeedbackTone.Error
}

@Composable
internal fun ModelConnectionForm(
    draft: AgentSettingsDraft,
    saveFeedback: String?,
    onSave: (address: String, model: String, path: String, temperature: Double, tokens: Int, apiKey: String) -> Unit,
    onCheck: suspend (address: String, path: String, model: String, apiKey: String) -> String,
    onClearSaveFeedback: () -> Unit,
) {
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    var advanced by rememberSaveable { mutableStateOf(false) }
    var baseUrl by remember { mutableStateOf(draft.baseUrl) }
    var endpoint by remember { mutableStateOf(draft.endpoint) }
    var model by remember { mutableStateOf(draft.model) }
    // Credentials must not go in saved instance state.
    var apiKey by remember { mutableStateOf("") }
    var temperature by remember { mutableStateOf(draft.temperature) }
    var maxTokens by remember { mutableStateOf(draft.maxTokens.toString()) }
    var checkJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val checking = checkJob != null
    var checkText by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(baseUrl, endpoint, model, apiKey) {
        checkJob?.cancel()
        checkJob = null
        checkText = null
    }
    LaunchedEffect(saveFeedback) {
        if (saveFeedback == "已保存") apiKey = ""
    }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("模型接口", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold)
        ModelSettingField(baseUrl, { baseUrl = it }, "接口地址", "https://api.deepseek.com/v1", KeyboardType.Uri)
        ModelSettingField(model, { model = it }, "模型名", "deepseek-chat")
        ModelSettingField(apiKey, { apiKey = it }, "API 密钥",
            if (draft.apiKeyPresent) "已保存，留空不修改" else "输入服务提供方的密钥",
            KeyboardType.Password, PasswordVisualTransformation())
        Text(
            "密钥加密保存在本机。开启相关功能后，自动整理、简报和记忆会把所需内容发给该接口。",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Text("保存与测试", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall)
        Text(
            "测试只发送一条简短请求，不含聊天记录，可能产生少量费用。",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            LiquidButton(modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp), onClick = {
                focusManager.clearFocus()
                onSave(baseUrl, model, endpoint, temperature, maxTokens.toIntOrNull() ?: 0, apiKey)
            }) {
                Text("保存设置")
            }
            LiquidOutlinedButton(
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                onClick = {
                    if (checkJob == null) {
                        focusManager.clearFocus()
                        checkText = null
                        checkJob = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                            try {
                                checkText = onCheck(baseUrl, endpoint, model, apiKey)
                            } finally {
                                if (checkJob == coroutineContext[kotlinx.coroutines.Job]) checkJob = null
                            }
                        }
                        checkJob?.start()
                    }
                },
                enabled = !checking,
            ) { Text(if (checking) "测试中…" else "测试连接") }
        }
        checkText?.let { ConnectionFeedback(it, modelCheckFeedbackTone(it)) }
        saveFeedback?.let {
            ConnectionFeedback(
                message = it,
                tone = if (it == "已保存") ConnectionFeedbackTone.Success else ConnectionFeedbackTone.Error,
                onDismiss = onClearSaveFeedback,
            )
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        LiquidTextButton(
            onClick = { advanced = !advanced },
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .semantics { stateDescription = if (advanced) "已展开" else "已收起" },
        ) { Text(if (advanced) "收起进阶设置" else "进阶设置") }
        if (advanced) {
            ModelSettingField(endpoint, { endpoint = it }, "接口路径", keyboardType = KeyboardType.Uri)
            Text("温度：${"%.2f".format(temperature)}", style = MaterialTheme.typography.labelMedium)
            Slider(value = temperature.toFloat(), onValueChange = { temperature = it.toDouble() }, valueRange = 0f..1f)
            ModelSettingField(maxTokens, { maxTokens = it.filter(Char::isDigit) }, "输出上限（Token）",
                keyboardType = KeyboardType.Number)
        }
    }
}

@Composable
private fun ModelSettingField(
    value: String, onChange: (String) -> Unit, label: String, hint: String? = null,
    keyboardType: KeyboardType = KeyboardType.Text,
    transform: VisualTransformation = VisualTransformation.None,
) {
    val colors = MaterialTheme.colorScheme
    OutlinedTextField(
        value = value, onValueChange = onChange,
        label = { Text(label) }, placeholder = { hint?.let { Text(it) } },
        visualTransformation = transform, keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        singleLine = true, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
        colors = OutlinedTextFieldDefaults.colors(
            unfocusedBorderColor = colors.outlineVariant, focusedBorderColor = colors.primary,
            unfocusedContainerColor = colors.surface, focusedContainerColor = colors.surfaceContainer,
        ),
    )
}

@Composable
private fun ConnectionFeedback(
    message: String,
    tone: ConnectionFeedbackTone,
    onDismiss: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val color = if (tone == ConnectionFeedbackTone.Error) colors.error else colors.onSurface
    val title = when (tone) {
        ConnectionFeedbackTone.Success -> "成功"
        ConnectionFeedbackTone.Warning -> "请留意"
        ConnectionFeedbackTone.Error -> "未完成"
    }
    val icon = when (tone) {
        ConnectionFeedbackTone.Success -> Icons.Outlined.CheckCircle
        ConnectionFeedbackTone.Warning -> Icons.Outlined.Info
        ConnectionFeedbackTone.Error -> Icons.Outlined.ErrorOutline
    }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (tone == ConnectionFeedbackTone.Error) colors.errorContainer.copy(alpha = 0.38f)
            else colors.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
                Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(20.dp))
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.labelMedium, color = color)
                    Text(message, style = MaterialTheme.typography.bodySmall, color = color)
                }
            }
            if (onDismiss != null) LiquidTextButton(onClick = onDismiss) { Text("知道了") }
        }
    }
}
