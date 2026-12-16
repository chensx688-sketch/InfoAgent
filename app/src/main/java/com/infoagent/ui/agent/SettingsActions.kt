package com.infoagent.ui.agent

import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.infoagent.ui.design.NestedActionGroup

/** Let settings actions keep their measured tap targets and wrap when this panel is narrow. */
@Composable
internal fun SettingsActions(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    NestedActionGroup(modifier, horizontalAlignment = Alignment.Start, content = content)
}
