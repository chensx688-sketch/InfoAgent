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

    @Test fun importedMutedNotificationHasARecoveryControlButIsNotAnAiSource() = runBlocking<Unit> {
        val peer = "备份的关闭采集合成会话"
        fun fromSystem(at: Long, text: String): IncomingMessage =
            (NotificationParser.parse(RawNotification(packageName = NotificationParser.QQ, title = peer,
                text = text, bigText = null, postTime = at)) as ParseOutcome.Messages).messages.single()
        val existing = db("capture-backup-before")
        val backup = try {
            val repository = MessageRepository(existing)
            assertTrue(repository.ingest(notification("qq", peer)) is IngestResult.Created)
            val guard = CaptureScopeGuard(existing)
            assertEquals(Mutation.APPLIED, guard.change(peer, Source.QQ, muted = true))
            com.infoagent.data.export.ExportService(existing).export()
        } finally { existing.close() }
        val restored = db("capture-backup-after")
        try {
            com.infoagent.data.export.ImportService(restored).restore(backup)
            val repository = MessageRepository(restored)
            val guard = CaptureScopeGuard(restored)
            assertEquals(1L, restored.messageDao().conversation(peer)?.muted)
            val earlier = restored.messageDao().messagesBetween(0, 1000).single()
            assertEquals("backup_notification", earlier.source)
            assertEquals(NotificationRelevance.Kind.LOCAL_ONLY, NotificationRelevance.evaluate(earlier, false))
            assertFalse(com.infoagent.data.db.AiConversationPrivacy(restored).snapshot().allows(earlier))
            assertEquals(IngestResult.Muted, repository.ingest(fromSystem(200, "模拟停采集期间不可存的合成正文")))
            assertEquals(1, restored.messageDao().messagesBetween(0, 1000).size)
            assertEquals(setOf(Source.QQ), guard.observe(listOf(peer)).first()[peer])
            assertEquals(Mutation.SOURCE_CHANGED, guard.change(peer, Source.WECHAT, muted = false))
            assertEquals(Mutation.APPLIED, guard.change(peer, Source.QQ, muted = false))
            assertTrue(repository.ingest(fromSystem(300, "恢复后合成的新消息")) is IngestResult.Created)
            assertEquals(2, restored.messageDao().messagesBetween(0, 1000).size)
        } finally { restored.close() }
    }


    @Test fun explicitlyResumeBothRecoveredSourcesWithoutAllowingAiOnAnAmbiguousName() = runBlocking<Unit> {
        val peer = "恢复双源的同名合成会话"
        val day = "2026-12-17"
        val now = com.infoagent.data.util.DayBoundary.dayRange(day)[0] + 11 * 3_600_000L
        val original = db("capture-both-original")
        val backup = try {
            val messages = MessageRepository(original)
            for ((i, app) in listOf("wechat", "qq").withIndex()) {
                messages.ingest(notification(app, peer).copy(ts = now - 3000 - i, content = "请把合成报告发给我"))
            }
            original.messageDao().setConversationMuted(peer, 1L)
            com.infoagent.data.export.ExportService(original).export()
        } finally { original.close() }
        val restored = db("capture-both-restored")
        try {
            com.infoagent.data.export.ImportService(restored).restore(backup)
            val guard = CaptureScopeGuard(restored)
            val messages = MessageRepository(restored)
            assertEquals(setOf(Source.WECHAT, Source.QQ), guard.observe(listOf(peer)).first()[peer])
            assertEquals(Mutation.SOURCE_CHANGED, guard.change(peer, Source.WECHAT, muted = false))
            assertEquals(Mutation.SOURCE_CHANGED, guard.change(peer, Source.QQ, muted = false))
            for ((i, app) in listOf("wechat", "qq").withIndex()) {
                assertEquals(IngestResult.Muted,
                    messages.ingest(notification(app, peer).copy(ts = now - 2000 - i, content = "请把转交合成报告发给我")))
            }
            assertEquals(Mutation.APPLIED, guard.resumeKnownShared(peer))
            assertEquals(Mutation.SOURCE_CHANGED, guard.resumeKnownShared(peer))
            for ((i, app) in listOf("wechat", "qq").withIndex()) {
                assertTrue(messages.ingest(notification(app, peer).copy(ts = now - 1000 - i,
                    content = "请把新收到的合成测量报告发给我")) is IngestResult.Created)
            }
            assertEquals(4, restored.messageDao().messagesBetween(now - 4000, now).size)
            assertEquals(listOf(peer), restored.messageDao().ambiguousNotificationPeers())
            assertNoModelCall(restored, day, now)
        } finally { restored.close() }
    }

    @Test fun backupSidePlusLiveOtherAppIsAmbiguousButCanStillCollect() = runBlocking<Unit> {
        val peer = "一边恢复一边实时的同名会话"
        val day = "2026-12-17"
        val now = com.infoagent.data.util.DayBoundary.dayRange(day)[0] + 11 * 3_600_000L
        val original = db("capture-mixed-original")
        val backup = try {
            MessageRepository(original).ingest(notification("qq", peer).copy(ts = now - 3000,
                content = "请把历史合成报告发给我"))
            com.infoagent.data.export.ExportService(original).export()
        } finally { original.close() }
        val restored = db("capture-mixed-restored")
        try {
            com.infoagent.data.export.ImportService(restored).restore(backup)
            val messages = MessageRepository(restored)
            val guard = CaptureScopeGuard(restored)
            assertTrue(messages.ingest(notification("wechat", peer).copy(ts = now - 1000,
                content = "请把刚通知的合成报告发给我")) is IngestResult.Created)
            assertEquals(setOf(Source.WECHAT, Source.QQ), guard.observe(listOf(peer)).first()[peer])
            assertEquals(Mutation.SOURCE_CHANGED, guard.change(peer, Source.WECHAT, muted = true))
            assertEquals(listOf(peer), restored.messageDao().ambiguousNotificationPeers())
            assertNoModelCall(restored, day, now)
        } finally { restored.close() }
    }

    private suspend fun assertNoModelCall(d: InfoAgentDatabase, day: String, now: Long) {
        var calls = 0
        val fake = object : com.infoagent.agent.AgentClient {
            override suspend fun complete(config: com.infoagent.agent.ApiConfig, messages: List<com.infoagent.agent.ChatMessage>,
                onDelta: ((String) -> Unit)?): com.infoagent.agent.ChatResult {
                calls++
                return com.infoagent.agent.ChatResult("""{"items":[],"skip":true}""")
            }
            override fun cancel() = Unit
        }
        val config = com.infoagent.agent.ApiConfig("https://model-fixture.invalid", apiKey = "synthetic", model = "fixture")
        val brief = com.infoagent.agent.BriefingPipeline(d, fake, { config }, { now }, { day })
        assertEquals(0, brief.previewStats("MANUAL").materialCount)
        assertEquals("SKIPPED", brief.generateSlice("MANUAL", force = true).state)
        assertEquals(com.infoagent.agent.AutoMemoPipeline.Outcome.Nothing,
            com.infoagent.agent.AutoMemoPipeline(d, fake, { config }, { now }, { day }).run())
        assertEquals(0, calls)
    }

}
