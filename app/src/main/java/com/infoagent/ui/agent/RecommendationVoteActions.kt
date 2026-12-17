package com.infoagent.ui.agent

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.infoagent.data.repo.BriefVoteStore
import com.infoagent.ui.design.LiquidTextButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RecommendationVoteActions(
    receipt: String?,
    onVote: (suspend (Boolean) -> String)?,
) {
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var acknowledged by remember { mutableStateOf<String?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    val shown = acknowledged ?: receipt
    val choice = BriefVoteStore.choice(shown)
    fun submit(up: Boolean) {
        val action = onVote ?: return
        if (saving || choice == up) return
        saving = true
        failure = null
        scope.launch {
            try {
                val reply = action(up)
                if (BriefVoteStore.choice(reply) != null || BriefVoteStore.blocked(reply)) acknowledged = reply
                else failure = reply
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failure = "反馈未保存，可以重试"
            } finally {
                saving = false
            }
        }
    }
    if (onVote != null && !BriefVoteStore.blocked(shown)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            LiquidTextButton(enabled = !saving && choice != true,
                modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp), onClick = { submit(true) }) {
                Text(when (choice) { true -> "已选准"; false -> "改为准"; null -> "👍 准" })
            }
            LiquidTextButton(enabled = !saving && choice != false,
                modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp), onClick = { submit(false) }) {
                Text(when (choice) { false -> "已选不准"; true -> "改为不准"; null -> "👎 不准" })
            }
        }
    }
    val status = if (saving) "正在保存反馈…" else shown
    status?.let { Text(it, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodySmall) }
    failure?.let { Text(it, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
}
