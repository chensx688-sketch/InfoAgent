package com.infoagent.ui.memos

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.MemoArchiveEntity
import com.infoagent.ui.design.LiquidTextButton

/** Read-only archive; never queries mixed live memos or original conversations. */
@Composable
internal fun MemoHistoryDialog(onClose: () -> Unit) {
    val context = LocalContext.current
    val dao = remember(context) { InfoAgentDatabase.get(context.applicationContext).memoDao() }
    val dates by remember(dao) { dao.observeArchiveDates() }.collectAsState(initial = null)
    var date by rememberSaveable { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(date?.let { "归档 · $it" } ?: "备忘归档") },
        text = {
            val chosen = date
            if (chosen == null) {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
                    val loaded = dates
                    if (loaded == null) item { Text("正在读取归档…") }
                    else if (loaded.isEmpty()) item { Text("还没有备忘归档") }
                    else items(loaded, key = { it }) { day ->
                        LiquidTextButton(onClick = { date = day }) { Text(day) }
                    }
                }
            } else key(chosen) {
                val rows: List<MemoArchiveEntity>? by remember(dao, chosen) {
                    dao.observeArchive(chosen)
                }.collectAsState(initial = null)
                LazyColumn(
                    Modifier.fillMaxWidth().heightIn(max = 320.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    val loaded = rows
                    if (loaded == null) item { Text("正在读取这一天…") }
                    else if (loaded.isEmpty()) item { Text("这一天没有归档记录") }
                    else items(loaded, key = { it.id }) { row ->
                        Column {
                            Text(row.text)
                            Text(if (row.done != 0L) "已完成" else "未完成",
                                style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        },
        dismissButton = if (date == null) null else {
            { LiquidTextButton(onClick = { date = null }) { Text("返回日期") } }
        },
        confirmButton = { LiquidTextButton(onClick = onClose) { Text("关闭") } },
    )
}
