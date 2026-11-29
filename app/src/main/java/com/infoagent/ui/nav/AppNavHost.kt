package com.infoagent.ui.nav

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.infoagent.ui.agent.AgentScreen
import com.infoagent.ui.agent.SettingsScreen
import com.infoagent.ui.design.FrostedBackground
import com.infoagent.ui.memos.MemosScreen
import com.infoagent.ui.messages.MessagesScreen

private data class Tab(val route: String, val label: String, val icon: ImageVector)

private val tabs = listOf(
    Tab("messages", "消息", Icons.Outlined.ChatBubbleOutline),
    Tab("memos", "备忘", Icons.Outlined.EditNote),
    Tab("agent", "Agent", Icons.Outlined.AutoAwesome),
)

/** 通知/外部跳转带入的深链；token 变化用于在已打开时也触发一次导航 */
data class DeepLink(val sliceId: Long, val date: String?, val token: Long = System.nanoTime())

@Composable
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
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
            containerColor = androidx.compose.ui.graphics.Color.Transparent,
            topBar = {
                androidx.compose.foundation.layout.Box {
                CenterAlignedTopAppBar(
                    colors = androidx.compose.material3.TopAppBarDefaults.centerAlignedTopAppBarColors(
                        containerColor = androidx.compose.ui.graphics.Color.Transparent,
                    ),
                    title = { Text(titleOf(route)) },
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
                                Icon(Icons.Outlined.Settings, contentDescription = "设置")
                            }
                        }
                    },
                )
                    androidx.compose.foundation.layout.Box(
                        Modifier.align(androidx.compose.ui.Alignment.BottomCenter)
                            .fillMaxWidth().height(12.dp)
                            .background(
                                androidx.compose.ui.graphics.Brush.verticalGradient(
                                    listOf(
                                        androidx.compose.ui.graphics.Color.Transparent,
                                        MaterialTheme.colorScheme.background,
                                    ),
                                ),
                            ),
                    )
                }
            },
            bottomBar = {
                if (!isSettings) {
                    androidx.compose.foundation.layout.Box {
                        NavigationBar(
                            containerColor = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.92f),
                        ) {
                            tabs.forEach { tab ->
                                NavigationBarItem(
                                    selected = route.startsWith(tab.route),
                                    onClick = {
                                        nav.navigate(tab.route) {
                                            popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                                            launchSingleTop = true
                                            restoreState = true
                                        }
                                    },
                                    icon = { Icon(tab.icon, contentDescription = null) },
                                    label = { Text(tab.label) },
                                )
                            }
                        }
                        androidx.compose.foundation.layout.Box(
                            Modifier.align(androidx.compose.ui.Alignment.TopCenter)
                                .fillMaxWidth().height(12.dp)
                                .background(
                                    androidx.compose.ui.graphics.Brush.verticalGradient(
                                        listOf(
                                            MaterialTheme.colorScheme.background,
                                            androidx.compose.ui.graphics.Color.Transparent,
                                        ),
                                    ),
                                ),
                        )
                    }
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








