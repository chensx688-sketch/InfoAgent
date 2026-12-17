package com.infoagent.data.repo

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.infoagent.data.db.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class ReplyDispositionStoreTest {
    @Test fun todayReplyActionsNeverHideFreshOrOtherAppMessages() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val name = "reply-disposition-16.db"
        var db = InfoAgentDatabase.build(context, name)
        val peer = ConversationEntity(peerId = "合成联系人", name = "合成联系人")
        val clock = 10_000L
        try {
            db.messageDao().upsertConversation(peer)
            suspend fun message(key: String, app: String, source: String = "notification",
                owner: ConversationEntity = peer): WechatMessageEntity {
                val row = WechatMessageEntity(peerId = owner.peerId, peerName = owner.name, sender = owner.name,
                    direction = "IN", msgType = "text", content = "请提交测量记录",
                    ts = clock, firstTs = clock, lastTs = clock, appSource = app, source = source, dedupKey = key)
                return row.copy(id = db.messageDao().insert(row))
            }
            val handled = message("handled", "wechat")
            val otherPeer = ConversationEntity(peerId = "合成另一联系人", name = "合成另一联系人")
            db.messageDao().upsertConversation(otherPeer)
            val other = message("other-app", "qq", owner = otherPeer)
            var store = ReplyDispositionStore(db)
            suspend fun shown(rows: List<WechatMessageEntity>, now: Long) =
                TodayAgenda.rank(TodayAgenda.classify(rows, listOf(peer, otherPeer), ambiguous = db.messageDao().ambiguousNotificationPeers().toSet()), emptyList(), now,
                    db.replyDispositionDao().observeWindow(0, 100_000).first())
                    .filterIsInstance<AgendaItem.Note>().map { it.receipt.message.id }.toSet()
            assertEquals(setOf(handled.id, other.id), shown(listOf(handled, other), clock))
            val later = requireNotNull(store.choose(handled, ReplyChoice.LATER, clock))
            assertEquals(setOf(other.id), shown(listOf(handled, other), clock))
            assertEquals(setOf(handled.id, other.id), shown(listOf(handled, other), clock + 3_600_000))
            val replied = requireNotNull(store.choose(handled, ReplyChoice.REPLIED, clock))
            assertFalse(store.undo(later))
            db.close()
            db = InfoAgentDatabase.build(context, name)
            store = ReplyDispositionStore(db)
            val fresh = message("new", "wechat")
            assertEquals(setOf(other.id, fresh.id), shown(listOf(handled, other, fresh), clock))
            assertNull(store.choose(fresh.copy(dedupKey = "stale-identity"), ReplyChoice.NO_REPLY, clock))
            assertNull(store.choose(message("manual", "wechat", "paste"), ReplyChoice.REPLIED, clock))
            assertTrue(store.undo(replied))
            assertEquals(setOf(handled.id, other.id), shown(listOf(handled, other), clock))
            assertNotNull(store.choose(fresh, ReplyChoice.NO_REPLY, clock))
            assertTrue(MessageRepository(db).deleteMessage(fresh.id))
            db.openHelper.writableDatabase.query("SELECT COUNT(*) FROM reply_disposition").use {
                assertTrue(it.moveToFirst())
                assertEquals(0, it.getInt(0))
            }
            val restored = message("new", "wechat")
            assertEquals(setOf(restored.id), shown(listOf(restored), clock))
        } finally { db.close() }
    }
}
