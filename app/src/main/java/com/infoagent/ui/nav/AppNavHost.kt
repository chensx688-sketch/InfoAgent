package com.infoagent.ui.nav

import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.infoagent.ui.agent.AgentScreen
import com.infoagent.ui.agent.SettingsScreen
import com.infoagent.ui.design.DockItem
import com.infoagent.ui.design.DockHeight
import com.infoagent.ui.design.FloatingGlassDock
import com.infoagent.ui.design.FrostedBackground
import com.infoagent.ui.memos.MemosScreen
import com.infoagent.ui.messages.MessagesScreen

private val tabs = listOf(
    DockItem("messages", "消息", Icons.Outlined.ChatBubbleOutline),
    DockItem("memos", "备忘", Icons.Outlined.EditNote),
    DockItem("agent", "Agent", Icons.Outlined.AutoAwesome),
)

/** 通知/外部跳转带入的深链；token 变化用于在已打开时也触发一次导航 */
data class DeepLink(val sliceId: Long, val date: String?, val token: Long = System.nanoTime())

/**
 * 页面骨架：**极简顶栏 + 悬浮玻璃坞**。
 *
 * 设计判断：
 * - 顶栏只保留"当前在哪"和"设置"，文字用小字重（Medium）+ 收紧字距，
 *   不再用 CenterAligned 的大标题压在上面（大标题 + 玻璃卡片会让首屏没地方呼吸）；
 * - 底部不再贴边放 `NavigationBar`，换成漂浮的玻璃坞；内容区按坞高度留白，
 *   列表最后一项不会钻到玻璃下面；
 * - 顶栏下面留一条 24dp 的透明渐变，滚动的列表会柔和地"没入"顶部，而不是被硬切一刀。
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun AppNavHost(
    startRoute: String = "messages",
    deepLink: DeepLink? = null,
) {
    val settingsVm: com.infoagent.ui.agent.SettingsViewModel = androidx.lifecycle.viewmodel.compose.viewModel()
    val nav = rememberNavController()
    val backStack by nav.currentBackStackEntryAsState()
    val route = backStack?.destination?.route.orEmpty()
    val isSettings = route.startsWith("settings")

    val lastStart = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(startRoute) }
    LaunchedEffect(startRoute) {
        if (startRoute != lastStart.value && !startRoute.startsWith("agent")) {
            nav.navigate(startRoute) { launchSingleTop = true }
        }
        lastStart.value = startRoute
    }

    LaunchedEffect(deepLink?.token) {
        val d = deepLink ?: return@LaunchedEffect
        nav.navigate("agent?sliceId=${d.sliceId}&date=${d.date.orEmpty()}") {
            popUpTo(nav.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
        }
    }

    FrostedBackground {
        Scaffold(
            containerColor = Color.Transparent,
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = Color.Transparent,
                        scrolledContainerColor = Color.Transparent,
                    ),
                    title = {
                        Text(
                            titleOf(route),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Medium,
                        )
                    },
                    navigationIcon = {
                        if (isSettings) {
                            IconButton(onClick = { nav.popBackStack() }) {
                                Icon(Icons.Outlined.ArrowBack, contentDescription = "返回")
                            }
                        }
                    },
                    actions = {
                        if (!isSettings) {
                            IconButton(onClick = { nav.navigate("settings") }) {
                                Icon(
                                    Icons.Outlined.Settings,
                                    contentDescription = "设置",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    },
                )
            },
            bottomBar = {
                if (!isSettings) {
                    FloatingGlassDock(
                        items = tabs,
                        currentRoute = route,
                        onSelect = { tab ->
                            nav.navigate(tab.route) {
                                popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                        },
                    )
                }
            },
        ) { padding ->
            Box(Modifier.fillMaxSize().padding(padding)) {
                NavHost(navController = nav, startDestination = startRoute) {
                    composable("messages") { MessagesScreen() }
                    composable("memos") { MemosScreen() }
                    composable("agent") {
                        AgentScreen(onOpenSettings = { nav.navigate("settings") })
                    }
                    composable(
                        "agent?sliceId={sliceId}&date={date}",
                        arguments = listOf(
                            navArgument("sliceId") { type = NavType.LongType; defaultValue = 0L },
                            navArgument("date") { type = NavType.StringType; defaultValue = "" },
                        ),
                    ) { entry ->
                        val id = entry.arguments?.getLong("sliceId")?.takeIf { it > 0 }
                        AgentScreen(
                            initialSliceId = id,
                            initialDate = entry.arguments?.getString("date")?.takeIf { it.isNotBlank() },
                            onOpenSettings = { nav.navigate("settings") },
                        )
                    }
                    composable("settings") {
                        com.infoagent.ui.agent.SettingsHomeScreen(
                            onOpen = { section -> nav.navigate("settings/$section") },
                            vm = settingsVm,
                        )
                    }
                    composable("settings/{section}") { entry ->
                        SettingsScreen(section = entry.arguments?.getString("section"), vm = settingsVm)
                    }
                }
            }
        }
    }
}

private fun titleOf(route: String): String = when {
    route.startsWith("messages") -> "消息"
    route.startsWith("memos") -> "备忘"
    route.startsWith("agent") -> "Agent"
    route == "settings" -> "设置"
    route.startsWith("settings/") -> when (route.removePrefix("settings/")) {
        "model" -> "模型与接口"
        "capture" -> "采集"
        "brief" -> "简报"
        "cloud" -> "云端更新"
        "data" -> "数据"
        "about" -> "关于"
        else -> "设置"
    }
    else -> "InfoAgent"
}