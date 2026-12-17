package com.infoagent.ui.design

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp

/** Keep nested actions out of locally cramped equal-width rows. Children wrap at their measured widths. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NestedActionGroup(
    modifier: Modifier = Modifier,
    horizontalAlignment: Alignment.Horizontal = Alignment.End,
    content: @Composable () -> Unit,
) {
    FlowRow(
        modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp, horizontalAlignment),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) { content() }
}

/** Native dialogs resize to the IME. When that leaves very little space, scroll the full form. */
@Composable
internal fun WorkspaceForm(
    title: String,
    actionLabel: String,
    canSubmit: Boolean,
    onCancel: () -> Unit,
    onSubmit: () -> Unit,
    modifier: Modifier = Modifier,
    busy: Boolean = false,
    body: @Composable ColumnScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(26.dp),
        color = colors.surfaceContainerLow,
    ) {
        BoxWithConstraints {
            val font = LocalDensity.current.fontScale.coerceIn(1f, 1.6f)
            val tinyViewport = maxHeight < 208.dp * font
            val formScroll = rememberScrollState()
            val bodyScroll = rememberScrollState()
            val frame = if (tinyViewport) Modifier.verticalScroll(formScroll) else Modifier
            Column(frame.padding(horizontal = 20.dp, vertical = 16.dp)) {
                Text(title, style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(12.dp))
                val bodyFrame = if (tinyViewport) Modifier else Modifier.weight(1f, fill = false).verticalScroll(bodyScroll)
                Column(bodyFrame, verticalArrangement = Arrangement.spacedBy(12.dp), content = body)
                Spacer(Modifier.height(14.dp))
                HorizontalDivider(color = colors.outlineVariant)
                Spacer(Modifier.height(10.dp))
                // Ordinarily the actions sit outside the draft scroller. With a very short
                // keyboard-resized window, an entire-form scroller keeps both draft and Save reachable.
                NestedActionGroup {
                    LiquidTextButton(enabled = !busy, onClick = onCancel) { Text("取消") }
                    LiquidButton(enabled = canSubmit && !busy, onClick = onSubmit) { Text(actionLabel) }
                }
            }
        }
    }
}

@Composable
internal fun WorkspaceDraftField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    placeholder: String,
    modifier: Modifier = Modifier,
    minLines: Int = 2,
    maxLines: Int = 5,
    enabled: Boolean = true,
) {
    OutlinedTextField(
        modifier = modifier.fillMaxWidth(),
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        placeholder = { Text(placeholder) },
        minLines = minLines,
        maxLines = maxLines,
        enabled = enabled,
        shape = RoundedCornerShape(16.dp),
        colors = workspaceDraftColors(),
    )
}

@Composable
private fun workspaceDraftColors(): TextFieldColors {
    val colors = MaterialTheme.colorScheme
    return OutlinedTextFieldDefaults.colors(
        focusedBorderColor = colors.primary,
        unfocusedBorderColor = colors.outlineVariant,
        focusedContainerColor = colors.surfaceContainer,
        unfocusedContainerColor = colors.surface,
    )
}
