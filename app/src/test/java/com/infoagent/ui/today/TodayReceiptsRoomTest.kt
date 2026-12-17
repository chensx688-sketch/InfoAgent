package com.infoagent.ui.today

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.infoagent.capture.Attention
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.MemoItemEntity
import com.infoagent.data.db.WatchRuleEntity
import com.infoagent.data.repo.AgendaItem
import com.infoagent.data.repo.IncomingMessage
import com.infoagent.data.repo.IngestResult
import com.infoagent.data.repo.MessageRepository
import com.infoagent.data.repo.TodayAgenda
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class TodayReceiptsRoomTest {
    @Test
    fun focusedGroupsStillNeedEvidenceAndLowConfidenceRemainsLocallySearchable() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "today-focus-room-test.db"
        context.deleteDatabase(name)
        val db = InfoAgentDatabase.build(context, name)
        val now = 1_791_000_000_000L
        try {
            val dao = db.messageDao()
            val repo = MessageRepository(db)
            suspend fun add(peer: String, text: String, group: Boolean = true, flag: Boolean = false): Long {
                val id = (repo.ingest(
                    IncomingMessage(
                        appSource = "wechat", peerId = peer, peerName = peer, sender = "样本",
                        direction = "IN", msgType = "text", content = text, ts = now, source = "notification",
                        isGroup = group,
                    ),
                ) as IngestResult.Created).id
                if (flag) dao.updateFlagged(id, 1)
                return id
            }
            val low = add("实训群", "刚在食堂遇到一个熟人")
            val weak = add("实训群", "随便聊聊上次考试")
            val strong = add("实训群", "@所有人 请在明天17:00前提交实训报告")
            val direct = add("同学", "请在今天18:00前回复是否参加实训", group = false)
            val mentioned = add("实训群", "[有人@我] 请在明天17:30前回复是否参加实训")
            val fakeMention = add("实训群", "有人说[有人@我]请在明天17:30前回复是否参加实训")
            val groupQuestion = add("实训群", "有人能帮我拿本书吗？")
            val starred = add("选修群", "车上的座位还挺舒服", flag = true)
            val ignored = add("忽略群", "请在今天17:00前提交实训报告", flag = true)
            val muted = add("静音群", "请在今天17:00前回复确认", flag = true)
            val recalled = add("实训群", "请在明天18:00前回复确认", flag = true)
            val archived = add("实训群", "请在明天19:00前回复确认", flag = true)
            dao.setConversationPriority("实训群", 1)
            dao.insertWatchRule(WatchRuleEntity(ruleType = "PEER", value = "实训群", action = "FOCUS", createdAt = now))
            dao.insertWatchRule(WatchRuleEntity(ruleType = "PEER", value = "忽略群", action = "IGNORE", createdAt = now))
            dao.setConversationMuted("静音群", 1)
            dao.updateRecalled(recalled, 1)
            dao.markArchived(archived)

            dao.toggleMark(direct, 1)
            dao.toggleMark(direct, 2)
            val rows = dao.observeInbox(now - 1, now + 1).first()
            assertEquals(3L, rows.single { it.id == direct }.flagged)
            val peers = dao.observeConversations().first()
            val focus = dao.observeFocusPeers().first().toSet()
            val ignore = dao.observeIgnoredPeers().first().toSet()
            assertEquals(Attention.Kind.IMPORTANT, Attention.classify(rows.single { it.id == low }, group = true, focus = true))
            assertEquals(Attention.Kind.IMPORTANT, Attention.classify(rows.single { it.id == weak }, group = true, focus = true))

            val guarded = TodayAgenda.classify(rows, peers, focus, ignore)
            val byId = guarded.associateBy { it.message.id }
            assertEquals(setOf(low, weak, strong, direct, mentioned, fakeMention, groupQuestion, starred, ignored, recalled, archived), byId.keys)
            assertEquals(Attention.Kind.NORMAL, byId[low]?.kind)
            assertEquals(Attention.Kind.NORMAL, byId[weak]?.kind)
            assertEquals(Attention.Kind.IMPORTANT, byId[strong]?.kind)
            assertEquals(Attention.Kind.REPLY, byId[direct]?.kind)
            assertEquals(Attention.Kind.NORMAL, byId[mentioned]?.kind)
            assertEquals(Attention.Kind.NORMAL, byId[fakeMention]?.kind)
            assertEquals(Attention.Kind.NORMAL, byId[groupQuestion]?.kind)
            assertEquals(Attention.Kind.IMPORTANT, byId[starred]?.kind)
            assertEquals(Attention.Kind.INACTIVE, byId[recalled]?.kind)
            assertEquals(Attention.Kind.INACTIVE, byId[archived]?.kind)
            assertTrue(byId.getValue(ignored).hiddenFromAgenda)
            assertNull(byId[muted])

            val manual = MemoItemEntity(
                id = 9, text = "手动安排", kind = "TEMP", origin = "MANUAL", sortOrder = 9,
                cycleDate = "2026-10-03", createdAt = now, updatedAt = now,
            )
            val agenda = TodayAgenda.rank(guarded, listOf(manual), now)
            assertEquals(setOf(strong, direct, starred), agenda.filterIsInstance<AgendaItem.Note>().map { it.receipt.message.id }.toSet())
            assertEquals(manual.id, agenda.filterIsInstance<AgendaItem.Task>().single().memo.id)
            assertTrue(db.ftsStore.search("食堂").contains(low))
            assertTrue(db.ftsStore.search("上次考试").contains(weak))
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }
}
