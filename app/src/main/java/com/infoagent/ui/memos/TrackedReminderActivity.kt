package com.infoagent.ui.memos

import android.app.KeyguardManager
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.remind.ReminderScheduler
import com.infoagent.remind.TrackedTap
import com.infoagent.ui.design.LiquidButton
import com.infoagent.ui.design.LiquidTextButton
import com.infoagent.ui.theme.InfoAgentTheme
import com.infoagent.ui.theme.ThemeMode
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** A private detail for a claimed manual reminder. Opening never completes the task. */
internal class TrackedReminderActivity : ComponentActivity() {
    private var exact by mutableStateOf<TrackedTap?>(null)
    private fun resolve(intent: Intent?) {
        val guard = getSystemService(KeyguardManager::class.java)
        exact = if (guard == null || guard.isKeyguardLocked || guard.isDeviceLocked) null else TrackedTap.from(intent)
    }

    override fun onStart() { super.onStart(); resolve(intent) }
    override fun onResume() { super.onResume(); resolve(intent) }
    override fun onStop() { exact = null; super.onStop() }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); resolve(intent) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        ThemeMode.init(this)
        setContent {
            val mode by ThemeMode.mode.collectAsState()
            InfoAgentTheme(darkTheme = when (mode) {
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
                else -> isSystemInDarkTheme()
            }) {
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        LiquidTextButton(onClick = ::finish) { Text("返回") }
                        Text("到点待办", style = MaterialTheme.typography.titleLarge)
                        val tap = exact
                        if (tap == null) Text("这条提醒已失效或设备尚未解锁。")
                        else key(tap) {
                            val db = remember { InfoAgentDatabase.get(applicationContext) }
                            val flow = remember(tap) { db.scheduleDao().observeTrackedTap(tap.id, tap.token, tap.epoch, tap.revision) }
                            val state by reviewStateWhileStarted(flow)
                            val row = state?.getOrNull()
                            var busy by remember { mutableStateOf(false) }
                            var feedback by remember { mutableStateOf<String?>(null) }
                            val scope = rememberCoroutineScope()
                            when {
                                state == null -> Text("正在读取待办…")
                                state?.isFailure == true -> Text("暂时未能读取，请稍后再打开。")
                                row == null -> Text("这条提醒已失效。")
                                else -> {
                                    Text(row.title, style = MaterialTheme.typography.headlineSmall)
                                    Text("计划时间 · " + DateFormat.getDateTimeInstance().format(Date(row.fireAt)))
                                    LiquidButton(enabled = !busy, onClick = {
                                        if (!busy) {
                                            busy = true
                                            scope.launch {
                                                try {
                                                    feedback = if (ReminderScheduler.completeAttention(applicationContext, row, tap.token))
                                                        "已完成这条待办。" else "待办已变化，未作更改。"
                                                } catch (e: CancellationException) { throw e }
                                                catch (_: Exception) { feedback = "暂未完成，请重试。" }
                                                finally { busy = false }
                                            }
                                        }
                                    }) { Text("标为完成") }
                                }
                            }
                            feedback?.let { Text(it) }
                        }
                    }
                }
            }
        }
    }
}
