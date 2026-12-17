package com.infoagent.ui.agent

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.infoagent.enrich.EnrichSettings
import com.infoagent.enrich.SearchClient
import com.infoagent.enrich.SearchResult
import com.infoagent.ui.design.LiquidButton
import com.infoagent.ui.design.LiquidTextButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun BriefSearchScreen(onOpenConfiguration: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val settings = remember(context) { EnrichSettings(context) }
    var ready by remember(settings) { mutableStateOf<Boolean?>(null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(settings, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            ready = try {
                withContext(Dispatchers.IO) { settings.load().searchEnabled }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
        }
    }
    BriefSearchForm(ready, onOpenConfiguration) { query ->
        // Load the current bound credentials only after the explicit user action.
        val config = withContext(Dispatchers.IO) { settings.load() }
        if (!config.searchEnabled) {
            ready = false
            SearchResult(error = "搜索尚未配置，请先打开搜索设置。")
        } else withContext(Dispatchers.IO) { SearchClient().searchDetailed(config, query) }
    }
}

@Composable
internal fun BriefSearchForm(
    ready: Boolean?,
    onOpenConfiguration: () -> Unit,
    submit: suspend (String) -> SearchResult,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val dockInset = com.infoagent.ui.design.LocalDockInset.current
    Column(
        Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = dockInset + 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("只会发送你手动输入的关键词，不会发送聊天或简报。", style = MaterialTheme.typography.bodyMedium)
        OutlinedTextField(
            value = query, onValueChange = { query = it.take(160); status = null },
            label = { Text("搜索关键词") }, modifier = Modifier.fillMaxWidth().testTag("brief-search-query"), singleLine = true,
            enabled = !busy, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        )
        when (ready) {
            null -> Text("正在检查搜索配置…", style = MaterialTheme.typography.bodySmall)
            false -> {
                Text("先配置搜索接口。返回后草稿还在，不会自动提交。", style = MaterialTheme.typography.bodySmall)
                LiquidTextButton(onClick = onOpenConfiguration) { Text("打开搜索设置") }
            }
            true -> LiquidButton(enabled = !busy && query.isNotBlank(), onClick = {
                if (!busy && query.isNotBlank()) {
                    val requested = query.trim()
                    focus.clearFocus()
                    busy = true
                    status = null
                    scope.launch {
                        try {
                            val result = submit(requested)
                            status = result.line ?: result.error ?: "没有查到结果"
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            status = "搜索失败，请稍后重试。"
                        } finally {
                            busy = false
                        }
                    }
                }
            }) { Text(if (busy) "正在搜索…" else "联网搜索") }
        }
        status?.let { Text(it, style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
    }
}
