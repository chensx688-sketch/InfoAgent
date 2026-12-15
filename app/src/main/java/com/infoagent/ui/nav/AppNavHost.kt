package com.infoagent.ui.nav

import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import com.infoagent.ui.design.Motion
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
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
import com.infoagent.ui.design.DockBackdrop
import com.infoagent.ui.design.recordBackdrop
import com.infoagent.ui.design.LocalDockInset
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.size
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import com.infoagent.ui.design.FloatingGlassDock
import com.infoagent.ui.design.FrostedBackground
import com.infoagent.ui.memos.MemosScreen
import com.infoagent.ui.messages.MessagesScreen

private val tabs = listOf(
    DockItem("messages", "消息", Icons.Outlined.ChatBubbleOutline),
    DockItem("memos", "备忘", Icons.Outlined.EditNote),
    DockItem("agent", "简报", Icons.Outlined.AutoAwesome),
)

/** 通知/外部跳转带入的深链；token 变化用于在已打开时也触发一次导航 */
data class DeepLink(val sliceId: Long, val date: String?, val token: Long = System.nanoTime())

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun AppNavHost(
    startRoute: String = "messages",
    deepLink: DeepLink? = null,
    request: Long = 0,
) {
    val settingsVm: com.infoagent.ui.agent.SettingsViewModel = androidx.lifecycle.viewmodel.compose.viewModel()
    // 系统关闭动画/省电/无障碍移除动画时，页面切换直接到位
    val reduceMotion = com.infoagent.ui.design.rememberReduceMotion()
    val nav = rememberNavController()
    val backStack by nav.currentBackStackEntryAsState()
    val route = backStack?.destination?.route.orEmpty()
    val isSettings = route.startsWith("settings")
    val layer = rememberGraphicsLayer()
    val backdrop = remember(layer) { DockBackdrop(layer) }.takeIf {
        android.os.Build.VERSION.SDK_INT >= 31 && !isSettings && !route.startsWith("agent")
    }

    val handled = androidx.compose.runtime.saveable.rememberSaveable(startRoute) {
        androidx.compose.runtime.mutableLongStateOf(-1L)
    }
    LaunchedEffect(startRoute, request) {
        if (handled.longValue == request) return@LaunchedEffect
        handled.longValue = request
        if (deepLink == null && (startRoute != "messages" || request > 0)) {
            nav.navigate(startRoute) {
                popUpTo("messages") { saveState = true }
                launchSingleTop = true
                restoreState = true
            }
        }
    }

    LaunchedEffect(deepLink?.token) {
        val d = deepLink ?: return@LaunchedEffect
        val date = d.date?.takeIf(com.infoagent.data.util.DayBoundary::isValid).orEmpty()
        nav.navigate("agent?sliceId=${d.sliceId}&date=$date") {
            popUpTo(nav.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
        }
    }

    FrostedBackground {
        Scaffold(
            contentColor = MaterialTheme.colorScheme.onSurface,
            containerColor = Color.Transparent,
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = Color.Transparent,
                        scrolledContainerColor = Color.Transparent,
                    ),
                    title = {
                        Text(
                            titleOf(route.ifBlank { startRoute }, backStack?.arguments?.getString("section")),
                            modifier = Modifier.semantics { heading() },
                            style = if (isSettings) MaterialTheme.typography.titleLarge else MaterialTheme.typography.displaySmall,
                            fontWeight = FontWeight.Bold,
                        )
                    },
                    navigationIcon = {
                        if (isSettings) {
                            IconButton(onClick = { nav.popBackStack() }) {
                                Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                            }
                        }
                    },
                    actions = {
                        if (!isSettings) {
                            com.infoagent.ui.design.GlassPill(
                                modifier = Modifier.padding(end = 12.dp).size(46.dp),
                                onClick = { nav.navigate("settings") { launchSingleTop = true } },
                            ) {
                                Icon(
                                    Icons.Outlined.Settings,
                                    contentDescription = "设置",
                                    modifier = Modifier.align(Alignment.Center).size(23.dp),
                                    tint = MaterialTheme.colorScheme.onSurface,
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
                        backdrop = backdrop,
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
            val underDock = !isSettings && !route.startsWith("agent")
            val bottom = padding.calculateBottomPadding()
            CompositionLocalProvider(LocalDockInset provides if (underDock) bottom else 0.dp) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                    Box(Modifier.widthIn(max = 760.dp).fillMaxSize()
                        .padding(top = padding.calculateTopPadding(), bottom = if (underDock) 0.dp else bottom)
                        .recordBackdrop(backdrop)) {
                        NavHost(
                            navController = nav,
                            startDestination = "messages",
                            // 顶层默认：Tab 是平级关系，只做纯淡入淡出。
                            // 页面级交叉淡入必须同长（160/160），否则旧页先消失会露出底层背景；
                            // 「退出快于进入」只适用于元素级动画。
                            // 不传这四个参数时 navigation-compose 会回落到 700ms 淡入淡出。
                            enterTransition = {
                                if (reduceMotion) fadeIn(Motion.snap()) else fadeIn(Motion.pageSwitch)
                            },
                            exitTransition = {
                                if (reduceMotion) fadeOut(Motion.snap()) else fadeOut(Motion.pageSwitch)
                            },
                            popEnterTransition = {
                                if (reduceMotion) fadeIn(Motion.snap()) else fadeIn(Motion.pageSwitch)
                            },
                            popExitTransition = {
                                if (reduceMotion) fadeOut(Motion.snap()) else fadeOut(Motion.pageSwitch)
                            },
                        ) {
                            composable("messages") { MessagesScreen() }
                            composable("memos") { MemosScreen() }
                            composable("agent") {
                                AgentScreen(onOpenSettings = { nav.navigate("settings/model") })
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
                                    onOpenSettings = { nav.navigate("settings/model") },
                                )
                            }
                            composable("settings") {
                                com.infoagent.ui.agent.SettingsHomeScreen(
                                    onOpen = { section -> nav.navigate("settings/$section") },
                                    vm = settingsVm,
                                )
                            }
                            composable(
                                "settings/{section}",
                                // 二级页是层级关系，必须有方向：推进去从右侧滑入，返回反向退场。
                                // 退出与进入同为 200ms，避免交叉期露底；reduce 时退化为纯淡入淡出。
                                enterTransition = {
                                    if (reduceMotion) {
                                        fadeIn(Motion.snap())
                                    } else {
                                        slideInHorizontally(Motion.pagePushOffset) { it / 8 } +
                                            fadeIn(Motion.pagePush)
                                    }
                                },
                                exitTransition = {
                                    if (reduceMotion) {
                                        fadeOut(Motion.snap())
                                    } else {
                                        slideOutHorizontally(Motion.pagePushOffset) { -it / 16 } +
                                            fadeOut(Motion.pagePush)
                                    }
                                },
                                popEnterTransition = {
                                    if (reduceMotion) {
                                        fadeIn(Motion.snap())
                                    } else {
                                        slideInHorizontally(Motion.pagePushOffset) { -it / 16 } +
                                            fadeIn(Motion.pagePush)
                                    }
                                },
                                popExitTransition = {
                                    if (reduceMotion) {
                                        fadeOut(Motion.snap())
                                    } else {
                                        slideOutHorizontally(Motion.pagePushOffset) { it / 8 } +
                                            fadeOut(Motion.pagePush)
                                    }
                                },
                            ) { entry ->
                                SettingsScreen(section = entry.arguments?.getString("section"), vm = settingsVm)
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun titleOf(route: String, section: String?): String = when {
    route.startsWith("messages") -> "消息"
    route.startsWith("memos") -> "备忘"
    route.startsWith("agent") -> "智能助理"
    route == "settings" -> "设置"
    route.startsWith("settings/") -> when (section) {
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


