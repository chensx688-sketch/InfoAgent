package com.infoagent.ui.agent

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.compose.viewModel
import com.infoagent.ui.design.DockItem
import com.infoagent.ui.design.DockTabPreview
import com.infoagent.ui.design.FloatingGlassDock
import com.infoagent.ui.design.rememberReduceMotion
import com.infoagent.ui.nav.LocalWorkspacePaneActive
import com.infoagent.ui.nav.WorkspaceDeck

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

    val paneActive = LocalWorkspacePaneActive.current
    val reduceMotion = rememberReduceMotion()
    var preview by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(tab, paneActive) { preview = null }
    Column(Modifier.fillMaxSize()) {
        BriefMemorySwitch(selected = tab, onSelect = { tab = it },
            onPreview = { preview = it?.lensPosition })
        WorkspaceDeck(selected = tab, preview = preview, reduceMotion = reduceMotion,
            foreground = paneActive, modifier = Modifier.weight(1f), routes = briefSections) { selected ->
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

private val briefSections = listOf("brief", "memory")
private val briefItems = listOf(
    DockItem("brief", "简报", Icons.Outlined.AutoAwesome),
    DockItem("memory", "记忆", Icons.Outlined.Psychology),
)

@Composable
internal fun BriefMemorySwitch(
    selected: Int, onSelect: (Int) -> Unit, onPreview: (DockTabPreview?) -> Unit,
) {
    // This is an inline header. No overlapping content lies behind it; use the native
    // translucency fallback rather than sampling a parent layer that includes this switch.
    FloatingGlassDock(items = briefItems, currentRoute = briefSections[selected.coerceIn(0, briefSections.lastIndex)],
        onSelect = { onSelect(briefSections.indexOf(it.route)) }, onTabPreview = onPreview,
        compactSegment = true)
}
