package com.infoagent.ui.memos

import android.app.KeyguardManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.State
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.MemoItemEntity
import com.infoagent.data.repo.ExactAutoMemoReview
import com.infoagent.ui.design.AppCard
import com.infoagent.ui.design.LiquidTextButton
import com.infoagent.ui.theme.InfoAgentTheme
import com.infoagent.ui.theme.ThemeMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

/** App-private target only. No numeric row, title, conversation, or copy of the notification contents. */
internal class AiBatchReviewActivity : ComponentActivity() {
    private var ticket by mutableStateOf<String?>(null)
    private var inbox by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        ThemeMode.init(this)
        setContent {
            val theme by ThemeMode.mode.collectAsState()
            InfoAgentTheme(darkTheme = when (theme) {
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
                else -> isSystemInDarkTheme()
            }) {
                val exact = ticket
                val leaveBatch = inbox && exact != null
                fun back() {
                    if (leaveBatch) ticket = null else finish()
                }
                BackHandler(enabled = leaveBatch, onBack = ::back)
                Surface(Modifier.fillMaxSize()) {
                    val store = remember { ExactAutoMemoReview(InfoAgentDatabase.get(applicationContext)) }
                    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            LiquidTextButton(onClick = ::back) { Text("返回") }
                            Text(if (inbox && exact == null) "待核对的 AI 批次" else "核对新增备忘",
                                style = MaterialTheme.typography.titleLarge)
                        }
                        when {
                            exact != null -> key(exact) {
                                val review = remember(store, exact) { store.observe(exact) }
                                val state by reviewStateWhileStarted(review)
                                AiBatchReview(state) { row, title ->
                                    store.acknowledge(exact, row, title, System.currentTimeMillis())
                                }
                            }
                            inbox -> {
                                val list = remember(store) { store.observeInbox() }
                                val state by reviewStateWhileStarted(list)
                                AiBatchReviewInbox(state) { ticket = it }
                            }
                            else -> Text("本次待核对记录已失效。", Modifier.padding(20.dp))
                        }
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        resolve(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        resolve(intent, resetInbox = true)
    }

    private fun resolve(incoming: Intent?, resetInbox: Boolean = false) {
        val keyguard = getSystemService(KeyguardManager::class.java)
        if (keyguard == null || keyguard.isKeyguardLocked || keyguard.isDeviceLocked) {
            inbox = false
            ticket = null
            return
        }
        if (incoming?.action == OPEN_INBOX && incoming.data == null && incoming.extras == null) {
            if (!inbox || resetInbox) ticket = null
            inbox = true
        } else {
            inbox = false
            ticket = if (incoming?.action == Intent.ACTION_VIEW) canonicalTicket(incoming.data) else null
        }
    }

    companion object {
        private const val PREFIX = "infoagent://ai-review/"
        private const val OPEN_INBOX = "com.infoagent.action.OPEN_LOCAL_AI_REVIEW_INBOX"

        internal fun openInbox(context: Context) {
            val intent = Intent(context, AiBatchReviewActivity::class.java).setAction(OPEN_INBOX)
            if (context !is android.app.Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }

        internal fun canonicalTicket(data: Uri?): String? {
            val token = data?.lastPathSegment ?: return null
            return token.takeIf { ExactAutoMemoReview.validTicket(it) && data.toString() == PREFIX + it }
        }

        internal fun pendingOpen(context: Context, ticket: String): PendingIntent {
            require(ExactAutoMemoReview.validTicket(ticket))
            val intent = Intent(context, AiBatchReviewActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                data = Uri.parse(PREFIX + ticket)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            return PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE)
        }
    }
}

/** A hidden task must not keep either Room observer or an obsolete on-screen snapshot. */
internal suspend fun <T> Lifecycle.collectAiReviewWhileStarted(
    source: Flow<T>, render: (Result<T>?) -> Unit,
) {
    repeatOnLifecycle(Lifecycle.State.STARTED) {
        try {
            source.map { Result.success(it) }.catch {
                if (it is CancellationException) throw it
                emit(Result.failure(it))
            }.collect { render(it) }
            // Keep a handled error visible until this lifecycle actually stops.
            awaitCancellation()
        } finally {
            render(null)
        }
    }
}

@Composable
internal fun <T> reviewStateWhileStarted(source: Flow<T>): State<Result<T>?> {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // An old subscription can clear only its own state when the exact source changes.
    val state = remember(lifecycle, source) { mutableStateOf<Result<T>?>(null) }
    LaunchedEffect(lifecycle, source) {
        lifecycle.collectAiReviewWhileStarted(source) { state.value = it }
    }
    return state
}

@Composable
private fun AiBatchReviewInbox(
    state: Result<ExactAutoMemoReview.Inbox>?,
    onOpen: (String) -> Unit,
) {
    val listing = state?.getOrNull()
    val batches = listing?.batches.orEmpty()
    val format = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp)) {
        if (batches.isEmpty()) item {
            Text(when {
                state == null -> "正在读取待核对批次…"
                state.isFailure -> "暂时未能读取待核对批次。"
                else -> "近期没有待核对的 AI 批次。"
            })
        }
        items(batches, key = ExactAutoMemoReview.Batch::ticket) { batch ->
            AppCard(modifier = Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("${batch.reviewable} 条待核对", style = MaterialTheme.typography.titleMedium)
                        Text(format.format(Date(batch.committedAt)), style = MaterialTheme.typography.bodySmall)
                    }
                    LiquidTextButton(onClick = { onOpen(batch.ticket) }) { Text("核对这批") }
                }
            }
        }
        if (listing?.hasMore == true) {
            item { Text("这里只从最近 32 个有核对记录的批次中显示最多 12 批；更早的备忘仍在「全部备忘」。") }
        }
    }
}

@Composable
private fun AiBatchReview(
    state: Result<ExactAutoMemoReview.Page>?,
    save: suspend (MemoItemEntity, String) -> Boolean,
) {
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<String?>(null) }
    val page = state?.getOrNull()
    val rows = page?.rows.orEmpty()
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp)) {
        item {
            Text(when {
                state == null -> "正在读取本次新增备忘…"
                state.isFailure -> "暂时未能读取本次新增备忘。"
                rows.isEmpty() -> "本次没有仍需核对的新增备忘。"
                else -> "本次尚有 ${rows.size} 条待核对"
            })
        }
        if (page?.hasUnlistedItems == true) {
            item { Text("这一批较大，其余新增条目可在「全部备忘」查看。") }
        }
        feedback?.let { text -> item { Text(text) } }
        items(rows, key = MemoItemEntity::id) { row ->
            var title by remember(row) { mutableStateOf(row.text) }
            AppCard(modifier = Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(title, { if (it.length <= 200) title = it },
                        modifier = Modifier.fillMaxWidth(), label = { Text("备忘标题") },
                        singleLine = true, enabled = !saving)
                    LiquidTextButton(enabled = !saving && title.isNotBlank(), onClick = {
                        val edited = title
                        saving = true
                        scope.launch {
                            try {
                                feedback = if (save(row, edited)) "已记录核对" else "这条备忘已变化，本次没有保存。"
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                feedback = "暂未保存，请重试。"
                            } finally {
                                saving = false
                            }
                        }
                    }) { Text(if (title.trim() == row.text) "确认已核对" else "保存修改并确认") }
                }
            }
        }
    }
}
