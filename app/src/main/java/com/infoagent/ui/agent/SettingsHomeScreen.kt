package com.infoagent.ui.agent
import androidx.compose.foundation.layout.Arrangement
import com.infoagent.ui.design.LiquidRadioRow


import com.infoagent.ui.design.LiquidTextButton
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.infoagent.BuildConfig
import com.infoagent.capture.NotificationAccess
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.StoredContentClear
import kotlinx.coroutines.CancellationException
import com.infoagent.data.settings.CloudSettings
import com.infoagent.remind.BriefingPrefs
import com.infoagent.ui.theme.DockFrostPreference
import com.infoagent.ui.theme.ThemeMode
import com.infoagent.ui.design.LiquidSwitch
import com.infoagent.ui.design.WorkspaceRow
import com.infoagent.ui.design.WorkspaceSectionHeading
import com.infoagent.ui.design.WorkspaceToolbarAction
import androidx.compose.foundation.layout.PaddingValues
import kotlinx.coroutines.launch
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver

/** 设置首页：6 组（+外观），每行右侧直接给出当前值，不用点进去猜。 */
@Composable
fun SettingsHomeScreen(
    onOpen: (String) -> Unit,
    vm: SettingsViewModel = viewModel(),
    onBack: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val draft by vm.draft.collectAsState()
    val loading by vm.loading.collectAsState()
    val cloud = remember { CloudSettings(context) }
    val themeMode by ThemeMode.mode.collectAsState()
    val dockFrostEnabled by DockFrostPreference.enabled.collectAsState()
    var confirmClear by remember { mutableStateOf(false) }
    var themePicker by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var resumeTick by remember { mutableIntStateOf(0) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) resumeTick++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val briefSlots = remember(resumeTick) {
        runCatching {
            BriefingPrefs.slots(context).joinToString(" / ") { "%02d:%02d".format(it.hour, it.minute) }
        }.getOrDefault("")
    }
    val captureOn = NotificationAccess.isGranted(context)

    Column(Modifier.fillMaxSize()) {
        com.infoagent.ui.design.WorkspaceBackHeader("设置", onBack,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp))
    LazyColumn(
        modifier = Modifier.weight(1f).testTag("settings-home-list"),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 24.dp),
    ) {
        if (loading) {
            item { com.infoagent.ui.design.AppSkeleton(lines = 6, label = "正在读取设置…") }
        } else {
            item {
                GroupHeader("日常使用")
                SettingRow(
                    title = "消息采集",
                    subtitle = "微信、QQ 通知与连接状态",
                    value = if (captureOn) "已开启" else "未开启",
                    onClick = { onOpen("capture") },
                )
                SettingRow(
                    title = "通知与提醒",
                    subtitle = "系统通知、关键时间提醒和精确闹钟权限",
                    onClick = { onOpen("permissions") },
                )
                SettingRow(
                    title = "定时简报",
                    subtitle = "自动生成时间",
                    value = briefSlots.ifBlank { "未设置" },
                    onClick = { onOpen("brief") },
                )
                SettingRow(
                    title = "模型",
                    subtitle = "接口地址、模型与凭证",
                    value = if (draft.apiKeyPresent) draft.model.ifBlank { "未配置" } else "待配置",
                    onClick = { onOpen("model") },
                )
                SettingRow(
                    title = "按需联网搜索",
                    subtitle = "仅在你主动搜索时联网",
                    onClick = { onOpen("enrich") },
                )
            }
            item {
                GroupHeader("外观")
                SettingRow(
                    title = "主题",
                    subtitle = "切换浅色、深色或跟随系统",
                    value = when (themeMode) {
                        ThemeMode.LIGHT -> "浅色"
                        ThemeMode.DARK -> "深色"
                        else -> "跟随系统"
                    },
                    onClick = { themePicker = true },
                )
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("底栏磨砂", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                    LiquidSwitch(
                        checked = dockFrostEnabled,
                        label = "底栏磨砂",
                        onCheckedChange = { DockFrostPreference.set(context, it) },
                    )
                }
            }
            item {
                GroupHeader("本机数据")
                SettingRow(
                    title = "备份与回收站",
                    subtitle = "导出、导入与恢复已删除记录",
                    onClick = { onOpen("data") },
                )
            }
            item {
                GroupHeader("版本与隐私")
                SettingRow(
                    title = "检查更新",
                    subtitle = "版本信息与云端更新",
                    value = "v${BuildConfig.VERSION_NAME}" + cloudStatus(cloud),
                    onClick = { onOpen("cloud") },
                )
                SettingRow(
                    title = androidx.compose.ui.res.stringResource(com.infoagent.R.string.app_about,
                        androidx.compose.ui.res.stringResource(com.infoagent.R.string.app_name)),
                    subtitle = "隐私说明与许可证",
                    onClick = { onOpen("about") },
                )
            }
            item {
                GroupHeader("不可撤销")
                SettingRow(
                    title = "清理已保存的本机内容",
                    subtitle = "清理已保存的内容和搜索索引，并阻止清理前的任务写回。",
                    onClick = { confirmClear = true },
                    danger = true,
                )
                message?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 8.dp))
                }
            }
        }
    }
    }

    if (themePicker) {
        AlertDialog(
            onDismissRequest = { themePicker = false },
            title = { Text("主题") },
            text = {
                Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(
                        ThemeMode.SYSTEM to "跟随系统",
                        ThemeMode.LIGHT to "始终浅色",
                        ThemeMode.DARK to "始终深色",
                    ).forEach { (mode, label) ->
                        LiquidRadioRow(selected = themeMode == mode, onClick = {
                            ThemeMode.set(context, mode)
                            themePicker = false
                        }) {
                            Text(label, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            },
            confirmButton = {
                LiquidTextButton(onClick = { themePicker = false }) { Text("关闭") }
            },
        )
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("清理已保存的本机内容？") },
            text = { Text("将清理目前数据库里的消息、备忘、简报、记忆、回收站和搜索索引。保留设置、API Key 和采集规则。此操作不可恢复。已发出的外部请求、系统已显示的通知和已导出的备份不能撤回。之后的新通知仍按现有规则采集；结构化通知若附带历史，只保留可辨认的清理后新消息。") },
            confirmButton = {
                LiquidTextButton(onClick = {
                    confirmClear = false
                    scope.launch {
                        try {
                            StoredContentClear.run(
                                InfoAgentDatabase.get(context),
                                clearTrackedNotifications = { com.infoagent.remind.ReminderAttention.cancel(context, it) },
                            ) {
                                com.infoagent.capture.NotifyCaptureService.clearStoredSummary(context)
                            }
                            runCatching { com.infoagent.remind.BriefingScheduler.wake(context.applicationContext) }
                            message = "已清理本机内容和索引，清理前的整理结果不会写回"
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            message = "未能清理数据库，本次更改已回滚。"
                        }
                    }
                }) { Text("确认清理", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { LiquidTextButton(onClick = { confirmClear = false }) { Text("取消") } },
        )
    }
}

private fun cloudStatus(cloud: CloudSettings): String = when (cloud.storedUpdateStatus()) {
    com.infoagent.data.settings.StoredUpdateStatus.AVAILABLE ->
        if (cloud.storedUpdateVersion() > BuildConfig.VERSION_CODE) " · 有新版" else ""
    com.infoagent.data.settings.StoredUpdateStatus.LATEST -> " · 已最新"
    com.infoagent.data.settings.StoredUpdateStatus.UNSUPPORTED,
    com.infoagent.data.settings.StoredUpdateStatus.FAILED -> ""
    null -> when {
        // Only legacy installations lack the typed state; support both former check producers.
        cloud.lastCheck().startsWith("发现新版本 ") || cloud.lastCheck().startsWith("发现 ") -> " · 有新版"
        cloud.lastCheck().startsWith("已是最新") -> " · 已最新"
        else -> ""
    }
}

@Composable
private fun GroupHeader(title: String) =
    WorkspaceSectionHeading(title, modifier = Modifier.padding(top = 20.dp, bottom = 4.dp))

@Composable
private fun SettingRow(
    title: String,
    subtitle: String,
    value: String = "",
    onClick: () -> Unit,
    danger: Boolean = false,
) {
    WorkspaceRow(
        title = title,
        supportingText = listOf(subtitle, value).filter { it.isNotBlank() }.joinToString(" · "),
        onClick = onClick,
    ) {
        Icon(
            Icons.Outlined.ChevronRight,
            contentDescription = null,
            tint = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
    }
}
