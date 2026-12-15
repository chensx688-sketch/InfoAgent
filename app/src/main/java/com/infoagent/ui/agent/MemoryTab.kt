package com.infoagent.ui.agent

import com.infoagent.ui.design.LiquidTextButton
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
import androidx.compose.foundation.layout.PaddingValues
import com.infoagent.ui.design.LocalDockInset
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
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
internal fun MemoryTab(
    facts: List<MemoryFactEntity>,
    message: String?,
    onDismiss: (Long) -> Unit,
    onEdit: (Long, String) -> Unit,
    onRemember: (String) -> Unit,
    onClearMessage: () -> Unit,
) {
    var editing by remember { mutableStateOf<MemoryFactEntity?>(null) }
    var writing by remember { mutableStateOf(false) }
    if (writing) {
        var draft by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { writing = false },
            title = { Text("记住一条偏好") },
            text = {
                Column {
                    OutlinedTextField(value = draft, onValueChange = { draft = it.take(160) },
                        placeholder = { Text("例如，实训集合提前半小时提醒我带手簿") })
                    Text("最近 10 条主动记录的偏好会优先发给简报模型。提醒时间请在备忘中设置。",
                        style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                LiquidTextButton(enabled = draft.isNotBlank(), onClick = { onRemember(draft); writing = false }) { Text("记住") }
            },
            dismissButton = { LiquidTextButton(onClick = { writing = false }) { Text("取消") } },
        )
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            val count = facts.count { it.validTo == null && it.status != "DISMISSED" }
            Text("生效中 $count 条", modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
            LiquidTextButton(onClick = { writing = true }) { Text("添加偏好") }
        }
        message?.let {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.secondaryContainer,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
            ) {
                Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    LiquidTextButton(onClick = onClearMessage) { Text("知道了") }
                }
            }
        }
        if (facts.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(20.dp), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Outlined.Psychology, contentDescription = null, modifier = Modifier.size(40.dp))
                    Spacer(Modifier.height(8.dp))
                    Text("你希望简报记住什么？", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "可以主动添加偏好。自动记忆会从近期备忘和完成记录中提炼重复出现的习惯。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            return
        }
        LazyColumn(
            Modifier.fillMaxSize().padding(horizontal = 16.dp),
            contentPadding = PaddingValues(bottom = LocalDockInset.current + 12.dp),
        ) {
            items(facts, key = { it.id }) { fact ->
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                ) {
                    Column(Modifier.padding(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                if (fact.sourceRefs == "user") "你添加的偏好" else when (fact.category) {
                                    "HABIT" -> "习惯"
                                    "PREFERENCE" -> "偏好"
                                    "RELATION" -> "关系"
                                    else -> "规律"
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(fact.factText.orEmpty(), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        }
                        Spacer(Modifier.height(6.dp))
                        LinearProgressIndicator(
                            progress = { fact.confidence / 100f },
                            modifier = Modifier.fillMaxWidth().height(6.dp),
                        )
                        Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "置信 ${fact.confidence} · 证据 ${fact.evidenceCount} 次 · ${when { fact.validTo != null -> "已过期"; fact.status == "DISMISSED" -> "已停用"; else -> "生效中" }}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            if (fact.validTo == null && fact.status != "DISMISSED") {
                                LiquidTextButton(onClick = { editing = fact }) { Text("编辑") }
                                LiquidTextButton(onClick = { onDismiss(fact.id) }) { Text("停用") }
                            }
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
    editing?.let { fact ->
        var text by remember(fact.id) { mutableStateOf(fact.factText.orEmpty()) }
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text("编辑记忆") },
            text = {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("事实描述") },
                )
            },
            confirmButton = {
                LiquidTextButton(onClick = { onEdit(fact.id, text); editing = null }) { Text("保存") }
            },
            dismissButton = { LiquidTextButton(onClick = { editing = null }) { Text("取消") } },
        )
    }
}



