package com.infoagent.ui.agent

import androidx.compose.animation.AnimatedVisibility
import com.infoagent.ui.design.liquidFinish
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.material3.TextButton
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

/** Agent 页（FR-07/08）：简报 / 记忆 / 设置 */
@OptIn(ExperimentalMaterial3Api::class)
/** 设置独立成页，抽屉直达；AgentTabs 仅保留给后续深链使用 */
object AgentTabs {
    val request = kotlinx.coroutines.flow.MutableStateFlow<Int?>(null)
}

@Composable
fun AgentScreen(
    onOpenSettings: () -> Unit = {},
    initialSliceId: Long? = null,
    initialDate: String? = null,
    vm: AgentViewModel = viewModel(),
) {
    val facts by vm.facts.collectAsState()
    val memoryMessage by vm.memoryMessage.collectAsState()

    var tab by rememberSaveable { mutableIntStateOf(0) }
    var pendingSlice by remember { mutableStateOf<Long?>(null) }
    // B3：路由参数深链；已在前台时参数变化也会再次触发
    LaunchedEffect(initialSliceId, initialDate) {
        val id = initialSliceId ?: return@LaunchedEffect
        tab = 0
        initialDate?.let { vm.setDate(it) }
        pendingSlice = id
    }
    val refFocus by vm.refFocus.collectAsState()
    val tabRequest by AgentTabs.request.collectAsState()
    androidx.compose.runtime.LaunchedEffect(tabRequest) {
        tabRequest?.let {
            tab = it
            AgentTabs.request.value = null
        }
    }

    // 要点 → 原话：整页接管，返回即回简报（不弹窗，避免打断阅读）
    refFocus?.let { focus ->
        RefFocusScreen(focus = focus, onClose = vm::closeRefs)
        return
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)
                .clip(com.infoagent.ui.design.Radius.pill)
                .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.07f))
                .padding(4.dp).selectableGroup(),
        ) {
            listOf("每日简报", "长期记忆").forEachIndexed { i, label ->
                val active = tab == i
                val source = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
                val tint by androidx.compose.animation.animateColorAsState(
                    if (active) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f) else Color.Transparent,
                    label = "segmentTint",
                )
                Box(
                    Modifier.weight(1f).clip(com.infoagent.ui.design.Radius.pill)
                        .liquidFinish(source, tint)
                        .selectable(active, interactionSource = source, indication = null, role = androidx.compose.ui.semantics.Role.Tab, onClick = { tab = i })
                        .heightIn(min = 44.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(label, style = MaterialTheme.typography.labelLarge,
                        color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal)
                }
            }
        }
        androidx.compose.animation.AnimatedContent(targetState = tab, label = "briefMemory") { selected ->
        when (selected) {
            0 -> TimelineTab(
                vm = vm,
                initialSliceId = pendingSlice,
                onOpenRefs = vm::openRefs,
                onOpenSettings = onOpenSettings,
            )
            1 -> MemoryTab(
                facts = facts,
                message = memoryMessage,
                onDismiss = vm::dismissFact,
                onEdit = vm::editFact,
                onRemember = vm::rememberPreference,
                onClearMessage = vm::clearMemoryMessage,
            )
        }
        }
    }
}

/** 设置独立成页（从抽屉直接进入），不再挂在 Agent 的第三个 Tab 下 */


