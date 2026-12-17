package com.infoagent.ui.memos

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.MemoItemEntity
import com.infoagent.data.repo.MemoRepository
import com.infoagent.data.util.DayBoundary
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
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
    internal val crossDayOpenTemp = _today.flatMapLatest { day ->
        repo.crossDayOpenTempFlow(day).map { groupCrossDayOpenMemos(it, day) }
    }

    internal fun moveOlderUndatedToToday(id: Long) = viewModelScope.launch {
        val moved = try {
            repo.moveOlderUndatedToToday(id)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
        android.widget.Toast.makeText(getApplication<Application>(),
            if (moved) "已放到今日" else "这条暂时不能移到今日", android.widget.Toast.LENGTH_SHORT).show()
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    internal val upcomingTemp = _today.flatMapLatest { db.memoDao().observeUpcomingTemp(it) }

    internal suspend fun addPlannedTemp(text: String, day: String, clockText: String, lead: Int): String? {
        if (text.isBlank() || !DayBoundary.isValid(day) || day < DayBoundary.today())
            return "请选择今日或之后的日期"
        val time = parseTime(clockText, day)
        if (clockText.isNotBlank() && time == null) return "请输入正确的截止时间"
        if (lead >= 0 && !validReminderTime(time, lead)) return "请设置仍未到达的提醒时间，或选不提醒"
        val id = try {
            repo.add("TEMP", text, time, day, lead)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            return "保存失败，草稿已保留，请重试"
        }
        // Saving a date alone never creates a notification. After insert, never retry the
        // same insert because OS scheduling of an optional reminder failed.
        if (time != null) {
            try { syncReminder(id) } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) {
                android.widget.Toast.makeText(getApplication<Application>(),
                    "待办已保存，但未能安排提醒", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
        return null
    }

    val temp: Flow<List<MemoItemEntity>> = _today.flatMapLatest { repo.tempFlow(it) }

    /** 阶段事件：跨天保留，不参与日清 */
    val stage: Flow<List<MemoItemEntity>> = repo.stageFlow()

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

    fun add(kind: String, text: String, time: Long?, lead: Int = 0) {
        if (text.isBlank()) return
        viewModelScope.launch {
            val id = repo.add(kind, text, time, reminderLeadMinutes = lead)
            if (time != null) syncReminder(id)
        }
    }

    private suspend fun syncReminder(id: Long) {
        com.infoagent.remind.ReminderScheduler.sync(getApplication(), id)
    }

    fun update(id: Long, text: String, time: Long?, lead: Int? = null) {
        if (text.isBlank()) return
        viewModelScope.launch {
            repo.updateText(id, text, time, lead)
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
internal fun validReminderTime(deadline: Long?, lead: Int): Boolean =
    com.infoagent.data.db.MemoScheduleTime.at(deadline, lead)?.let { it > System.currentTimeMillis() } == true
