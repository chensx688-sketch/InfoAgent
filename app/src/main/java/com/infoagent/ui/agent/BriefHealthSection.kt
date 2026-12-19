package com.infoagent.ui.agent

import android.app.ActivityManager
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.util.Log
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.room.InvalidationTracker
import com.infoagent.capture.NotificationAccess
import com.infoagent.capture.NotifyCaptureService
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.remind.BriefDurablePlanStore
import com.infoagent.remind.BriefDurablePlanStore.HealthPhase
import com.infoagent.remind.BriefingScheduler
import com.infoagent.remind.NotificationChannels
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.withContext
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.infoagent.ui.design.LiquidTextButton

internal enum class BriefHealthPhase(val label: String) {
    Paused("定时 AI 简报已暂停"),
    NotRegistered("未找到已登记计划"),
    Planned("计划已登记"),
    DueUnclaimed("已到计划时间，未记录领取"),
    StartedUnconfirmed("有启动记录，结果未确认"),
    WaitingRetry("等待重试"),
    MissedWindow("超过补跑时限，未补跑"),
    Generated("已生成"),
    GeneratedLate("已生成，完成时间晚于计划"),
    NoContent("正常跳过：没有相关内容"),
    RecentBrief("正常跳过：距离上次简报不足 5 分钟"),
    SetupNeeded("未生成：模型未配置"),
    Limited("未生成：本次受限"),
    Failed("本次生成失败"),
    Unknown("原因未确认"),
}

internal data class BriefHealthEntry(
    val windowLabel: String,
    val scheduledLabel: String,
    val phase: BriefHealthPhase,
    val completionLabel: String? = null,
)

internal enum class BriefAlertSetting(val label: String) {
    Enabled("简报通知：系统允许，不代表每次一定送达"),
    Disabled("简报通知：系统已关闭，仍可在应用内查看简报"),
    ChannelBlocked("简报通知：此类别已关闭，仍可在应用内查看简报"),
    Unknown("简报通知：未确认此类别状态"),
}

internal enum class MemoAlertSetting(val label: String) {
    Permitted("备忘通知：系统允许"),
    Disabled("备忘通知：系统已关闭"),
    ChannelBlocked("备忘通知：关键时间提醒类别已关闭"),
    Unknown("备忘通知：未确认关键时间提醒类别状态"),
}

internal enum class BriefCaptureSetting(val label: String) {
    Denied("消息采集：未开启通知使用权"),
    NotConnected("消息采集：已有通知使用权，当前未连接"),
    Connected("消息采集：当前监听已连接"),
}

internal data class BriefHealthUi(
    val next: BriefHealthEntry? = null,
    val recent: List<BriefHealthEntry> = emptyList(),
    val lastMissed: BriefHealthEntry? = null,
    val alert: BriefAlertSetting = BriefAlertSetting.Unknown,
    val capture: BriefCaptureSetting? = null,
    val memoAlert: MemoAlertSetting? = null,
    val memoExactAllowed: Boolean? = null,
    val backgroundRestricted: Boolean? = null,
    val loadFailed: Boolean = false,
    val scheduledPaused: Boolean = false,
)

internal fun BriefHealthUi.summary(): String {
    if (loadFailed) return "暂时未能读取简报记录"
    if (scheduledPaused) return "定时 AI 简报已暂停"
    if (recent.any { it.phase == BriefHealthPhase.DueUnclaimed }) return "有档期已到时，尚未记录领取"
    if (recent.any { it.phase == BriefHealthPhase.StartedUnconfirmed }) return "有一份简报已启动，结果尚未确认"
    return next?.let { "下次计划：${it.scheduledLabel} ${it.windowLabel}".trimEnd() } ?: "未读取到已登记的下一档计划"
}

@Composable
internal fun BriefHealthCard(
    health: BriefHealthUi?,
    expanded: Boolean,
    onToggle: () -> Unit,
    onRefresh: () -> Unit,
    onOpenSection: ((String) -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = colors.surfaceContainerHigh,
    ) {
        Column(
            Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text("运行状态", style = MaterialTheme.typography.titleSmall)
            Text(
                health?.summary() ?: "正在读取本机档期记录…",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            LiquidTextButton(
                onClick = onToggle,
                modifier = Modifier.semantics { stateDescription = if (expanded) "已展开" else "已收起" },
            ) { Text(if (expanded) "收起状态" else "查看详情") }
            if (expanded) {
                health?.let {
                    if (it.recent.isEmpty() && !it.loadFailed) Text("今天还没有可核对的简报记录。",
                        style = MaterialTheme.typography.bodySmall)
                    it.recent.forEach { entry -> BriefHealthRecord(entry) }
                    it.lastMissed?.let { missed ->
                        Text("此前错过的档期", style = MaterialTheme.typography.labelMedium)
                        BriefHealthRecord(missed)
                    }
                    Text(it.alert.label, style = MaterialTheme.typography.bodySmall)
                    it.capture?.let { capture -> Text(capture.label, style = MaterialTheme.typography.bodySmall) }
                    it.memoAlert?.let { memo -> Text(memo.label, style = MaterialTheme.typography.bodySmall) }
                    it.memoExactAllowed?.let { exact ->
                        Text(
                            exactReminderLabel(exact),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    it.backgroundRestricted?.let { restricted ->
                        Text(
                            if (restricted) "系统后台：当前限制此应用" else "系统后台：未报告显式限制",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
                Text(
                    "计划时间不是系统保证；省电或强行停止后，系统可能推迟或阻止启动。单凭本机记录不能确认原因。",
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                )
                Text(
                    when {
                        health?.recent?.any { it.phase == BriefHealthPhase.SetupNeeded } == true ->
                            "需要配置时，返回设置首页打开「模型」。"
                        health?.capture == BriefCaptureSetting.NotConnected || health?.capture == BriefCaptureSetting.Denied ->
                            "要检查采集连接，返回设置首页打开「消息采集」。"
                        health?.memoExactAllowed == false || health?.memoAlert == MemoAlertSetting.Disabled ||
                            health?.memoAlert == MemoAlertSetting.ChannelBlocked -> "可在「通知与提醒」查看和管理系统权限。"
                        else -> "改过时间后，先点本页「保存并重排」，再刷新核对记录。"
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
                onOpenSection?.let { open ->
                    when {
                        health?.recent?.any { it.phase == BriefHealthPhase.SetupNeeded } == true ->
                            LiquidTextButton(onClick = { open("model") }) { Text("打开模型设置") }
                        health?.capture == BriefCaptureSetting.NotConnected || health?.capture == BriefCaptureSetting.Denied ->
                            LiquidTextButton(onClick = { open("capture") }) { Text("打开消息采集") }
                        health?.memoExactAllowed == false || health?.memoAlert == MemoAlertSetting.Disabled ||
                            health?.memoAlert == MemoAlertSetting.ChannelBlocked ->
                            LiquidTextButton(onClick = { open("permissions") }) { Text("打开通知与提醒") }
                        else -> Unit
                    }
                }
                LiquidTextButton(onClick = onRefresh) { Text("刷新状态") }
            }
        }
    }
}


@Composable
private fun BriefHealthRecord(entry: BriefHealthEntry) {
    Column {
        Text("${entry.scheduledLabel} ${entry.windowLabel}", style = MaterialTheme.typography.labelMedium)
        Text(
            listOfNotNull(entry.phase.label, entry.completionLabel?.let { "结束 $it" }).joinToString(" · "),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
internal fun ScheduledBriefHealthSection(context: Context, configurationChanged: Int, onOpenSection: ((String) -> Unit)? = null) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var health by remember(context, lifecycle, configurationChanged, refresh) { mutableStateOf<BriefHealthUi?>(null) }
    LaunchedEffect(context, lifecycle, configurationChanged, refresh) {
        lifecycle.collectBriefHealthWhileStarted(context) { health = it }
    }
    BriefHealthCard(health, expanded, { expanded = !expanded }, { ++refresh }, onOpenSection)
}

@OptIn(ExperimentalCoroutinesApi::class)
internal suspend fun Lifecycle.collectBriefHealthWhileStarted(
    context: Context,
    database: () -> InfoAgentDatabase = { InfoAgentDatabase.get(context.applicationContext) },
    render: (BriefHealthUi?) -> Unit,
) {
    repeatOnLifecycle(Lifecycle.State.STARTED) {
        try {
            // Room observes persisted scheduling evidence; resuming rechecks permissions
            // independently, even without a database write.
            merge(briefHealthRoomChanges(database), briefHealthResumes())
                .conflate()
                .map { readBriefHealth(context, database) }
                .distinctUntilChanged()
                .collect { render(it) }
        } finally {
            // Completion of the old repeat block precedes any subsequent STARTED block.
            render(null)
        }
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
private fun Lifecycle.briefHealthResumes() = callbackFlow {
    val lifecycle = this@briefHealthResumes
    var registering = true
    val observer = LifecycleEventObserver { _, event ->
        // The Room subscription already schedules the first read. addObserver may
        // synchronously replay ON_RESUME while catching up to the current state.
        if (!registering && event == Lifecycle.Event.ON_RESUME) trySend(Unit)
    }
    lifecycle.addObserver(observer)
    registering = false
    awaitClose { lifecycle.removeObserver(observer) }
}

@OptIn(ExperimentalCoroutinesApi::class)
private fun briefHealthRoomChanges(database: () -> InfoAgentDatabase) = callbackFlow {
    val tracker = database().invalidationTracker
    val observer = object : InvalidationTracker.Observer("scheduled_run", "stored_content_epoch") {
        override fun onInvalidated(tables: Set<String>) { trySend(Unit) }
    }
    tracker.addObserver(observer)
    // Read after registration so a commit during first rendering cannot be lost.
    trySend(Unit)
    awaitClose { tracker.removeObserver(observer) }
}.flowOn(Dispatchers.IO).catch { error ->
    if (error is CancellationException) throw error
    // Still allow the normal read/failure state, on-resume reads and explicit reload.
    Log.w("ScheduledBriefHealth", "无法监听本机档期变化", error)
    emit(Unit)
}

private suspend fun readBriefHealth(
    context: Context, database: () -> InfoAgentDatabase,
): BriefHealthUi = withContext(Dispatchers.IO) {
    // Read current settings and platform facts without triggering capture, work, or notification actions.
    val alert = try {
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) {
            BriefAlertSetting.Disabled
        } else {
            val manager = context.getSystemService(NotificationManager::class.java)
            val channel = manager?.getNotificationChannel(NotificationChannels.BRIEFING)
            when {
                channel == null -> BriefAlertSetting.Unknown
                channel.importance == NotificationManager.IMPORTANCE_NONE -> BriefAlertSetting.ChannelBlocked
                else -> BriefAlertSetting.Enabled
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("ScheduledBriefHealth", "无法核对系统简报通知状态", e)
        BriefAlertSetting.Unknown
    }
    val capture = when {
        !NotificationAccess.isGranted(context) -> BriefCaptureSetting.Denied
        NotifyCaptureService.isConnected -> BriefCaptureSetting.Connected
        else -> BriefCaptureSetting.NotConnected
    }
    val restricted = if (Build.VERSION.SDK_INT >= 28) runCatching {
        context.getSystemService(ActivityManager::class.java)?.isBackgroundRestricted
    }.getOrNull() else null
    val memo = readReminderPermissions(context)
    val basic = BriefHealthUi(
        alert = alert,
        memoAlert = memo.channel.memoAlertSetting(),
        memoExactAllowed = memo.exact,
        capture = capture,
        backgroundRestricted = restricted,
    )
    try {
        val now = System.currentTimeMillis()
        val snapshot = BriefingScheduler.snapshot(context)
        val health = BriefDurablePlanStore.health(database(), snapshot, now)
        fun entryFor(record: BriefDurablePlanStore.SlotHealth) =
            BriefHealthEntry(
                windowLabel = record.slot.label,
                scheduledLabel = record.expectedAt?.let { briefHealthTime(it, now, snapshot.zone) }
                    ?: "%02d:%02d".format(record.slot.hour, record.slot.minute),
                phase = briefHealthPhase(record.phase),
                completionLabel = record.completedAt?.let { briefHealthTime(it, now, snapshot.zone) },
            )
        val recent = health.slots.map(::entryFor)
        val localNow = Instant.ofEpochMilli(now).atZone(snapshot.zone)
        val next = health.nextPlanAt?.let { at ->
            val label = snapshot.slots.firstOrNull { slot ->
                BriefingScheduler.nextTrigger(localNow, slot.hour, slot.minute).toInstant().toEpochMilli() == at
            }?.label.orEmpty()
            BriefHealthEntry(label, briefHealthTime(at, now, snapshot.zone), BriefHealthPhase.Planned)
        }
        basic.copy(next = next, recent = recent, lastMissed = health.lastMissed?.let(::entryFor), scheduledPaused = !snapshot.enabled)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        basic.copy(loadFailed = true)
    }
}

internal fun briefHealthPhase(phase: HealthPhase): BriefHealthPhase = when (phase) {
    HealthPhase.PAUSED -> BriefHealthPhase.Paused
    HealthPhase.NOT_REGISTERED -> BriefHealthPhase.NotRegistered
    HealthPhase.PLANNED -> BriefHealthPhase.Planned
    HealthPhase.DUE_UNCLAIMED -> BriefHealthPhase.DueUnclaimed
    HealthPhase.RUNNING_UNCONFIRMED -> BriefHealthPhase.StartedUnconfirmed
    HealthPhase.RETRY -> BriefHealthPhase.WaitingRetry
    HealthPhase.MISSED_WINDOW -> BriefHealthPhase.MissedWindow
    HealthPhase.GENERATED -> BriefHealthPhase.Generated
    HealthPhase.GENERATED_LATE -> BriefHealthPhase.GeneratedLate
    HealthPhase.NO_CONTENT -> BriefHealthPhase.NoContent
    HealthPhase.RECENT_BRIEF -> BriefHealthPhase.RecentBrief
    HealthPhase.MODEL_CONFIG -> BriefHealthPhase.SetupNeeded
    HealthPhase.BUDGET -> BriefHealthPhase.Limited
    HealthPhase.FAILED -> BriefHealthPhase.Failed
    HealthPhase.AMBIGUOUS -> BriefHealthPhase.Unknown
}

private val BRIEF_CLOCK_FORMAT = DateTimeFormatter.ofPattern("HH:mm")
private val BRIEF_DATE_TIME_FORMAT = DateTimeFormatter.ofPattern("M月d日 HH:mm")

internal fun briefHealthTime(at: Long, now: Long, zone: ZoneId): String {
    val currentDate = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val localAt = Instant.ofEpochMilli(at).atZone(zone)
    return when (localAt.toLocalDate()) {
        currentDate -> localAt.format(BRIEF_CLOCK_FORMAT)
        currentDate.plusDays(1) -> "明天 " + localAt.format(BRIEF_CLOCK_FORMAT)
        else -> localAt.format(BRIEF_DATE_TIME_FORMAT)
    }
}
