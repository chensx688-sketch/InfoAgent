package com.infoagent.ui.agent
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
import com.infoagent.agent.BriefRun
import com.infoagent.agent.model.Brief
import com.infoagent.agent.model.TimelineItem
import com.infoagent.data.db.MemoryFactEntity
import com.infoagent.ui.util.TimeFormat
import kotlinx.coroutines.launch

@Composable
internal fun CaptureScopeSection(context: android.content.Context) {
    val db = remember { com.infoagent.data.db.InfoAgentDatabase.get(context.applicationContext) }
    val conversations by db.messageDao().observeConversations()
        .collectAsState(initial = emptyList())
    var expanded by remember { mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val active = conversations.filter { it.muted != 1L }
    val mutedCount = conversations.size - active.size

    Text("采集范围", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
    Text(
        "实时采集现在开着。关掉某个群/个人，它的通知就不会再进简报（已存的历史保留）。" +
            "已选 ${active.size} 个" + if (mutedCount > 0) "，关闭 $mutedCount 个" else "",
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

    conversations.take(60).forEach { conv ->
        val on = conv.muted != 1L
        Row(
            Modifier.fillMaxWidth().padding(vertical = 2.dp),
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
                    (if (conv.isGroup == 1L) "群聊" else "个人"),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            LiquidSwitch(
                label = "采集 ${conv.name} 的通知",
                checked = on,
                onCheckedChange = { checked ->
                    scope.launch {
                        db.messageDao().setConversationMuted(conv.peerId, if (checked) 0L else 1L)
                    }
                },
            )
        }
    }
    if (conversations.size > 60) {
        Text(
            "只列出最近 60 个会话（按最近消息时间），其余的默认采集。",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * 外部信息：用户自己的天气 / 搜索 key。
 *
 * 为什么值得多填两个 key：模型不联网，靠常识写「11 月西湖风大」对你没用；
 * 有了这一层，简报才能写「明天杭州 12~19℃、有阵雨，带伞」这种真能用的判断。
 * key 存在本机 Keystore 加密区，只在本机生成简报时调用，不经过任何第三方服务器。
 */
@Composable
internal fun EnrichSettingsSection(context: android.content.Context) {
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val settings = remember { com.infoagent.enrich.EnrichSettings(context.applicationContext) }
    var enabled by remember { mutableStateOf(false) }
    var loaded by remember { mutableStateOf(false) }
    var weatherKey by remember { mutableStateOf("") }
    var weatherHost by remember { mutableStateOf("devapi.qweather.com") }
    var searchKey by remember { mutableStateOf("") }
    var searchEndpoint by remember { mutableStateOf("https://api.tavily.com/search") }
    var homeCity by remember { mutableStateOf("") }
    var hint by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf(false) }

    androidx.compose.runtime.LaunchedEffect(Unit) {
        if (!loaded) {
            val cfg = settings.load()
            enabled = settings.enabled()
            weatherHost = cfg.weatherHost
            searchEndpoint = cfg.searchEndpoint
            homeCity = cfg.homeCity
            weatherKey = if (cfg.weatherKey.isBlank()) "" else "已保存"
            searchKey = if (cfg.searchKey.isBlank()) "" else "已保存"
            loaded = true
        }
    }

    Text("外部信息（让建议落地）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
    Text(
        "填了之后，生成简报前会按你消息里提到的地点/日期去查天气与必要的事实，" +
            "回复建议里就能出现「明天杭州 12~19℃、有阵雨」这种具体判断。key 存本机加密区，不导出。",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 2.dp),
    )
    Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        LiquidSwitch(label = "查询外部信息", checked = enabled, onCheckedChange = {
            enabled = it
            scope.launch {
                settings.setEnabled(it)
                hint = if (it) "已开启：下次生成简报时会先查证" else "已关闭：简报只用消息与常识"
            }
        })
        Spacer(Modifier.width(8.dp))
        Text(if (enabled) "已开启" else "未开启", style = MaterialTheme.typography.bodySmall)
    }

    OutlinedTextField(
        value = homeCity,
        onValueChange = { homeCity = it },
        label = { Text("常住城市（消息没提城市时兜底查它的天气）") },
        placeholder = { Text("杭州") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
    )
    OutlinedTextField(
        value = weatherKey,
        onValueChange = { weatherKey = it },
        label = { Text("和风天气 Key") },
        placeholder = { Text("和风天气控制台 → Key 管理") },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
    )
    OutlinedTextField(
        value = weatherHost,
        onValueChange = { weatherHost = it },
        label = { Text("天气 API Host") },
        placeholder = { Text("devapi.qweather.com 或 xxxx.re.qweatherapi.com") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
    )
    OutlinedTextField(
        value = searchKey,
        onValueChange = { searchKey = it },
        label = { Text("搜索服务 Key（可选，用于查限行/营业时间/机构背景）") },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
    )
    OutlinedTextField(
        value = searchEndpoint,
        onValueChange = { searchEndpoint = it },
        label = { Text("搜索接口地址") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
    )
    Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        LiquidButton(onClick = {
            scope.launch {
                val wKey = weatherKey.takeIf { it != "已保存" }
                val sKey = searchKey.takeIf { it != "已保存" }
                settings.save(wKey, weatherHost, sKey, searchEndpoint, homeCity)
                settings.setEnabled(enabled)
                val cfg = settings.load()
                weatherKey = if (cfg.weatherKey.isBlank()) "" else "已保存"
                searchKey = if (cfg.searchKey.isBlank()) "" else "已保存"
                hint = when {
                    !cfg.anyEnabled -> "已保存，但还没有可用的 key"
                    cfg.weatherEnabled && cfg.searchEnabled -> "已保存：天气 + 搜索都可用"
                    cfg.weatherEnabled -> "已保存：只有天气可用"
                    else -> "已保存：只有搜索可用"
                }
            }
        }) { Text("保存外部接口") }
        Spacer(Modifier.width(10.dp))
        LiquidOutlinedButton(
            enabled = !testing,
            onClick = {
                scope.launch {
                    // 先落盘，保证测的是屏幕上的值
                    val wKey = weatherKey.takeIf { it != "已保存" }
                    val sKey = searchKey.takeIf { it != "已保存" }
                    settings.save(wKey, weatherHost, sKey, searchEndpoint, homeCity)
                    val cfg = settings.load()
                    weatherKey = if (cfg.weatherKey.isBlank()) "" else "已保存"
                    searchKey = if (cfg.searchKey.isBlank()) "" else "已保存"
                    testing = true
                    val lines = mutableListOf<String>()
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        if (cfg.weatherEnabled) {
                            val city = cfg.homeCity.ifBlank { "北京" }
                            val r = com.infoagent.enrich.QWeatherClient().factsDetailed(
                                cfg,
                                com.infoagent.enrich.PlaceQuery(city, java.time.LocalDate.now().toString()),
                            )
                            lines += if (r.lines.isNotEmpty()) {
                                "天气：OK（${r.lines.first().take(40)}）"
                            } else {
                                "天气：${r.error ?: "失败"}"
                            }
                        } else if (weatherHost.isNotBlank()) {
                            lines += "天气：未填写 Key"
                        }
                        if (cfg.searchEnabled) {
                            val r = com.infoagent.enrich.SearchClient().searchDetailed(cfg, "杭州 天气")
                            lines += if (!r.line.isNullOrBlank()) {
                                "搜索：OK（${r.line.take(40)}）"
                            } else {
                                "搜索：${r.error ?: "失败"}"
                            }
                        }
                    }
                    hint = lines.joinToString("\n").ifBlank { "没有可测试的 Key" }
                    testing = false
                }
            },
        ) { Text(if (testing) "测试中…" else "测试连接") }
        Spacer(Modifier.width(10.dp))
        Text(
            if (enabled) "开启时会消耗你自己的接口额度" else "关闭状态不产生任何外部请求",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    hint?.let {
        Text(
            it,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}




