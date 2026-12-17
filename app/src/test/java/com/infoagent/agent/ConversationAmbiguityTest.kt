package com.infoagent.agent

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.infoagent.capture.Attention
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.repo.IncomingMessage
import com.infoagent.data.repo.MessageRepository
import com.infoagent.data.repo.TodayAgenda
import com.infoagent.data.util.DayBoundary
import java.time.LocalDateTime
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
class ConversationAmbiguityTest {
    @Test fun splitArchiveButDoNotSendSharedLegacyNameAsEitherDirectOrGroupOwner() = runBlocking<Unit> {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val day = "2026-11-04"
        val now = LocalDateTime.parse("${day}T12:00:00").atZone(DayBoundary.zone).toInstant().toEpochMilli()
        val db = InfoAgentDatabase.build(app, "synthetic-collision.db")
        try {
            val repo = MessageRepository(db)
            val same = "合成同名"
            val alone = "合成独立一对一"
            val userAction = "请把实训手簿发给我确认"
            val mixedAsk = "请把同名来源合同发给我"
            val mixedNotice = "【全员通知】明天实训地点改到楼下"
            suspend fun receive(appSource: String, peer: String, text: String) {
                repo.ingest(IncomingMessage(appSource, peer, peer, peer, "IN", "text", text, now - 60_000))
            }
            receive("wechat", same, mixedAsk)
            receive("qq", same, mixedNotice)
            receive("wechat", alone, userAction)
            val dao = db.messageDao()
            assertEquals(listOf(same), dao.ambiguousNotificationPeers())
            assertEquals(mixedAsk, dao.observeScopedMessages(same, "wechat", "notification", 10).first().single().content)
            assertEquals(mixedNotice, dao.observeScopedMessages(same, "qq", "notification", 10).first().single().content)
            val rows = dao.messagesBetween(now - 120_000, now)
            val receipts = TodayAgenda.classify(rows, dao.observeConversations().first(),
                focus = setOf(same), ambiguous = dao.ambiguousNotificationPeers().toSet())
            assertTrue(receipts.filter { it.message.peerId == same }
                .none { it.focused || it.kind in setOf(Attention.Kind.IMPORTANT, Attention.Kind.REPLY) })
            assertEquals(Attention.Kind.REPLY, receipts.single { it.message.peerId == alone }.kind)
            val config = ApiConfig("https://unused.invalid", apiKey = "fake", model = "fake")
            val prompts = mutableListOf<String>()
            val model = object : AgentClient {
                override suspend fun complete(config: ApiConfig, messages: List<ChatMessage>, onDelta: ((String) -> Unit)?): ChatResult {
                    prompts += messages.last().content
                    return ChatResult("""{"items":[],"skip":true}""")
                }
                override fun cancel() = Unit
            }
            AutoMemoPipeline(db, model, { config }, clock = { now }, dateProvider = { day }).run()
            assertTrue(userAction in prompts.single())
            assertFalse(mixedAsk in prompts.single())
            assertFalse(mixedNotice in prompts.single())
        } finally { db.close() }
    }
}
