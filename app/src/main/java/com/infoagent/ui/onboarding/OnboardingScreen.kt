package com.infoagent.ui.onboarding

import com.infoagent.ui.design.LiquidTextButton
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.infoagent.capture.NotificationAccess
import com.infoagent.data.settings.SettingsRepository
import com.infoagent.ui.design.FrostedBackground
import com.infoagent.ui.design.GhostPill
import com.infoagent.ui.design.GlassSurface
import com.infoagent.ui.design.PrimaryPill
import com.infoagent.ui.design.NestedActionGroup
import com.infoagent.ui.design.LiquidButton
import com.infoagent.ui.design.Space
import kotlinx.coroutines.launch

/**
 * 首启向导（§5）：欢迎 → 通知使用权 → 连接智能大脑 → 就绪。
 * 完成状态记 DataStore，之后不再出现。
 */
@Composable
fun OnboardingScreen(onDone: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings = remember { SettingsRepository(context) }
    var step by rememberSaveable { mutableIntStateOf(0) }
    var granted by remember { mutableStateOf(NotificationAccess.isGranted(context)) }
    var baseUrl by remember { mutableStateOf("https://api.deepseek.com/v1") }
    var model by remember { mutableStateOf("deepseek-chat") }
    var apiKey by remember { mutableStateOf("") }
    var saveError by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                granted = NotificationAccess.isGranted(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    FrostedBackground {
        Column(
            Modifier
                .fillMaxSize().systemBarsPadding().imePadding()
                .padding(horizontal = Space.xl, vertical = Space.xl)
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(Space.lg))
            Text(androidx.compose.ui.res.stringResource(com.infoagent.R.string.app_name),
                style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(Space.xs))
            Text(
                "第 ${step + 1} / 4 步",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(Space.xl))

            when (step) {
                0 -> StepWelcome()
                1 -> StepPermission(granted) { NotificationAccess.openSettings(context) }
                2 -> StepApi(
                    baseUrl = baseUrl,
                    model = model,
                    apiKey = apiKey,
                    error = saveError,
                    saving = saving,
                    onBaseUrl = { baseUrl = it },
                    onModel = { model = it },
                    onKey = { apiKey = it },
                    onSave = {
                        if (!saving) {
                            saving = true
                            scope.launch {
                                try {
                                    saveError = settings.saveApi(baseUrl, "/chat/completions", model, 0.3, 2048, apiKey)
                                    if (saveError == null) step = 3
                                } catch (e: kotlinx.coroutines.CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    saveError = "无法保存，请检查本机存储后重试"
                                } finally {
                                    saving = false
                                }
                            }
                        }
                    },
                )
                else -> StepDone()
            }

            Spacer(Modifier.height(Space.xl))
            NestedActionGroup(horizontalAlignment = Alignment.CenterHorizontally) {
                if (step > 0) {
                    LiquidTextButton(enabled = !saving, onClick = { step-- }) { Text("上一步") }
                }
                when (step) {
                    0 -> PrimaryPill(
                        text = "开始配置",
                        onClick = {
                            granted = NotificationAccess.isGranted(context)
                            step = 1
                        },
                    )
                    2 -> LiquidTextButton(enabled = !saving, onClick = { step = 3 }) { Text("先跳过，稍后再填") }
                    3 -> PrimaryPill(
                        text = "开始使用",
                        onClick = {
                            scope.launch {
                                settings.markOnboarded()
                                onDone()
                            }
                        },
                    )
                    else -> PrimaryPill(
                        text = if (granted) "已开启，下一步" else "暂不授权，继续",
                        onClick = { step++ },
                    )
                }
            }
            Spacer(Modifier.height(Space.md))
            if (step == 1 && !granted) {
                LiquidTextButton(onClick = { granted = NotificationAccess.isGranted(context) }) {
                    Text("我已开启，刷新状态")
                }
                Text(
                    "暂时不开也能用：进软件后可以在「消息」页手动粘贴导入聊天记录。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(Space.md))
            Text(
                "消息先保存在本机。配置模型后，自动整理和简报会向所选模型发送本机筛出的相关消息；长期记忆会发送你手写或确认过的备忘。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun StepWelcome() {
    GlassSurface(modifier = Modifier.fillMaxWidth(), strong = true, shadow = 12.dp) {
        Column(Modifier.padding(Space.xl), horizontalAlignment = Alignment.CenterHorizontally) {
            com.infoagent.ui.design.InboxMark()
            Spacer(Modifier.height(Space.lg))
            Text(
                "从聊天到待办",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Medium,
            )
            Spacer(Modifier.height(Space.sm))
            Text(
                "从微信和 QQ 通知里整理待办，按时提醒。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(Space.md))
            Text(
                "早、午、晚各一份简报。点开备忘的来源，随时核对原话。",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun StepPermission(granted: Boolean, onOpen: () -> Unit) {
    GlassSurface(modifier = Modifier.fillMaxWidth(), strong = true, shadow = 12.dp) {
        Column(Modifier.padding(Space.xl), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                Icons.Outlined.NotificationsActive,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.height(40.dp),
            )
            Spacer(Modifier.height(Space.md))
            Text("开启通知读取权限", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(Space.sm))
            Text(
                "1. 点下面按钮，在系统列表里找到「${androidx.compose.ui.res.stringResource(com.infoagent.R.string.app_name)}」并打开开关。\n2. 记得在微信「设置 → 新消息通知」里打开「通知显示消息详情」，否则小助理只能看到「收到一条消息」。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(Space.lg))
            if (granted) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(6.dp))
                    Text("权限已开启", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Medium)
                }
            } else {
                GhostPill(text = "去系统设置开启", onClick = onOpen)
            }
        }
    }
}

@Composable
private fun StepApi(
    baseUrl: String,
    model: String,
    apiKey: String,
    error: String?,
    saving: Boolean,
    onBaseUrl: (String) -> Unit,
    onModel: (String) -> Unit,
    onKey: (String) -> Unit,
    onSave: () -> Unit,
) {
    var showAdvanced by remember { mutableStateOf(false) }
    GlassSurface(modifier = Modifier.fillMaxWidth(), strong = true, shadow = 12.dp) {
        Column(Modifier.padding(Space.xl)) {
            Text("连接模型（可选）", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(Space.xs))
            Text(
                "填入密钥后，小助理就能自动帮你总结报告、提取待办；密钥加密存在手机本机。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = apiKey,
                onValueChange = onKey,
                label = { Text("智能服务密钥（API Key）") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                visualTransformation = PasswordVisualTransformation(),
                enabled = !saving,
                modifier = Modifier.fillMaxWidth().padding(top = Space.md),
            )
            LiquidTextButton(enabled = !saving, onClick = { showAdvanced = !showAdvanced }) {
                Text(if (showAdvanced) "收起高级选项" else "高级选项（默认 DeepSeek，一般不用改）")
            }
            if (showAdvanced) {
                OutlinedTextField(
                    value = baseUrl,
                    onValueChange = onBaseUrl,
                    label = { Text("服务地址") },
                    singleLine = true,
                    enabled = !saving,
                    modifier = Modifier.fillMaxWidth().padding(top = Space.xs),
                )
                OutlinedTextField(
                    value = model,
                    onValueChange = onModel,
                    label = { Text("模型名称") },
                    singleLine = true,
                    enabled = !saving,
                    modifier = Modifier.fillMaxWidth().padding(top = Space.sm),
                )
            }
            error?.let {
                Spacer(Modifier.height(Space.xs))
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall)
            }
            Spacer(Modifier.height(Space.md))
            LiquidButton(
                modifier = Modifier.fillMaxWidth(),
                enabled = !saving,
                onClick = onSave,
            ) { Text(if (saving) "正在保存…" else "保存并继续") }
        }
    }
}

@Composable
private fun StepDone() {
    GlassSurface(modifier = Modifier.fillMaxWidth(), strong = true, shadow = 12.dp) {
        Column(Modifier.padding(Space.xl), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                Icons.Outlined.Shield,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.height(40.dp),
            )
            Spacer(Modifier.height(Space.md))
            Text("小助理已就位", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(Space.sm))
            Text(
                "默认把简报安排在 10:00、13:30、22:00，系统有时会延后。你也可以在「消息」里手动导入，或到「今日」随时记一笔。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
