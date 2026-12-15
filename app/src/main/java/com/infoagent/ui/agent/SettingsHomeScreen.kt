package com.infoagent.ui.agent

import com.infoagent.ui.design.LiquidTextButton
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.infoagent.BuildConfig
import com.infoagent.capture.NotificationAccess
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.settings.CloudSettings
import com.infoagent.remind.BriefingPrefs
import com.infoagent.ui.theme.ThemeMode
import kotlinx.coroutines.Dispatchers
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
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val draft by vm.draft.collectAsState()
    val loading by vm.loading.collectAsState()
    val cloud = remember { CloudSettings(context) }
    val themeMode by ThemeMode.mode.collectAsState()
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

    if (loading) {
        androidx.compose.foundation.layout.Column(Modifier.fillMaxSize().padding(16.dp)) {
            com.infoagent.ui.design.AppSkeleton(lines = 6, label = "正在读取设置…")
        }
        return
    }

    LazyColumn(Modifier.fillMaxSize()) {
        item {
            GroupHeader("消息与简报")
            SettingRow(
                icon = Icons.Outlined.Notifications,
                title = "消息采集",
                subtitle = "微信、QQ 通知与连接状态",
                value = if (captureOn) "已开启" else "未开启",
                onClick = { onOpen("capture") },
            )
            SettingRow(
                icon = Icons.Outlined.Schedule,
                title = "定时简报",
                subtitle = briefSlots.ifBlank { "未设置" },
                value = "",
                onClick = { onOpen("brief") },
            )
        }
        item {
            GroupHeader("智能助理")
            SettingRow(
                icon = Icons.Outlined.Memory,
                title = "模型",
                subtitle = "接口地址 / 模型名",
                value = if (draft.apiKeyPresent) draft.model.ifBlank { "未配置" } else "待配置",
                onClick = { onOpen("model") },
            )
            SettingRow(
                icon = Icons.Outlined.WbSunny,
                title = "天气与搜索",
                subtitle = "简报附加信息",
                value = "",
                onClick = { onOpen("enrich") },
            )
        }
        item {
            GroupHeader("外观与数据")
            SettingRow(
                icon = Icons.Outlined.Palette,
                title = "主题",
                subtitle = "跟随系统 / 浅色 / 深色",
                value = when (themeMode) {
                    ThemeMode.LIGHT -> "浅色"
                    ThemeMode.DARK -> "深色"
                    else -> "跟随系统"
                },
                onClick = { themePicker = true },
            )
        }
        item {
            SettingRow(
                icon = Icons.Outlined.Description,
                title = "备份与回收站",
                subtitle = "导出 / 导入 / 恢复删除",
                value = "管理",
                onClick = { onOpen("data") },
            )
        }
        item {
            GroupHeader("关于与更新")
            SettingRow(
                icon = Icons.Outlined.Cloud,
                title = "检查更新",
                subtitle = "云端更新",
                value = "v${BuildConfig.VERSION_NAME}" + cloudStatus(cloud),
                onClick = { onOpen("cloud") },
            )
        }
        item {
            SettingRow(
                icon = Icons.Outlined.Info,
                title = "信息小agent",
                subtitle = "隐私说明 / 许可证",
                value = "",
                onClick = { onOpen("about") },
            )
        }
        item {
            GroupHeader("危险操作")
            SettingRow(
                icon = Icons.Outlined.DeleteForever,
                title = "清空本机数据",
                subtitle = "消息、备忘、简报、记忆全部删除，不可恢复",
                value = "",
                danger = true,
                onClick = { confirmClear = true },
            )
            message?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            Spacer(Modifier.heightIn(min = 24.dp))
        }
    }

    if (themePicker) {
        AlertDialog(
            onDismissRequest = { themePicker = false },
            title = { Text("主题") },
            text = {
                Column {
                    listOf(
                        ThemeMode.SYSTEM to "跟随系统",
                        ThemeMode.LIGHT to "始终浅色",
                        ThemeMode.DARK to "始终深色",
                    ).forEach { (mode, label) ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable {
                                    ThemeMode.set(context, mode)
                                    themePicker = false
                                }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            androidx.compose.material3.RadioButton(
                                selected = themeMode == mode,
                                onClick = {
                                    ThemeMode.set(context, mode)
                                    themePicker = false
                                },
                            )
                            Spacer(Modifier.width(8.dp))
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
            title = { Text("清空本机数据？") },
            text = { Text("将删除消息、备忘、简报、长期记忆和回收站内容，保留设置和 API Key。此操作不可恢复。") },
            confirmButton = {
                LiquidTextButton(onClick = {
                    confirmClear = false
                    scope.launch {
                        runCatching {
                            withContextIo { InfoAgentDatabase.get(context).clearAllTables() }
                        }.onSuccess { message = "已清空本机数据" }
                            .onFailure { message = "清空失败：${it.message?.take(80)}" }
                    }
                }) { Text("清空", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { LiquidTextButton(onClick = { confirmClear = false }) { Text("取消") } },
        )
    }
}

private suspend fun withContextIo(block: () -> Unit) = kotlinx.coroutines.withContext(Dispatchers.IO) { block() }

private fun cloudStatus(cloud: CloudSettings): String = when {
    cloud.lastCheck().contains("发现新版本") -> " · 有新版"
    cloud.lastCheck().contains("已是最新") -> " · 已最新"
    else -> ""
}

@Composable
private fun GroupHeader(title: String) {
    Text(
        title,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 28.dp, top = 18.dp, bottom = 6.dp),
    )
}

@Composable
private fun SettingRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    value: String,
    onClick: () -> Unit,
    danger: Boolean = false,
) {
    Column {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 3.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                .heightIn(min = 70.dp)
                .clickable(onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Start,
        ) {
            val iconFill = when (icon) {
                Icons.Outlined.Notifications -> Color(0xFFD53E4C)
                Icons.Outlined.Schedule -> Color(0xFF5C57C8)
                Icons.Outlined.Description -> Color(0xFF087B68)
                Icons.Outlined.Palette -> Color(0xFF9251B7)
                Icons.Outlined.Info -> Color(0xFF596477)
                else -> if (danger) Color(0xFFBE2934) else Color(0xFF0766CA)
            }
            Box(Modifier.size(36.dp).background(iconFill, RoundedCornerShape(10.dp)),
                contentAlignment = Alignment.Center) {
                Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                )
                if (subtitle.isNotBlank()) {
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (value.isNotBlank()) {
                Text(
                    value,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 8.dp).widthIn(max = 120.dp),
                )
            }
            Icon(
                Icons.Outlined.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}



