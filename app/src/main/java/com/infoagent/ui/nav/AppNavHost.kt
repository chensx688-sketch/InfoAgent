package com.infoagent.ui.nav

import androidx.activity.compose.BackHandler
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.infoagent.data.util.DayBoundary
import com.infoagent.ui.agent.AgentScreen
import com.infoagent.ui.agent.SettingsHomeScreen
import com.infoagent.ui.agent.SettingsScreen
import com.infoagent.ui.agent.SettingsViewModel
import com.infoagent.ui.design.DockBackdrop
import com.infoagent.ui.design.DockItem
import com.infoagent.ui.design.FloatingGlassDock
import com.infoagent.ui.design.FrostedBackground
import com.infoagent.ui.design.LiquidIconButton
import com.infoagent.ui.design.LocalDockInset
import com.infoagent.ui.design.Motion
import com.infoagent.ui.design.WorkspaceHeader
import com.infoagent.ui.design.recordBackdrop
import com.infoagent.ui.design.rememberReduceMotion
import com.infoagent.ui.memos.MemosScreen
import com.infoagent.ui.memos.MemoDetailScreen
import com.infoagent.ui.messages.MessagesScreen
import com.infoagent.ui.theme.ThemeMode
import com.infoagent.ui.today.TodayScreen
import kotlinx.coroutines.flow.first

private val tabs = listOf(
    DockItem("today", "今日", Icons.Outlined.Home),
    DockItem("messages", "消息", Icons.Outlined.ChatBubbleOutline),
    DockItem("agent", "简报", Icons.Outlined.AutoAwesome),
)

data class DeepLink(val sliceId: Long, val date: String?, val token: Long = System.nanoTime())

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppNavHost(startRoute: String = "today", deepLink: DeepLink? = null, request: Long = 0) {
    val settingsVm: SettingsViewModel = viewModel()
    val reduce = rememberReduceMotion()
    val context = LocalContext.current
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val nav = rememberNavController()
    val backStack by nav.currentBackStackEntryAsState()
    val route = backStack?.destination?.route ?: WORKSPACE
    val rootVisible = route == WORKSPACE
    val deckForeground by rememberUpdatedState(rootVisible)
    val deckReduce by rememberUpdatedState(reduce)
    val deckDark by rememberUpdatedState(dark)
    val isSettings = route.startsWith("settings")
    val deepBrief = route.startsWith("agent?")
    var selected by rememberSaveable { mutableIntStateOf(workspaceTabIndex(startRoute) ?: 0) }
    var preview by remember { mutableStateOf<Float?>(null) }
    val layer = rememberGraphicsLayer()
    val backdrop = remember(layer) { DockBackdrop(layer) }.takeIf {
        android.os.Build.VERSION.SDK_INT >= 31 && !isSettings
    }
    fun chooseRoot(index: Int) {
        selected = index
        if (!rootVisible) nav.popBackStack(WORKSPACE, inclusive = false)
    }
    fun settings() {
        nav.navigate("settings") { launchSingleTop = true }
    }
    fun toggleTheme() = ThemeMode.set(context, if (dark) ThemeMode.LIGHT else ThemeMode.DARK)

    BackHandler(rootVisible && selected != 0) { chooseRoot(0) }
    LaunchedEffect(rootVisible) { if (!rootVisible) preview = null }

    val handled = rememberSaveable { mutableLongStateOf(Long.MIN_VALUE) }
    LaunchedEffect(startRoute, request) {
        if (handled.longValue == request) return@LaunchedEffect
        if (deepLink != null || (startRoute == "today" && request == 0L)) {
            handled.longValue = request
            return@LaunchedEffect
        }
        // The Scaffold's nested NavHost may not have installed the graph when a notification
        // starts the activity. Wait for its real initial entry, not an arbitrary frame/delay.
        if (nav.currentBackStackEntry == null) nav.currentBackStackEntryFlow.first()
        handled.longValue = request
        workspaceTabIndex(startRoute)?.let {
            chooseRoot(it)
            return@LaunchedEffect
        }
        if (startRoute == "settings/cloud") {
            nav.navigate("settings") {
                popUpTo(WORKSPACE) { inclusive = false }
                launchSingleTop = true
            }
            nav.navigate("settings/cloud") { launchSingleTop = true }
        } else if (startRoute == "memos" || startRoute == "settings" || startRoute.startsWith("memo/details/")) {
            if (startRoute == "memos" || startRoute.startsWith("memo/details/")) selected = 0
            nav.navigate(startRoute) {
                popUpTo(WORKSPACE) { inclusive = false }
                launchSingleTop = true
            }
        }
    }
    LaunchedEffect(deepLink?.token) {
        val link = deepLink ?: return@LaunchedEffect
        if (nav.currentBackStackEntry == null) nav.currentBackStackEntryFlow.first()
        val date = link.date?.takeIf(DayBoundary::isValid).orEmpty()
        selected = 0
        nav.navigate("agent?sliceId=" + link.sliceId + "&date=" + date) {
            popUpTo(WORKSPACE) { inclusive = false }
            launchSingleTop = true
        }
    }

    Scaffold(
        contentColor = MaterialTheme.colorScheme.onSurface,
        containerColor = Color.Transparent,
        topBar = {
            if (!rootVisible && !isSettings) {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
                    title = {
                        Text(
                            secondaryTitle(route, backStack?.arguments?.getString("section")),
                            Modifier.semantics { heading() },
                        )
                    },
                    navigationIcon = {
                        LiquidIconButton(onClick = { nav.popBackStack() }) {
                            Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                        }
                    },
                    actions = { if (!isSettings) GlobalActions(dark, ::toggleTheme, ::settings) },
                )
            }
        },
        bottomBar = {
            if (!isSettings) {
                val activeTab = if (route == "memos" || route.startsWith("memo/details/")) 0 else if (deepBrief) 2 else selected
                FloatingGlassDock(
                    items = tabs,
                    currentRoute = tabs[activeTab].route,
                    backdrop = backdrop,
                    onSelect = { choice -> workspaceTabIndex(choice.route)?.let(::chooseRoot) },
                    onTabPreview = { event -> if (rootVisible) preview = event?.lensPosition },
                )
            }
        },
    ) { padding ->
        val bottom = padding.calculateBottomPadding()
        // Sample the actual scene, not only the NavHost. The full-screen ambient background
        // belongs in the same registered display list as cards, text and page transitions.
        Box(Modifier.fillMaxSize().recordBackdrop(if (isSettings) null else backdrop)) {
            FrostedBackground {
                CompositionLocalProvider(LocalDockInset provides if (isSettings) 0.dp else bottom) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                        Box(Modifier.widthIn(max = 760.dp).fillMaxSize()
                            .padding(top = padding.calculateTopPadding(), bottom = if (isSettings) bottom else 0.dp)) {
                            NavHost(
                                navController = nav, startDestination = WORKSPACE,
                                enterTransition = {
                                    if (reduce) EnterTransition.None else
                                        slideInHorizontally(Motion.pagePushOffset) { it / 8 } + fadeIn(Motion.pagePush)
                                },
                                exitTransition = {
                                    if (reduce) ExitTransition.None else
                                        slideOutHorizontally(Motion.pagePushOffset) { -it / 16 } + fadeOut(Motion.pagePush)
                                },
                                popEnterTransition = {
                                    if (reduce) EnterTransition.None else
                                        slideInHorizontally(Motion.pagePushOffset) { -it / 16 } + fadeIn(Motion.pagePush)
                                },
                                popExitTransition = {
                                    if (reduce) ExitTransition.None else
                                        slideOutHorizontally(Motion.pagePushOffset) { it / 8 } + fadeOut(Motion.pagePush)
                                },
                            ) {
                                composable(WORKSPACE) {
                                    WorkspaceDeck(selected, preview, deckReduce, deckForeground) { index ->
                                        Column(Modifier.fillMaxSize()) {
                                            if (index != 1) WorkspaceHeader(
                                                title = tabs[index].label,
                                                modifier = Modifier.padding(start = 20.dp, end = 16.dp, top = 10.dp, bottom = 7.dp),
                                            ) { GlobalActions(deckDark, ::toggleTheme, ::settings) }
                                            Box(Modifier.weight(1f)) {
                                                when (index) {
                                                    0 -> TodayScreen(
                                                        onCapture = { nav.navigate("settings/capture") { launchSingleTop = true } },
                                                        onOpenMemo = { id ->
                                                            nav.navigate(memoNotificationRoute("item", id)) { launchSingleTop = true }
                                                        },
                                                    )
                                                    1 -> MessagesScreen(onOpenAiMemos = {
                                                        nav.navigate("memos") { launchSingleTop = true }
                                                    }, headerActions = { GlobalActions(deckDark, ::toggleTheme, ::settings) })
                                                    else -> AgentScreen(onOpenSettings = { nav.navigate("settings/model") })
                                                }
                                            }
                                        }
                                    }
                                }
                                composable("memos") { MemosScreen() }
                                composable("memo/details/{target}/{localId}", arguments = listOf(
                                    navArgument("target") { type = NavType.StringType },
                                    navArgument("localId") { type = NavType.LongType },
                                )) { entry ->
                                    MemoDetailScreen(
                                        target = entry.arguments?.getString("target").orEmpty(),
                                        id = entry.arguments?.getLong("localId") ?: 0,
                                        onMemos = {
                                            nav.navigate("memos") {
                                                popUpTo(WORKSPACE) { inclusive = false }
                                                launchSingleTop = true
                                            }
                                        },
                                    )
                                }
                                composable(
                                    "agent?sliceId={sliceId}&date={date}",
                                    arguments = listOf(
                                        navArgument("sliceId") { type = NavType.LongType; defaultValue = 0L },
                                        navArgument("date") { type = NavType.StringType; defaultValue = "" },
                                    ),
                                ) { entry ->
                                    AgentScreen(
                                        initialSliceId = entry.arguments?.getLong("sliceId")?.takeIf { it > 0 },
                                        initialDate = entry.arguments?.getString("date")?.takeIf(String::isNotBlank),
                                        onOpenSettings = { nav.navigate("settings/model") },
                                    )
                                }
                                composable("settings") {
                                    SettingsHomeScreen(
                                        onOpen = { section -> nav.navigate("settings/" + section) },
                                        vm = settingsVm,
                                        onBack = { nav.popBackStack() },
                                    )
                                }
                                composable("settings/{section}") { entry ->
                                    SettingsScreen(
                                        section = entry.arguments?.getString("section"),
                                        vm = settingsVm,
                                        onOpenSection = { path -> nav.navigate("settings/$path") { launchSingleTop = true } },
                                        onBack = { nav.popBackStack() },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GlobalActions(dark: Boolean, onTheme: () -> Unit, onSettings: () -> Unit) {
    LiquidIconButton(onClick = onTheme) {
        Icon(
            if (dark) Icons.Outlined.LightMode else Icons.Outlined.DarkMode,
            contentDescription = if (dark) "切换到浅色" else "切换到深色",
            modifier = Modifier.size(22.dp),
        )
    }
    LiquidIconButton(onClick = onSettings) {
        Icon(Icons.Outlined.Settings, contentDescription = "设置", modifier = Modifier.size(22.dp))
    }
}

private fun secondaryTitle(route: String, section: String?): String = when {
    route == "memos" -> "全部备忘"
    route.startsWith("memo/details/") -> "待办详情"
    route.startsWith("agent?") -> "简报"
    route.startsWith("settings/") -> when (section) {
        "model" -> "模型与接口"
        "enrich" -> "按需联网搜索"
        "capture" -> "消息采集"
        "permissions" -> "通知与提醒"
        "brief" -> "定时简报"
        "cloud" -> "云端更新"
        "data" -> "数据"
        "about" -> "关于"
        else -> "设置"
    }
    else -> "设置"
}
