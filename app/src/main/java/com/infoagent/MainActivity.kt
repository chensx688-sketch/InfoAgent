package com.infoagent

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.infoagent.ui.theme.InfoAgentTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    /** B3：路由参数深链；onNewIntent 时更新，NavHost 观察到就导航 */
    private val deepLinkState = androidx.compose.runtime.mutableStateOf<com.infoagent.ui.nav.DeepLink?>(null)
    private val startRouteState = androidx.compose.runtime.mutableStateOf("messages")

    private fun routeOf(intent: Intent?): String = when (intent?.getStringExtra("open")) {
        // 带 slice 的简报通知先落在消息页，再压入 Agent，返回一次即回一级
        "agent" -> if (intent?.getLongExtra("entity_id", 0L)?.let { it > 0 } == true) "messages" else "agent"
        "memo" -> "memos"
        "settings" -> "settings"
        else -> "messages"
    }

    private fun deepLinkOf(intent: Intent?): com.infoagent.ui.nav.DeepLink? {
        if (intent?.getStringExtra("open") != "agent") return null
        val sliceId = intent.getLongExtra("entity_id", 0L)
        if (sliceId <= 0) return null
        return com.infoagent.ui.nav.DeepLink(
            sliceId = sliceId,
            date = intent.getStringExtra("biz_date"),
            token = System.nanoTime(),
        )
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        startRouteState.value = routeOf(intent)
        deepLinkState.value = deepLinkOf(intent)
    }

    override fun onResume() {
        super.onResume()
        // A9：回前台通知备忘页重算日期（跨 0 点场景）
        com.infoagent.data.util.DayTicker.bump()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        com.infoagent.ui.theme.ThemeMode.init(this)
        val initialDark = when (com.infoagent.ui.theme.ThemeMode.mode.value) {
            com.infoagent.ui.theme.ThemeMode.LIGHT -> false
            com.infoagent.ui.theme.ThemeMode.DARK -> true
            else -> (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES
        }
        // 冷启动窗口背景跟随应用主题，避免深色模式先闪一帧白屏
        window.setBackgroundDrawable(
            android.graphics.drawable.ColorDrawable(if (initialDark) 0xFF05070B.toInt() else 0xFFF7F8FB.toInt()),
        )
        enableEdgeToEdge(
            statusBarStyle = if (initialDark) {
                androidx.activity.SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
            } else {
                androidx.activity.SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
            },
            navigationBarStyle = if (initialDark) {
                androidx.activity.SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
            } else {
                androidx.activity.SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
            },
        )
        startRouteState.value = routeOf(intent)
        deepLinkState.value = deepLinkOf(intent)
        // 联调入口（仅 DEBUG）：发一条带岛装饰的通知，验证不会出现第二条
        if (com.infoagent.BuildConfig.DEBUG && intent?.getBooleanExtra("island_test", false) == true) {
            lifecycleScope.launch(Dispatchers.IO) {
                val db = com.infoagent.data.db.InfoAgentDatabase.get(applicationContext)
                val factory = com.infoagent.island.NotificationFactory(applicationContext, db.scheduleDao())
                val (id, builder) = factory.buildReminder(0L, "系统岛测试：由系统通知展示", "测试")
                com.infoagent.island.IslandRouter.decorate(
                    applicationContext,
                    builder,
                    com.infoagent.island.IslandPayload(
                        key = "island-test",
                        title = "☀ 信息小agent",
                        content = "系统岛测试：由系统通知展示",
                        progress = 40,
                        deepLink = com.infoagent.island.IslandIntents.openApp(applicationContext, "agent"),
                    ),
                )
                com.infoagent.island.NotificationPoster.notify(applicationContext, id, builder)
            }
        }
        setContent {
            val themeMode by com.infoagent.ui.theme.ThemeMode.mode.collectAsState()
            val dark = when (themeMode) {
                1 -> false
                2 -> true
                else -> androidx.compose.foundation.isSystemInDarkTheme()
            }
            androidx.compose.runtime.LaunchedEffect(dark) {
                val controller = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
                controller.isAppearanceLightStatusBars = !dark
                controller.isAppearanceLightNavigationBars = !dark
                window.setBackgroundDrawable(
                    android.graphics.drawable.ColorDrawable(if (dark) 0xFF05070B.toInt() else 0xFFF7F8FB.toInt()),
                )
            }
            androidx.compose.runtime.LaunchedEffect(dark) {
                val controller = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
                controller.isAppearanceLightStatusBars = !dark
                controller.isAppearanceLightNavigationBars = !dark
                window.setBackgroundDrawable(
                    android.graphics.drawable.ColorDrawable(if (dark) 0xFF05070B.toInt() else 0xFFF7F8FB.toInt()),
                )
            }
            InfoAgentTheme(darkTheme = dark) {
                val context = LocalContext.current
                val settings = androidx.compose.runtime.remember {
                    com.infoagent.data.settings.SettingsRepository(context)
                }
                var onboarded by androidx.compose.runtime.remember {
                    androidx.compose.runtime.mutableStateOf<Boolean?>(null)
                }
                LaunchedEffect(Unit) { onboarded = settings.onboarded() }
                when (onboarded) {
                    null -> Box(Modifier.fillMaxSize()) {}
                    false -> com.infoagent.ui.onboarding.OnboardingScreen(onDone = { onboarded = true })
                    else -> {
                        RequestNotificationPermission()
                        InfoAgentAppUi(initialRoute = startRouteState.value, deepLink = deepLinkState.value)
                    }
                }
            }
        }
    }
}

/** Android 13+ 通知权限：首屏请求一次 */
@Composable
private fun RequestNotificationPermission() {
    if (Build.VERSION.SDK_INT < 33) return
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) {
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
}

/** B1/B4：底部三 Tab + 顶栏齿轮；设置是二级路由，不再占主 Tab。 */
@Composable
fun InfoAgentAppUi(
    initialRoute: String = "messages",
    deepLink: com.infoagent.ui.nav.DeepLink? = null,
) {
    com.infoagent.ui.nav.AppNavHost(startRoute = initialRoute, deepLink = deepLink)
}






