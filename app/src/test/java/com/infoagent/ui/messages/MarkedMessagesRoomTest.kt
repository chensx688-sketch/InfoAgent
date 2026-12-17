package com.infoagent.ui.messages

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.infoagent.capture.Attention
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.WechatMessageEntity
import com.infoagent.data.repo.TodayAgenda
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class MarkedMessagesRoomTest {
    @Test fun remembersCrossDayMarksWithoutPromotingReadLaterOrShowingRecalledContent() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = "marked-messages-reopen.db"
        context.deleteDatabase(file)
        var db = InfoAgentDatabase.build(context, file)
        val old = 1_790_000_000_000L
        val today = old + 86_400_000L
        fun message(key: String, app: String, text: String, ts: Long) = WechatMessageEntity(
            peerId = "同名群", peerName = "同名群", sender = "测试成员", direction = "IN", msgType = "text",
            content = text, ts = ts, firstTs = ts, lastTs = ts, appSource = app, dedupKey = key,
        )
        try {
            var dao = db.messageDao()
            val later = dao.insert(message("later", "qq", "我刚买了一杯奶茶", old))
            val starred = dao.insert(message("starred", "wechat", "今天风有点大", today))
            val recalled = dao.insert(message("recalled", "wechat", "不该再显示的合成文本", today + 1L))
            assertEquals(1, dao.toggleMark(later, 2))
            assertEquals(1, dao.toggleMark(starred, 1))
            dao.toggleMark(recalled, 2)
            dao.updateRecalled(recalled, 1)
            assertEquals(0, dao.toggleMark(recalled, 2))
            db.close()
            db = InfoAgentDatabase.build(context, file)
            dao = db.messageDao()
            assertEquals(listOf(later), dao.observeMarked(2, 10).first().map { it.id })
            assertEquals(listOf(starred), dao.observeMarked(1, 10).first().map { it.id })
            assertEquals("qq", dao.observeExactMessage(later).first().single().appSource)
            assertEquals("wechat", dao.observeExactMessage(starred).first().single().appSource)
            val receipts = TodayAgenda.classify(dao.observeInbox(old - 1, today + 2).first(), emptyList())
                .associateBy { it.message.id }
            assertEquals(Attention.Kind.IMPORTANT, receipts[starred]?.kind)
            assertTrue(receipts[later]?.kind !in setOf(Attention.Kind.REPLY, Attention.Kind.IMPORTANT))
            assertEquals(0, dao.clearMark(later, 1)) // stale UI action must not clear another kind
            assertEquals(1, dao.clearMark(later, 2))
            assertEquals(emptyList<Long>(), dao.observeMarked(2, 10).first().map { it.id })
            assertEquals(listOf(starred), dao.observeMarked(1, 10).first().map { it.id })
            dao.toggleMark(later, 1)
            dao.toggleMark(later, 2)
            assertEquals(3L, dao.observeExactMessage(later).first().single().flagged)
            assertEquals(listOf(starred, later), dao.observeMarked(1, 10).first().map { it.id })
            assertEquals(listOf(later), dao.observeMarked(2, 10).first().map { it.id })
            val exported = com.infoagent.data.export.ExportService(db).export()
            val restoredFile = "marked-synthetic-restore.db"
            context.deleteDatabase(restoredFile)
            val restored = InfoAgentDatabase.build(context, restoredFile)
            try {
                com.infoagent.data.export.ImportService(restored).restore(exported)
                assertEquals(listOf(3L), restored.messageDao().observeMarked(2, 10).first().map { it.flagged })
                assertEquals(listOf(1L, 3L), restored.messageDao().observeMarked(1, 10).first().map { it.flagged })
            } finally {
                restored.close()
                context.deleteDatabase(restoredFile)
            }
            assertEquals(1, dao.clearMark(later, 1))
            assertEquals(2L, dao.observeExactMessage(later).first().single().flagged)
        } finally {
            db.close()
            context.deleteDatabase(file)
        }
    }
}
