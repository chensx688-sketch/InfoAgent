package com.infoagent.ui.agent

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.infoagent.data.settings.ModelTask
import com.infoagent.data.settings.ModelPreset
import com.infoagent.ui.design.LiquidTextButton

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ModelPresetControls(vm: SettingsViewModel, busy: Boolean, configured: Boolean) {
    val presets by vm.modelPresets.collectAsState()
    var target by remember { mutableStateOf<ModelPreset?>(null) }
    val selections by vm.taskModelSelections.collectAsState()
    var editingTask by remember { mutableStateOf<ModelTask?>(null) }
    data class TaskChoice(val task: ModelTask, val preset: ModelPreset?)
    var taskTarget by remember { mutableStateOf<TaskChoice?>(null) }
    val touch = Modifier.sizeIn(minHeight = 48.dp, minWidth = 48.dp)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("模型配置", style = MaterialTheme.typography.titleMedium)
        Text("可保留多组配置。各任务默认使用当前模型，也可单独指定；不会自动换线路。",
            style = MaterialTheme.typography.bodySmall)
        LiquidTextButton(modifier = touch, enabled = configured && !busy, onClick = vm::saveCurrentPreset) {
            Text("将当前已保存配置存为预设")
        }
        ModelTask.entries.forEach { task ->
            val chosen = selections[task]
            val summary = if (chosen == null) "用当前模型" else presets.firstOrNull { it.id == chosen }
                ?.let { "${it.model} · ${it.baseUrl}" } ?: "预设已移除，任务暂不会调用模型"
            Column {
                Text(task.title, style = MaterialTheme.typography.titleSmall)
                Text(summary, style = MaterialTheme.typography.bodySmall)
                LiquidTextButton(modifier = touch, enabled = !busy, onClick = { editingTask = task }) {
                    Text("选择${task.title}模型")
                }
            }
        }
        presets.forEach { preset ->
            Column {
                Text(if (preset.current) "正在用 · ${preset.model}" else preset.model,
                    style = MaterialTheme.typography.titleSmall)
                Text(preset.baseUrl, style = MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (!preset.current) {
                        LiquidTextButton(modifier = touch, enabled = !busy, onClick = { target = preset }) {
                            Text("使用这组")
                        }
                    }
                    LiquidTextButton(modifier = touch, enabled = !busy, onClick = { vm.forgetPreset(preset.id) }) {
                        Text("移除预设")
                    }
                }
            }
        }
    }
    editingTask?.let { task ->
        AlertDialog(
            onDismissRequest = { editingTask = null },
            title = { Text("选择${task.title}模型") },
            text = {
                Column(Modifier.heightIn(max = 340.dp).verticalScroll(rememberScrollState())) {
                    LiquidTextButton(modifier = touch, enabled = !busy, onClick = {
                        editingTask = null
                        taskTarget = TaskChoice(task, null)
                    }) { Text("用当前模型") }
                    presets.forEach { preset ->
                        LiquidTextButton(modifier = touch, enabled = !busy, onClick = {
                            editingTask = null
                            taskTarget = TaskChoice(task, preset)
                        }) { Text("${preset.model} · ${preset.baseUrl}") }
                    }
                }
            },
            confirmButton = { LiquidTextButton(modifier = touch, onClick = { editingTask = null }) { Text("取消") } },
        )
    }
    taskTarget?.let { choice ->
        val description = choice.preset?.let { "${it.model} · ${it.baseUrl}" } ?: "设置中当前保存的接口（随当前模型变动）"
        AlertDialog(
            onDismissRequest = { taskTarget = null },
            title = { Text("切换${choice.task.title}模型？") },
            text = { Text("之后开始的这类任务，只会把所需内容发送给：$description。本次切换不会发送内容或更改采集授权。") },
            confirmButton = {
                LiquidTextButton(modifier = touch, enabled = !busy, onClick = {
                    taskTarget = null
                    vm.selectTaskModel(choice.task, choice.preset?.id)
                }) { Text("确认切换") }
            },
            dismissButton = { LiquidTextButton(modifier = touch, onClick = { taskTarget = null }) { Text("取消") } },
        )
    }
    target?.let { preset ->
        AlertDialog(
            onDismissRequest = { target = null },
            title = { Text("切换到 ${preset.model}？") },
            text = { Text("${preset.baseUrl}\n\n之后开始、未指定单独模型的任务会使用这组配置；本次切换不会发送内容。未保存的编辑会放弃。") },
            confirmButton = {
                LiquidTextButton(modifier = touch, enabled = !busy, onClick = {
                    target = null
                    vm.selectPreset(preset.id)
                }) { Text("确认切换") }
            },
            dismissButton = { LiquidTextButton(modifier = touch, onClick = { target = null }) { Text("取消") } },
        )
    }
}
