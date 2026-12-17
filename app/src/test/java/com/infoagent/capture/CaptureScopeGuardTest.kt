package com.infoagent.capture

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.infoagent.capture.CaptureScopeGuard.Mutation
import com.infoagent.capture.CaptureScopeGuard.Source
import com.infoagent.data.db.ConversationEntity
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.repo.IncomingMessage
import com.infoagent.data.repo.IngestResult
import com.infoagent.data.repo.MessageRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class CaptureScopeGuardTest {
    private fun db(name: String) =
        InfoAgentDatabase.build(ApplicationProvider.getApplicationContext<Context>(), "$name.db")

    private fun notification(app: String, peer: String, origin: String = "notification") =
        IncomingMessage(app, peer, peer, "样本发件人", "IN", "text", "合成待办", 100L, source = origin)

    @Test fun oldSingleSourceUiCannotReopenIdentifiedSharedMute() = runBlocking<Unit> {
        val db = db("capture-11-shared")
        try {
            val repo = MessageRepository(db)
            val guard = CaptureScopeGuard(db)
            val peer = "同名学校联系人"
            assertTrue(repo.ingest(notification("wechat", peer)) is IngestResult.Created)
            assertEquals(setOf(Source.WECHAT), guard.observe(listOf(peer)).first()[peer])
            assertTrue(repo.ingest(notification("qq", peer)) is IngestResult.Created)
            // A stale single-source card must not change the now-shared setting in either direction.
            assertEquals(Mutation.SOURCE_CHANGED, guard.change(peer, Source.WECHAT, muted = true))
            assertEquals(0L, db.messageDao().conversation(peer)?.muted)
            db.messageDao().setConversationMuted(peer, 1L)
            assertEquals(setOf(Source.WECHAT, Source.QQ), guard.observe(listOf(peer)).first()[peer])
            assertEquals(Mutation.SOURCE_CHANGED, guard.change(peer, Source.WECHAT, muted = false))
            assertEquals(Mutation.SOURCE_CHANGED, guard.change(peer, Source.QQ, muted = false))
            assertEquals(1L, db.messageDao().conversation(peer)?.muted)
            assertEquals(IngestResult.Muted, repo.ingest(notification("qq", peer)))
            assertEquals(IngestResult.Muted, repo.ingest(notification("wechat", peer)))
        } finally { db.close() }
    }

    @Test fun genuineSingleSourceStillChangesButMissingOrPastedEvidenceDoesNotUnmute() = runBlocking<Unit> {
        val db = db("capture-11-single")
        try {
            val repo = MessageRepository(db)
            val guard = CaptureScopeGuard(db)
            val peer = "已观察到来源"
            repo.ingest(notification("qq", peer))
            repo.ingest(notification("wechat", peer, origin = "paste"))
            assertEquals(setOf(Source.QQ), guard.observe(listOf(peer)).first()[peer])
            assertEquals(Mutation.SOURCE_CHANGED, guard.change(peer, Source.WECHAT, muted = true))
            assertEquals(Mutation.APPLIED, guard.change(peer, Source.QQ, muted = true))
            assertEquals(IngestResult.Muted, repo.ingest(notification("qq", peer)))
            assertEquals(Mutation.APPLIED, guard.change(peer, Source.QQ, muted = false))

            val old = "只有旧规则或备份"
            db.messageDao().upsertConversation(ConversationEntity(old, name = old, muted = 1))
            assertNull(guard.observe(listOf(old)).first()[old])
            assertEquals(Mutation.SOURCE_CHANGED, guard.change(old, Source.QQ, muted = false))
            assertEquals(1L, db.messageDao().conversation(old)?.muted)
        } finally { db.close() }
    }
    @Test fun olderRowsRemainReachableAndUpdatesReopenWithCorrectSource() = runBlocking<Unit> {
        val name = "capture-scope-page"
        val older = "zz older contact"
        val d = db(name)
        try {
            repeat(65) { index ->
                val id = "fixture-%02d".format(index)
                d.messageDao().upsertConversation(ConversationEntity(id, name = id, lastTs = 100L))
            }
            val repo = MessageRepository(d)
            repo.ingest(notification("qq", older))
            val summary = d.messageDao().observeConversations().first()
            val pages = (0..2).flatMap { CaptureScopePage.select(summary, "", it).records }
            assertEquals(66, pages.size)
            assertEquals(66, pages.map { it.peerId }.distinct().size)
            assertEquals(older, pages.last().peerId)
            val found = CaptureScopePage.select(summary, "OLDER", 2)
            assertEquals(0, found.current)
            assertEquals(older, found.records.single().peerId)
            val guard = CaptureScopeGuard(d)
            assertEquals(setOf(Source.QQ), guard.observe(listOf(older)).first()[older])
            assertEquals(Mutation.APPLIED, guard.change(older, Source.QQ, muted = true))
        } finally { d.close() }
        val reopened = db(name)
        try {
            val guard = CaptureScopeGuard(reopened)
            val summary = reopened.messageDao().observeConversations().first()
            assertEquals(1L, CaptureScopePage.select(summary, older, 0).records.single().muted)
            assertEquals(Mutation.APPLIED, guard.change(older, Source.QQ, muted = false))
            MessageRepository(reopened).ingest(notification("wechat", older))
            assertEquals(setOf(Source.QQ, Source.WECHAT), guard.observe(listOf(older)).first()[older])
            assertEquals(Mutation.SOURCE_CHANGED, guard.change(older, Source.QQ, muted = true))
            assertEquals(0L, reopened.messageDao().conversation(older)?.muted)
        } finally { reopened.close() }
    }
}
