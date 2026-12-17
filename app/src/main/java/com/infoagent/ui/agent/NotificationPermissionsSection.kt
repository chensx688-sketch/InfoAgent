package com.infoagent.ui.agent

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.infoagent.remind.NotificationChannels
import com.infoagent.remind.ReminderChannel
import com.infoagent.remind.ReminderScheduler
import com.infoagent.remind.keyTimeChannel
import com.infoagent.ui.design.LiquidTextButton

internal data class ReminderPermissionSnapshot(
    val channel: ReminderChannel,
    val exact: Boolean?,
)

internal fun exactReminderLabel(exact: Boolean): String =
    if (exact) "备忘精确提醒：系统允许" else "备忘精确提醒：未授权，提醒可能延后"

internal fun readReminderPermissions(context: Context): ReminderPermissionSnapshot =
    ReminderPermissionSnapshot(
        runCatching { keyTimeChannel(context) }.getOrDefault(ReminderChannel.UNKNOWN),
        runCatching { ReminderScheduler.hasExactAlarmPermission(context) }.getOrNull(),
    )

internal fun <T> observePermissionOnResume(lifecycle: Lifecycle, read: () -> T, publish: (T) -> Unit): () -> Unit {
    val observer = LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_RESUME) publish(read())
    }
    // An already resumed LifecycleRegistry dispatches ON_RESUME during registration.
    lifecycle.addObserver(observer)
    return { lifecycle.removeObserver(observer) }
}

@Composable
internal fun rememberReminderPermissions(context: Context): ReminderPermissionSnapshot? {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var snapshot by remember(context, lifecycle) { mutableStateOf<ReminderPermissionSnapshot?>(null) }
    DisposableEffect(context, lifecycle) {
        val stop = observePermissionOnResume(lifecycle, { readReminderPermissions(context) }) { snapshot = it }
        onDispose { stop() }
    }
    return snapshot
}

internal fun ReminderChannel.memoAlertSetting(): MemoAlertSetting = when (this) {
    ReminderChannel.PERMITTED -> MemoAlertSetting.Permitted
    ReminderChannel.APP_BLOCKED -> MemoAlertSetting.Disabled
    ReminderChannel.CHANNEL_BLOCKED -> MemoAlertSetting.ChannelBlocked
    ReminderChannel.UNKNOWN -> MemoAlertSetting.Unknown
}

@Composable
internal fun NotificationPermissionsSection(context: Context) {
    val snapshot = rememberReminderPermissions(context)
    val appName = androidx.compose.ui.res.stringResource(com.infoagent.R.string.app_name)
    var fallback by remember { mutableStateOf<String?>(null) }
    fun launch(intent: Intent, manual: String) {
        fallback = if (runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess)
            null else manual
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("通知与精确提醒", style = MaterialTheme.typography.titleMedium)
        Text("这些权限影响备忘的提醒方式，不决定定时简报能否生成。",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(snapshot?.channel?.memoAlertSetting()?.label ?: "正在读取通知状态")
        if (snapshot?.channel == ReminderChannel.APP_BLOCKED || snapshot?.channel == ReminderChannel.CHANNEL_BLOCKED) {
            LiquidTextButton(modifier = Modifier.heightIn(min = 48.dp), onClick = {
                val blockedChannel = snapshot?.channel == ReminderChannel.CHANNEL_BLOCKED
                val intent = Intent(if (blockedChannel) Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS
                    else Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                if (blockedChannel) intent.putExtra(Settings.EXTRA_CHANNEL_ID, NotificationChannels.KEY_TIME)
                launch(intent, "无法打开系统页。请手动前往系统设置 → 应用 → $appName → 通知 → 关键时间提醒。")
            }) { Text("打开通知设置") }
        }
        Text(snapshot?.exact?.let(::exactReminderLabel) ?: "暂无法确认精确提醒权限")
        if (snapshot?.exact == false) {
            LiquidTextButton(modifier = Modifier.heightIn(min = 48.dp), onClick = {
                launch(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${context.packageName}")),
                    "无法打开系统页。请手动前往系统设置 → 应用 → 特殊应用权限 → 闹钟和提醒 → $appName。")
            }) { Text("打开闹钟和提醒权限") }
        }
        fallback?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}
