package com.infoagent.ui.agent
import com.infoagent.ui.design.LiquidSwitch

import com.infoagent.ui.design.LiquidTextButton
import com.infoagent.ui.design.LiquidButton
import com.infoagent.ui.design.LiquidOutlinedButton
import com.infoagent.ui.design.LiquidFilterChip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.infoagent.BuildConfig
import com.infoagent.cloud.ApkUpdater
import com.infoagent.cloud.HealthCollector
import com.infoagent.cloud.HealthReporter
import com.infoagent.cloud.InstallResult
import com.infoagent.cloud.SignatureChangedException
import com.infoagent.cloud.ReportMode
import com.infoagent.cloud.UpdateCheck
import com.infoagent.cloud.UpdateChecker
import com.infoagent.cloud.UpdateInfo
import com.infoagent.data.settings.CloudSettings
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 云端更新与状态：
 * - OTA：GitHub raw 清单 → Release APK → 校验 SHA/签名 → 拉起系统安装器；
 * - 状态：Gist 或 Webhook（默认关闭；raw 只读，写状态必须给可写端点）。
 * 不做静默安装——Android 必须由用户确认，本模块只负责把正确的包送到安装器。
 */
@Composable
internal fun CloudSettingsSection(context: android.content.Context) {
    val scope = rememberCoroutineScope()
    val settings = remember { CloudSettings(context.applicationContext) }
    val updater = remember { ApkUpdater(context.applicationContext) }

    var enabled by remember { mutableStateOf(false) }
    var reportActive by remember { mutableStateOf(false) }
    var manifestUrl by remember { mutableStateOf("") }
    var mode by remember { mutableStateOf(ReportMode.NONE) }
    var reportUrl by remember { mutableStateOf("") }
    var gistId by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    var hint by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf(0) }
    var available by remember { mutableStateOf<UpdateInfo?>(null) }
    var lastCheck by remember { mutableStateOf("") }
    var lastReport by remember { mutableStateOf("") }
    var autoUpdate by remember { mutableStateOf(true) }
    // 已下载且校验通过的包：切页/重启后直接装，不重下
    var pending by remember { mutableStateOf<java.io.File?>(null) }
    // 换签名的具体说明（下载校验阶段才发现）
    var keyChanged by remember { mutableStateOf<String?>(null) }
    var updaterToken by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        enabled = settings.enabled()
        reportActive = enabled
        manifestUrl = settings.manifestUrl()
        mode = settings.reportMode()
        reportUrl = settings.reportUrl()
        gistId = settings.gistId()
        token = ""
        autoUpdate = settings.autoUpdate()
        updaterToken = settings.updaterToken()
        lastCheck = settings.lastCheck()
        lastReport = settings.lastReport()
    }

    fun stamp(ts: Long): String = if (ts <= 0) "从未" else
        SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(ts))

    Text("云端更新与状态", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
    Text(
        "更新走 GitHub Release：应用只读清单、校验 SHA-256 与签名后拉起系统安装器，" +
            "不会静默安装。状态上报默认关闭；raw 清单是只读的，要云端看到状态需填 Gist/Webhook。",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 2.dp),
    )

    Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        LiquidSwitch(label = "自动检查更新", checked = autoUpdate, onCheckedChange = {
            autoUpdate = it
            settings.setAutoUpdate(it)
        })
        Spacer(Modifier.width(8.dp))
        Text(
            if (autoUpdate) "每天自动检查更新（有新版本发通知）" else "不自动检查（仍可手动检查）",
            style = MaterialTheme.typography.bodySmall,
        )
    }

    Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        LiquidSwitch(label = "云端状态上报", checked = enabled, enabled = !busy, onCheckedChange = { on ->
            enabled = on
            if (!on) {
                busy = true
                scope.launch {
                    val stopped = withContext(Dispatchers.IO) { settings.disableReport() }
                    reportActive = settings.enabled()
                    busy = false
                    hint = if (stopped) "已关闭云端上报" else "关闭未能保存，请重试"
                }
            }
        })
        Spacer(Modifier.width(8.dp))
        Text(
            when {
                enabled && !reportActive -> "待确认，保存后才会启用"
                reportActive -> "已启用（修改地址或方式需另存）"
                else -> "已关闭（与更新无关）"
            },
            style = MaterialTheme.typography.bodySmall,
        )
    }

    OutlinedTextField(
        value = manifestUrl,
        onValueChange = { manifestUrl = it },
        label = { Text("更新清单地址（留空 = 用内置多源）") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
    )
    Text(
        "内置源会按顺序回退：" +
            com.infoagent.cloud.ManifestSources.defaults.joinToString(" → ") { it.substringAfter("//").take(28) },
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 2.dp),
    )

    // 仓库私有后必须有只读令牌才读得到清单；令牌只存本机加密区
    OutlinedTextField(
        value = updaterToken,
        onValueChange = { updaterToken = it },
        label = { Text("更新令牌（仓库私有时必填，read-only）") },
        singleLine = true,
        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
    )
    Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        LiquidTextButton(enabled = !busy, onClick = {
            settings.setUpdaterToken(updaterToken)
            hint = if (updaterToken.isBlank()) "已清空更新令牌（仓库私有后无法更新）" else "更新令牌已保存"
        }) { Text("保存令牌") }
        Text(
            if (updaterToken.isBlank()) "未填：只能读公开仓库" else "已填：清单只走直连 raw（jsDelivr 读不到私有内容）",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    Text(
        "当前版本 ${BuildConfig.VERSION_NAME}（${BuildConfig.VERSION_CODE}）",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 6.dp),
    )

    SettingsActions(Modifier.padding(top = 10.dp)) {
        LiquidButton(enabled = !busy, onClick = {
            busy = true
            scope.launch {
                hint = try {
                    if (withContext(Dispatchers.IO) { settings.saveManifestUrl(manifestUrl) }) "更新地址已保存"
                    else "更新地址保存失败"
                } catch (e: IllegalArgumentException) {
                    e.message ?: "更新地址无效"
                } finally {
                    busy = false
                }
            }
        }) { Text("保存更新地址") }
        LiquidOutlinedButton(enabled = !busy, onClick = {
            busy = true
            scope.launch {
                hint = "正在检查已保存的更新地址…"
                val result = try {
                    withContext(Dispatchers.IO) {
                        val (urls, token) = settings.savedUpdateRequest()
                        UpdateChecker(context.applicationContext, token = token).checkAny(urls, BuildConfig.VERSION_CODE)
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    UpdateCheck.Failed("未能读取更新设置，请重试")
                } finally {
                    busy = false
                }
                when (result) {
                    is UpdateCheck.Available -> {
                        available = result.info
                        pending = updater.pendingFile(result.info)
                        hint = "发现 ${result.info.versionName}：${result.info.notes.ifBlank { "可下载安装" }}"
                    }
                    UpdateCheck.Latest -> {
                        available = null
                        pending = null
                        hint = "已是最新版本"
                    }
                    is UpdateCheck.Unsupported -> {
                        available = null
                        pending = null
                        hint = "发现 ${result.info.versionName}，但它要求 Android ${result.info.minSdk}+，" +
                            "当前系统 ${android.os.Build.VERSION.SDK_INT} 装不了"
                    }
                    is UpdateCheck.Failed -> {
                        available = null
                        pending = null
                        hint = result.reason
                    }
                }
                settings.setLastCheck(result, hint.orEmpty())
                lastCheck = hint.orEmpty()
            }
        }) { Text("检查更新") }
    }

    available?.let { info ->
        // 已经下好且校验过（切页/重启后回来）→ 直接装，不必重下 13MB
        pending?.let { file ->
            LiquidButton(
                enabled = !busy,
                onClick = {
                    scope.launch {
                        busy = true
                        try {
                            when (val r = updater.install(file, info)) {
                                InstallResult.Started -> hint = "已拉起系统安装器，请确认安装"
                                InstallResult.NeedPermission -> {
                                    hint = "需要允许「安装未知应用」，已打开设置；授权后回来再点安装"
                                    updater.openInstallPermissionSettings()
                                }
                                is InstallResult.Failed -> hint = r.reason
                            }
                        } finally {
                            busy = false
                        }
                    }
                },
                modifier = Modifier.padding(top = 8.dp),
            ) { Text("安装已下载的 ${info.versionName}") }
        }
        LiquidButton(
            enabled = !busy,
            onClick = {
                scope.launch {
                    busy = true
                    try {
                        progress = 0
                        hint = "正在下载 ${info.versionName}…（直连失败会自动换镜像）"
                        val file = withContext(Dispatchers.IO) {
                            ApkUpdater(context.applicationContext, token = settings.savedUpdateRequest().second).download(info) { progress = it }
                        }
                        file.fold(
                            onSuccess = { done ->
                                hint = if (done.mirrored) "已通过镜像下载并校验通过" else "下载完成，校验通过"
                                pending = done.file
                                when (val r = updater.install(done.file, info)) {
                                    InstallResult.Started -> hint += "，已拉起系统安装器"
                                    InstallResult.NeedPermission -> {
                                        hint += "；需要允许「安装未知应用」，已打开设置"
                                        updater.openInstallPermissionSettings()
                                    }
                                    is InstallResult.Failed -> hint = r.reason
                                }
                            },
                            onFailure = { e ->
                                if (e is SignatureChangedException) {
                                    keyChanged = e.detail
                                }
                                hint = e.message?.take(160) ?: "下载失败"
                            },
                        )
                    } finally {
                        busy = false
                    }
                }
            },
            modifier = Modifier.padding(top = 8.dp),
        ) {
            Text(if (busy && progress in 0..99) "下载中 $progress%" else "下载并安装 ${info.versionName}")
        }
        // 换签名：系统不允许覆盖安装，只能说明白「先导出、再卸载、再装、再导入」
        if (info.keyChange || keyChanged != null) {
            Text(
                keyChanged ?: "这个版本换了签名证书：系统不允许跨签名覆盖安装。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 6.dp),
            )
            Text(
                "一次性处理：设置页「导出备份」→ 卸载本应用 → 点下面按钮下载安装新版 → 再「导入备份」。" +
                    "之后每次更新都不再需要这样操作。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp),
            )
            LiquidOutlinedButton(
                enabled = !busy,
                onClick = { updater.openReleasePage(info.apkUrls.first()) },
                modifier = Modifier.padding(top = 6.dp),
            ) { Text("打开下载页") }
        }
        Text(
            "清单给了 ${info.apkUrls.size} 个下载地址（直连 + 镜像）；版本 ${info.versionName}（${info.versionCode}），" +
                "SHA-256 与签名都会校验，校验不过的包不会进安装器。",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp),
        )
    }

    Text("状态上报（可选）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 14.dp))
    Text(
        "发送版本、监听状态、最近处理时间和今日收集条数，不含聊天正文。开启并保存后才生效。" +
            "Gist 或 HTTPS Webhook 令牌只存本机加密区；换目的地时不会沿用旧令牌。",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 2.dp),
    )

    SettingsActions(Modifier.padding(top = 8.dp)) {
        LiquidFilterChip(selected = mode == ReportMode.NONE, onClick = { mode = ReportMode.NONE }, label = { Text("关闭") })
        LiquidFilterChip(selected = mode == ReportMode.WEBHOOK, onClick = { mode = ReportMode.WEBHOOK }, label = { Text("Webhook") })
        LiquidFilterChip(selected = mode == ReportMode.GIST, onClick = { mode = ReportMode.GIST }, label = { Text("Gist") })
    }

    if (mode == ReportMode.WEBHOOK) {
        OutlinedTextField(
            value = reportUrl,
            onValueChange = { reportUrl = it },
            label = { Text("Webhook 地址") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        )
    }
    if (mode == ReportMode.GIST) {
        OutlinedTextField(
            value = gistId,
            onValueChange = { gistId = it },
            label = { Text("Gist ID") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        )
    }
    if (mode != ReportMode.NONE) {
        OutlinedTextField(
            value = token,
            onValueChange = { token = it },
            supportingText = { Text("未换地址时留空保留已存令牌；换地址请重新填写") },
            label = { Text(if (mode == ReportMode.GIST) "GitHub token（gist 权限）" else "Bearer token（可选）") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        )
    }

    SettingsActions(Modifier.padding(top = 8.dp)) {
        LiquidButton(enabled = !busy && enabled, onClick = {
            val selectedMode = mode
            val target = reportUrl
            val id = gistId
            val key = token.takeUnless { it.isBlank() }
            busy = true
            scope.launch {
                try {
                    val saved = withContext(Dispatchers.IO) {
                        settings.saveReport(true, selectedMode, target, id, key)
                    }
                    if (saved) token = ""
                    hint = if (saved) "上报设置已保存" else "上报设置未能保存"
                } catch (e: IllegalArgumentException) {
                    hint = e.message ?: "上报设置无效"
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    hint = "上报设置未能保存"
                } finally {
                    reportActive = settings.enabled()
                    busy = false
                }
            }
        }) { Text(if (mode == ReportMode.NONE) "确认关闭上报" else "确认保存并开启上报") }
        LiquidOutlinedButton(enabled = !busy && reportActive && enabled, onClick = {
            busy = true
            scope.launch {
                try {
                    hint = "正在按已保存设置上报…"
                    val config = settings.activeReportConfig()
                    if (config == null) {
                        hint = "未开启上报，未发送"
                        return@launch
                    }
                    val snapshot = HealthCollector.collect(context.applicationContext)
                    if (settings.activeReportConfig() != config) {
                        hint = "上报设置已变更，未发送"
                        return@launch
                    }
                    val text = HealthReporter().report(config, snapshot).getOrElse { "上报失败，请检查连接" }
                    settings.setLastReport(text)
                    lastReport = text
                    hint = text
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    hint = "上报失败，请检查本机设置和连接"
                } finally {
                    busy = false
                }
            }
        }) { Text("按已保存设置上报") }
    }

    if (lastCheck.isNotBlank()) {
        Text(
            "上次检查：$lastCheck（${stamp(settings.lastCheckAt())}）",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
    if (lastReport.isNotBlank()) {
        Text(
            "上次上报：$lastReport（${stamp(settings.lastReportAt())}）",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
    hint?.let {
        Text(
            it,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
    Spacer(Modifier.height(8.dp))
}
