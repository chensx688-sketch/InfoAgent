package com.infoagent.ui.memos

import android.app.DatePickerDialog
import android.content.Context
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import com.infoagent.data.util.DayBoundary
import com.infoagent.ui.design.LiquidTextButton
import androidx.compose.material3.Text
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.ZoneId

internal val LocalMemoCalendar = compositionLocalOf<(Context, LocalDate, (LocalDate) -> Unit) -> Unit> {
    { context, selected, onDate ->
        val earliest = LocalDate.parse(DayBoundary.today())
        val start = maxOf(selected, earliest)
        DatePickerDialog(context, { _, year, month, day -> onDate(LocalDate.of(year, month + 1, day)) },
            start.year, start.monthValue - 1, start.dayOfMonth).apply {
            datePicker.minDate = earliest.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        }.show()
    }
}

@Composable
internal fun PlannedTempMemoDialog(
    title: String,
    onDismiss: () -> Unit,
    onSave: suspend (text: String, date: String, deadline: String, lead: Int) -> String?,
) {
    var day by rememberSaveable { mutableStateOf(DayBoundary.today()) }
    var lead by rememberSaveable { mutableStateOf(-1) }
    var busy by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<String?>(null) }
    val calendar = LocalMemoCalendar.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val cancel = { if (!busy) onDismiss() }
    LocalMemoEditorHost.current(cancel) {
        MemoEditorForm(
            title, "", "", onDismiss = cancel, busy = busy, feedback = feedback,
            reminderControl = { MemoReminderChoice(lead, !busy) { lead = it } },
            dateControl = {
                LiquidTextButton(enabled = !busy, onClick = {
                    calendar(context, LocalDate.parse(day)) { day = it.toString() }
                }) { Text("待办日期：$day") }
            },
            onConfirm = { text, time ->
                if (!busy) {
                    busy = true
                    feedback = null
                    scope.launch {
                        try {
                            feedback = onSave(text, day, time, lead)
                            if (feedback == null) onDismiss()
                        } finally {
                            busy = false
                        }
                    }
                }
            },
        )
    }
}

@Composable
internal fun MemoReminderChoice(lead: Int, enabled: Boolean, select: (Int) -> Unit) {
    val current = when (lead) {
        0 -> "截止时提醒"
        15 -> "提前 15 分钟"
        else -> "不提醒"
    }
    var expanded by remember { mutableStateOf(false) }
    androidx.compose.foundation.layout.Box {
        LiquidTextButton(enabled = enabled, onClick = { expanded = true }) {
            Text("提醒：$current")
        }
        androidx.compose.material3.DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            for ((choice, label) in listOf(-1 to "不提醒", 0 to "截止时提醒", 15 to "提前 15 分钟")) {
                androidx.compose.material3.DropdownMenuItem(text = { Text(label) }, onClick = {
                    select(choice)
                    expanded = false
                })
            }
        }
    }
}
