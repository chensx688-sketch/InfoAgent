package com.infoagent.ui.memos

import android.app.Application
import androidx.room.withTransaction
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.MemoItemEntity
import com.infoagent.data.repo.MemoRepository
import com.infoagent.data.util.DayBoundary
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

class MemosViewModel(app: Application) : AndroidViewModel(app) {

    private val db = InfoAgentDatabase.get(app)
    private val repo = MemoRepository(db)

    private val _today = kotlinx.coroutines.flow.MutableStateFlow(DayBoundary.today())
    val today: String get() = _today.value

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val daily: Flow<List<MemoItemEntity>> = _today.flatMapLatest { repo.dailyFlow(it) }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val crossDayOpenTemp = _today.flatMapLatest { repo.crossDayOpenTempFlow(it) }

    val temp: Flow<List<MemoItemEntity>> = _today.flatMapLatest { repo.tempFlow(it) }

    /** 阶段事件：跨天保留，不参与日清 */
    val stage: Flow<List<MemoItemEntity>> = repo.stageFlow()

    /** 长期记忆（AI 从消息里提炼的稳定事实）：一条一行，按置信度排 */
    val facts: Flow<List<com.infoagent.data.db.MemoryFactEntity>> = db.memoryDao().observeFacts()

    /** 用户说「这条过期了」：只标记失效，不删历史（DB v6 起） */
    fun expireFact(id: Long) = viewModelScope.launch {
        db.memoryDao().supersede(id, System.currentTimeMillis())
    }

    /** 标错了可以恢复 */
    fun restoreFact(id: Long) = viewModelScope.launch {
        db.memoryDao().restore(id, System.currentTimeMillis())
    }

    /** 👍/👎：直接用记忆模块自己的规则调置信度，别在 UI 里另写一套公式 */
    fun feedbackFact(id: Long, up: Boolean) = viewModelScope.launch {
        db.withTransaction {
            val dao = db.memoryDao()
            val fact = dao.factById(id) ?: return@withTransaction
            val now = System.currentTimeMillis()
            val next = fact.feedbackSum + if (up) 2 else -5
            val days = fact.lastSeen?.let { ((now - it) / 86_400_000L).toDouble() } ?: 0.0
            dao.updateConfidence(
                id,
                com.infoagent.agent.MemoryMath.confidence(fact.evidenceCount.toInt(), next.toInt(), days).toLong(),
                next,
                fact.status,
                now,
            )
        }
    }

    init {
        // 开屏惰性归档 + 监听回前台信号（跨 0 点/时区变化）
        viewModelScope.launch {
            rollDay(DayBoundary.today())
            com.infoagent.data.util.DayTicker.tick.collect { refreshDay() }
        }
    }

    /** A9：日期变了就切流并归档，避免「App 过夜后仍是昨天列表」 */
    fun refreshDay() {
        val now = DayBoundary.today()
        if (now != _today.value) {
            _today.value = now
        }
        viewModelScope.launch { rollDay(now) }
    }

    private suspend fun rollDay(day: String) {
        repo.archiveBefore(day)
        com.infoagent.remind.ReminderScheduler.syncMissing(getApplication())
    }

    suspend fun confirmAiReminder(id: Long): com.infoagent.remind.ReminderReceipt =
        com.infoagent.remind.ReminderScheduler.confirmAiReminder(getApplication(), id)

    suspend fun sources(item: MemoItemEntity) = repo.sourceFocus(item)

    fun add(kind: String, text: String, time: Long?) {
        if (text.isBlank()) return
        viewModelScope.launch {
            val id = repo.add(kind, text, time)
            if (time != null) syncReminder(id)
        }
    }

    private suspend fun syncReminder(id: Long) {
        com.infoagent.remind.ReminderScheduler.sync(getApplication(), id)
    }

    fun update(id: Long, text: String, time: Long?) {
        if (text.isBlank()) return
        viewModelScope.launch {
            repo.updateText(id, text, time)
            syncReminder(id)
        }
    }

    fun toggle(id: Long, done: Boolean) = viewModelScope.launch {
        repo.toggleDone(id, done)
        syncReminder(id)
    }

    fun delete(id: Long) = viewModelScope.launch {
        val result = com.infoagent.ui.util.deleteWithFeedback(afterCommit = { syncReminder(id) }) { repo.delete(id) }
        android.widget.Toast.makeText(getApplication<android.app.Application>(), result, android.widget.Toast.LENGTH_SHORT).show()
    }

    fun move(id: Long, delta: Int, expectedNeighborId: Long) =
        viewModelScope.launch { repo.move(id, delta, expectedNeighborId) }

    fun upgrade(id: Long) = viewModelScope.launch { repo.upgradeToDaily(id) }

    /** 临时事件 → 阶段事件（跨天保留） */
    fun promoteToStage(id: Long) = viewModelScope.launch { repo.upgradeToStage(id) }

    /** "HH:mm" / "H:mm" → 当日 epoch ms；空串返回 null，非法返回 null */
    fun parseTime(input: String, day: String = _today.value): Long? {
        val text = input.trim().replace('：', ':')
        if (text.isEmpty()) return null
        val parts = text.split(':')
        if (parts.size != 2) return null
        val h = parts[0].toIntOrNull() ?: return null
        val m = parts[1].toIntOrNull() ?: return null
        if (h !in 0..23 || m !in 0..59) return null
        val zone: ZoneId = ZoneId.systemDefault()
        val date = LocalDate.parse(day)
        return date.atTime(LocalTime.of(h, m)).atZone(zone).toInstant().toEpochMilli()
    }

    fun parseEditedTime(input: String, original: Long?): Long? {
        if (original == null) return parseTime(input)
        if (input.trim().replace('：', ':') == timeText(original)) return original
        return parseTime(input, DayBoundary.dayOf(original))
    }

    fun datedTimeText(ts: Long?): String =
        if (ts == null) "" else "${DayBoundary.dayOf(ts)} ${timeText(ts)}"

    fun timeText(ts: Long?): String =
        if (ts == null) "" else Instant.ofEpochMilli(ts).atZone(ZoneId.systemDefault())
            .let { "%02d:%02d".format(it.hour, it.minute) }
}