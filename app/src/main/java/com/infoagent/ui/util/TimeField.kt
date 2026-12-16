package com.infoagent.ui.util

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/**
 * 时间选择（用户反馈：手打冒号太麻烦）。
 * 点击弹出系统 TimePickerDialog，不需要输入冒号；值统一为 "HH:mm"。
 */
@Composable
fun TimeField(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    roomyRow: Boolean = false,
) {
    val context = LocalContext.current
    val (hour, minute) = rememberTime(value)
    com.infoagent.ui.design.LiquidTextButton(
        contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
        onClick = {
            android.app.TimePickerDialog(
                context,
                { _, h, m -> onChange("%02d:%02d".format(h, m)) },
                hour,
                minute,
                true,
            ).show()
        },
        modifier = if (roomyRow) modifier.fillMaxWidth().heightIn(min = 52.dp) else modifier,
    ) {
        Row(
            (if (roomyRow) Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp)
            else Modifier.padding(horizontal = 12.dp, vertical = 12.dp)),
            horizontalArrangement = Arrangement.spacedBy(if (roomyRow) 6.dp else 0.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Outlined.Schedule,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(end = 8.dp),
            )
            if (roomyRow) {
                Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                Text(value.ifBlank { "未设置" }, style = MaterialTheme.typography.bodyLarge)
            } else Text(
                if (value.isBlank()) "$label：未设置" else "$label：$value",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

private fun rememberTime(value: String): Pair<Int, Int> {
    val parts = value.trim().split(':')
    val h = parts.getOrNull(0)?.toIntOrNull() ?: 9
    val m = parts.getOrNull(1)?.toIntOrNull() ?: 0
    return h.coerceIn(0, 23) to m.coerceIn(0, 59)
}