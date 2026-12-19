package com.infoagent.ui.today

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.MemoItemEntity
import com.infoagent.data.repo.AgendaItem
import com.infoagent.data.repo.MemoRepository
import com.infoagent.data.repo.Receipt
import com.infoagent.data.repo.RefFocusBuilder
import com.infoagent.data.repo.TodayAgenda
import com.infoagent.data.util.DayBoundary
import com.infoagent.remind.ReminderScheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*

data class TodayState(
    val receipts: List<Receipt>,
    val items: List<AgendaItem>,
    val now: Long,
    val failed: Boolean = false,
    val freshAiMemos: List<MemoItemEntity> = emptyList(),
)

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class TodayViewModel(app: Application) : AndroidViewModel(app) {
    private val db = InfoAgentDatabase.get(app)
    private val messages = db.messageDao()
    private val repo = MemoRepository(db)
    private val clock = flow {
        while (true) {
            emit(System.currentTimeMillis())
            delay(30_000)
        }
    }

    private val replyStore = com.infoagent.data.repo.ReplyDispositionStore(db)

    internal suspend fun chooseReply(item: AgendaItem.Note, choice: com.infoagent.data.repo.ReplyChoice) =
        replyStore.choose(item.receipt.message, choice, System.currentTimeMillis())

    internal suspend fun undoReply(receipt: com.infoagent.data.db.ReplyDisposition) = replyStore.undo(receipt)

    val state = clock.map { DayBoundary.dayOf(it) }.distinctUntilChanged().flatMapLatest { date ->
        val range = DayBoundary.dayRange(date)
        repo.archiveBefore(date)
        try {
            ReminderScheduler.syncMissing(getApplication())
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("Today", "提醒同步失败", e)
        }
        val receipts = combine(
            messages.observeInbox(range[0], range[1]), messages.observeConversations(), messages.observeFocusPeers(),
            messages.observeIgnoredPeers(), messages.observeAmbiguousNotificationPeers(),
        ) { rows, peers, focus, ignored, ambiguous ->
            TodayAgenda.classify(rows, peers, focus = focus.toSet(), ignored = ignored.toSet(),
                ambiguous = ambiguous.toSet())
        }
        val newAiMemos = db.memoDao().observeOpenAiMessageMemos(8)
        combine(receipts, db.memoDao().agenda(date, range[1]), clock, newAiMemos,
            db.replyDispositionDao().observeWindow(range[0], range[1])) { rows, memos, now, latest, dispositions ->
            TodayState(rows, TodayAgenda.rank(rows, memos, now, dispositions), now,
                freshAiMemos = latest.filter { it.cycleDate == date && it.createdAt >= range[0] && it.createdAt < range[1] })
        }
    }.retryWhen { cause, attempt ->
        if (cause !is Exception || cause is kotlinx.coroutines.CancellationException) return@retryWhen false
        emit(TodayState(emptyList(), emptyList(), System.currentTimeMillis(), failed = true))
        delay((attempt + 1).coerceAtMost(10) * 3000L)
        true
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    internal val pendingReminders = combine(db.scheduleDao().observeTrackedMemoAttention(), clock) { rows, now ->
        rows.filter { it.isDueAt(now) }
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    internal suspend fun finishPending(row: com.infoagent.data.db.MemoAttentionRow): Boolean =
        kotlinx.coroutines.withContext(Dispatchers.IO) { ReminderScheduler.completeAttention(getApplication(), row) }

    suspend fun original(id: Long) = RefFocusBuilder.load(messages, listOf(id))

    suspend fun setDone(item: AgendaItem, done: Boolean) {
        when (item) {
            is AgendaItem.Note -> if (done) messages.markArchived(item.receipt.message.id)
                else messages.undoArchive(item.receipt.message.id)
            is AgendaItem.Task -> {
                repo.toggleDone(item.memo.id, done)
                ReminderScheduler.sync(getApplication(), item.memo.id)
            }
        }
    }
}
