package com.infoagent.agent

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.infoagent.data.db.AiConversationPrivacy
import com.infoagent.data.db.BriefSliceEntity
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.StoredContentClear
import com.infoagent.data.export.ExportService
import com.infoagent.data.export.ImportService
import com.infoagent.data.repo.IncomingMessage
import com.infoagent.data.repo.IngestResult
import com.infoagent.data.repo.MessageRepository
import com.infoagent.data.util.DayBoundary
import com.infoagent.ui.agent.BriefFollowup
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Protocol
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import java.io.IOException
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class AiConversationPrivacyTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext<Context>()
    private val day = "2026-12-17"
    private var now = DayBoundary.dayRange(day)[0] + 11 * 3_600_000L
    private val config = ApiConfig("https://model-fixture.invalid", apiKey = "synthetic", model = "fixture", maxTokens = 256)
    private val manualResult = """{"window":"MANUAL","wechat_points":[],"memo_status":{"done":0},"plan":{"timeline":[]},"recommendations":[]}"""
    private val requests = mutableListOf<String>()
    private lateinit var db: InfoAgentDatabase
    private lateinit var policy: AiConversationPrivacy
    private var reply: suspend () -> ChatResult = { ChatResult(manualResult, 1, 1) }

    private fun open() {
        db = InfoAgentDatabase.build(context, "ai-conversation-local.db")
        policy = AiConversationPrivacy(db)
    }

    @After fun close() {
        if (::db.isInitialized) db.close()
        context.deleteDatabase("ai-conversation-local.db")
        context.deleteDatabase("ai-conversation-clean.db")
    }

    private suspend fun seed(peer: String, text: String, app: String = "wechat", at: Long = now - 1000,
        token: String? = "$app/$peer", itemTime: Long = at): Long =
        (MessageRepository(db).ingest(IncomingMessage(app, peer, peer, peer, "IN", "text", text, at,
            conversationToken = token, reportedMessageTime = itemTime))
            as IngestResult.Created).id

    private val fake = object : AgentClient {
        override suspend fun complete(config: ApiConfig, messages: List<ChatMessage>, onDelta: ((String) -> Unit)?): ChatResult {
            requests += messages.last().content
            return reply()
        }
        override fun cancel() = Unit
    }

    private fun brief(client: AgentClient = fake) = BriefingPipeline(db, client, { config }, { now }, { day })
    private fun auto() = AutoMemoPipeline(db, fake, { config }, clock = { now }, dateProvider = { day })

    @Test fun persistsBySourceKeepsLocalCollectionAndDoesNotReplayAfterReallowing() = runBlocking<Unit> {
        open()
        assertFalse(policy.setLocalOnly("wechat", "未知", true, now))
        assertEquals(0L, policy.snapshot().revision)
        val old = seed("同名", "请把私密测量表发给我")
        val other = seed("同名", "请把 QQ 测量报告发给我", "qq")
        assertTrue(policy.setLocalOnly("wechat", "同名", true, now))
        val incoming = seed("同名", "请把私密手簿发给我", at = now + 2000)
        val state = policy.snapshot()
        assertFalse(state.allows(requireNotNull(db.messageDao().findById(old))))
        assertFalse(state.allows(requireNotNull(db.messageDao().findById(incoming))))
        assertTrue(state.allows(requireNotNull(db.messageDao().findById(other))))
        assertEquals(0L, db.messageDao().conversation("同名")?.muted)
        assertTrue(db.ftsStore.search("私密手簿").contains(incoming))
        db.close()
        open()
        assertEquals(state.revision, policy.snapshot().revision)
        val backup = ExportService(db).export()
        assertFalse(backup.contains("ai_conversation_rule"))
        StoredContentClear.run(db)
        ImportService(db).restore(backup)
        assertTrue(policy.snapshot().rules.single().localOnly)
        assertEquals(0L, db.messageDao().conversation("同名")?.muted)
        now += 5_000
        assertTrue(policy.setLocalOnly("wechat", "同名", false, now))
        val delayed = seed("同名", "请把旧留存版本发给我", at = now - 500)
        val new = seed("同名", "请把后续新文件发给我", at = now + 500)
        val after = policy.snapshot()
        assertFalse(after.allows(requireNotNull(db.messageDao().findById(delayed))))
        assertTrue(after.allows(requireNotNull(db.messageDao().findById(new))))
    }

    @Test fun manualScheduledAutoAndOldRetryNeverSendLocalOnlyText() = runBlocking<Unit> {
        open()
        val withheld = "请把禁止发出的合成测量手册发给我"
        val public = "请把公开的合成测量报告发给我"
        seed("仅本地种子", withheld)
        seed("公开种子", public)
        assertTrue(policy.setLocalOnly("wechat", "仅本地种子", true, now))
        val retry = db.briefSliceDao().insert(BriefSliceEntity(bizDate = day, seq = 1, trigger = "MORNING",
            fromTs = now - 3_600_000, toTs = now, state = "FAILED", createdAt = now))
        assertEquals("OK", brief().generateSlice("MORNING", retryOf = retry, force = true).state)
        assertNotNull(brief().generate("MANUAL", manual = true, force = true).brief)
        now += 7 * 60_000
        val newer = "请把新的公开实验报告发给我"
        seed("公开种子", newer)
        assertEquals("OK", brief().generateSlice("AFTERNOON", force = true).state)
        reply = { ChatResult("""{"items":[],"skip":true}""") }
        auto().run()
        assertEquals(4, requests.size)
        assertTrue(requests.take(2).all { public in it })
        assertTrue(newer in requests[2])
        assertTrue(public in requests[3])
        assertTrue(requests.none { withheld in it || "仅本地种子" in it })
    }

    @Test fun fullyLocalOnlyReportsNoSendAndDoesNotInventEmptyCollection() = runBlocking<Unit> {
        open()
        seed("仅本地", "请把合成仪器清单发给我")
        assertTrue(policy.setLocalOnly("wechat", "仅本地", true, now))
        val r = brief().generateSlice("MANUAL", force = true)
        assertEquals("SKIPPED", r.state)
        assertTrue(r.error.orEmpty().contains("1 条仅保留在本机"))
        assertEquals(AutoMemoPipeline.Outcome.Nothing, auto().run())
        assertTrue(requests.isEmpty())
        assertEquals(1, db.messageDao().messagesBetween(now - 5000, now).size)
    }

    @Test fun revokeDuringModelCallDoesNotResendLengthRetryOrReuseOldFollowup() = runBlocking<Unit> {
        open()
        seed("受保护", "请把原始测量数据发给我")
        val legacyId = db.briefSliceDao().insert(BriefSliceEntity(bizDate = day, seq = 1, trigger = "MORNING",
            fromTs = now - 120_000, toTs = now - 60_000, payloadJson = manualResult, state = "OK", createdAt = now))
        val legacy = requireNotNull(db.briefSliceDao().byId(legacyId))
        val followup = BriefFollowup({ config }, db.briefSliceDao()::byId, { "合成可能敏感的旧摘要" },
            fake, { true }, { _, _ -> }, privacy = policy)
        assertFalse(followup.canSend(legacy))
        val approved = requireNotNull(followup.destination())
        reply = {
            assertTrue(policy.setLocalOnly("wechat", "受保护", true, now))
            ChatResult(manualResult, 1, 1, finishReason = "length")
        }
        val result = brief().generateSlice("MANUAL", force = true)
        assertEquals("SKIPPED", result.state)
        assertEquals(1, requests.size)
        assertFalse(followup.canSend(legacy))
        assertTrue(runCatching { followup.ask(legacy, approved, "问进度") }.exceptionOrNull() is AiConversationPrivacy.Revoked)
        assertEquals(1, requests.size)
        seed("非保护会话", "请把之后的公开报告发给我")
        reply = { ChatResult(manualResult, 1, 1) }
        val clean = requireNotNull(db.briefSliceDao().byId(brief().generateSlice("MANUAL", force = true).sliceId))
        assertTrue(followup.canSend(clean))
        assertEquals(manualResult, followup.ask(clean, approved, "问进度"))
        assertEquals(3, requests.size)
    }

    @Test fun revocationBlocksTransportCompatibilityAttemptBeforeItCanReachTheWire() = runBlocking<Unit> {
        open()
        seed("传输测试", "请把模型重试用的合成合同发给我")
        val checked = java.util.concurrent.atomic.AtomicInteger()
        val sent = java.util.concurrent.atomic.AtomicInteger()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            sent.incrementAndGet()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(400)
                .message("synthetic unsupported max_tokens")
                .body("use max_completion_tokens instead of max_tokens".toResponseBody()).build()
        }.build()
        val wire = OpenAiCompatibleClient(http, transportRetry = false, beforeRequest = {
            if (checked.incrementAndGet() == 2) assertTrue(policy.setLocalOnly("wechat", "传输测试", true, now))
        })
        assertEquals("SKIPPED", brief(wire).generateSlice("MANUAL", force = true).state)
        assertEquals(2, checked.get())
        assertEquals(1, sent.get())
    }

    @Test fun renameAndHistoryReplayRequireStableConversationAndExplicitMessageTime() = runBlocking<Unit> {
        open()
        val stable = "synthetic-shortcut-17"
        seed("原群名", "请把原始合成测量表发给我", token = stable)
        assertTrue(policy.setLocalOnly("wechat", "原群名", true, now))
        val renamed = seed("新群名", "请把群改名后的合成测量表发给我", token = stable)
        val alias = seed("另一个别名", "请把未获系统验证的合成表格发给我", token = null)
        val unrelated = seed("其他稳定会话", "请把其他公开合成测量表发给我")
        val only = policy.snapshot()
        assertFalse(only.allows(requireNotNull(db.messageDao().findById(renamed))))
        assertFalse(only.allows(requireNotNull(db.messageDao().findById(alias))))
        assertTrue(only.allows(requireNotNull(db.messageDao().findById(unrelated))))
        assertTrue(policy.setLocalOnly("wechat", "原群名", false, now))
        now += 125_000
        suspend fun delivered(text: String, reported: Boolean, itemTime: Long): Long {
            val notification = com.infoagent.capture.RawNotification(
                packageName = com.infoagent.capture.NotificationParser.WECHAT, title = "新群名",
                text = text, bigText = null, postTime = now, conversationToken = stable,
                platformMessaging = true,
                messages = listOf(com.infoagent.capture.RawMessage("合成发件人", text, itemTime, hasReportedTime = reported)),
            )
            val parsed = (com.infoagent.capture.NotificationParser.parse(notification)
                as com.infoagent.capture.ParseOutcome.Messages).messages.single()
            return (MessageRepository(db).ingest(parsed) as IngestResult.Created).id
        }
        val oldTime = delivered("请把旧合成正文重新发给我", true, now - 180_000)
        val missingTime = delivered("请把缺少时间的旧正文发给我", false, now)
        val futureTime = delivered("请把时间来源错误的合成正文发给我", true, now + 500)
        val new = delivered("请把确实新发的报告发给我", true, now - 500)
        val open = policy.snapshot()
        for (id in listOf(oldTime, missingTime, futureTime)) {
            assertFalse(open.allows(requireNotNull(db.messageDao().findById(id))))
        }
        assertTrue(open.allows(requireNotNull(db.messageDao().findById(new))))
    }

    @Test fun durableBriefOriginRemainsLocalAfterRefreshBackupRestoreAndMemoryApproval() = runBlocking<Unit> {
        open()
        seed("仅本地会话", "请把机密报告发给我")
        val old = """{"window":"MORNING","wechat_points":[],"memo_status":{"done":0},"plan":{"timeline":[]},"recommendations":[{"text":"仅本地合成待办"}]}"""
        val slice = db.briefSliceDao().insert(BriefSliceEntity(bizDate = day, seq = 1, trigger = "MORNING", fromTs = 1,
            toTs = 2, payloadJson = old, state = "OK", createdAt = now))
        val svc = com.infoagent.ui.agent.BriefSuggestionMemo(db)
        val marker = "旧简报派生的仅本地合成待办"
        val memo = requireNotNull(svc.save(requireNotNull(svc.prepare(slice, old, 0)), marker))
        assertEquals(com.infoagent.data.db.MemoAiOrigin.BRIEF, db.memoDao().byId(memo)?.aiOriginProof)
        assertTrue(policy.setLocalOnly("wechat", "仅本地会话", true, now))
        db.openHelper.writableDatabase.execSQL("UPDATE brief_slice SET created_at=created_at+1 WHERE id=?", arrayOf(slice))
        assertNull(db.briefMemoLinkDao().forMemo(memo))
        assertFalse(policy.allowsMemo(policy.snapshot(), requireNotNull(db.memoDao().byId(memo))))
        val backup = ExportService(db).export()
        StoredContentClear.run(db)
        ImportService(db).restore(backup)
        assertEquals(com.infoagent.data.db.MemoAiOrigin.BRIEF, db.memoDao().byId(memo)?.aiOriginProof)
        seed("仍可 AI 整理", "请把正常的合成公开测量报告发给我")
        assertEquals("OK", brief().generateSlice("MANUAL", force = true).state)
        assertFalse(requests.single().contains(marker))
        val briefCalls = requests.size
        val pipeline = MemoryPipeline(context, db, fake, { config }, dateProvider = { DayBoundary.today() },
            extractionAllowed = { true }, memoApproved = { true })
        assertEquals(MemoryPipeline.Outcome.Nothing, pipeline.run())
        assertEquals(briefCalls, requests.size)
    }

    @Test fun cancelQueuedSensitiveCallBeforeItCanSendAnyPost() = runBlocking<Unit> {
        open()
        seed("排队待发", "请把禁止发出的合成预约发给我")
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val network = OkHttpClient.Builder().build()
            network.dispatcher.maxRequests = 1
            val blocker = network.newCall(Request.Builder().url(server.url("/hold")).build())
            blocker.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = Unit
                override fun onResponse(call: Call, response: Response) = response.close()
            })
            assertEquals("GET", server.takeRequest(5, java.util.concurrent.TimeUnit.SECONDS)?.method)
            try {
                val transport = OpenAiCompatibleClient(network)
                val pending = async {
                    BriefingPipeline(db, transport, { config.copy(baseUrl = server.url("/v1").toString()) },
                        { now }, { day }).generateSlice("MANUAL", force = true)
                }
                withTimeout(5000) { while (network.dispatcher.queuedCallsCount() != 1) delay(15) }
                assertTrue(policy.setLocalOnly("wechat", "排队待发", true, now))
                blocker.cancel()
                assertEquals("SKIPPED", withTimeout(7000) { pending.await() }.state)
                assertNull(server.takeRequest(200, java.util.concurrent.TimeUnit.MILLISECONDS))
                assertEquals(1, server.requestCount)
            } finally { blocker.cancel() }
        }
    }

    @Test fun manual503FollowupCannotReplayBodyWithoutPrivacyRecheck() = runBlocking<Unit> {
        open()
        seed("服务重试", "请把只能发一次的合成记录发给我")
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setResponseCode(503).addHeader("Retry-After", "0"))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"choices":[]}"""))
            var checks = 0
            val transport = OpenAiCompatibleClient(beforeRequest = {
                if (++checks == 2) assertTrue(policy.setLocalOnly("wechat", "服务重试", true, now))
            })
            val result = BriefingPipeline(db, transport, { config.copy(baseUrl = server.url("/v1").toString()) },
                { now }, { day }).generateSlice("MANUAL", force = true)
            assertEquals("SKIPPED", result.state)
            assertEquals(2, checks)
            assertEquals(1, server.requestCount)
        }
    }


    @Test fun evenCleanReinstallWithAuthenticBackupCannotSendOriginalsOrLegacySummary() = runBlocking<Unit> {
        open()
        seed("可疑备份原话", "请把本机专用的合成测量报告发给我")
        val legacyId = db.briefSliceDao().insert(BriefSliceEntity(bizDate = day, seq = 1,
            trigger = "MORNING", fromTs = now-360_000, toTs = now-240_000, state = "OK",
            payloadJson = manualResult, createdAt = now-230_000))
        assertTrue(policy.setLocalOnly("wechat", "可疑备份原话", true, now))
        com.infoagent.data.repo.MemoRepository(db).add("TEMP", "合成历史派生待办",
            aiOriginProof = com.infoagent.data.db.MemoAiOrigin.BRIEF)
        val backup = ExportService(db).export()
        db.close()
        db = InfoAgentDatabase.build(context, "ai-conversation-clean.db")
        policy = AiConversationPrivacy(db)
        ImportService(db).restore(backup)
        assertEquals(0L, policy.snapshot().revision)
        assertEquals("backup_notification", db.messageDao().messagesBetween(now-5000, now).single().source)
        assertTrue(db.ftsStore.search("本机专用").isNotEmpty())
        assertEquals(AutoMemoPipeline.Outcome.Nothing, auto().run())
        assertNull(brief().generate("MANUAL", manual = true, force = true).brief)
        assertEquals("SKIPPED", brief().generateSlice("MANUAL", force = true).state)
        val restored = requireNotNull(db.briefSliceDao().byId(legacyId))
        val followup = BriefFollowup({ config }, db.briefSliceDao()::byId, { "旧原话合成摘要" }, fake,
            { true }, { _, _ -> }, privacy = policy)
        assertFalse(followup.canSend(restored))
        assertTrue(runCatching { followup.ask(restored, requireNotNull(followup.destination()), "问这条") }.isFailure)
        assertTrue(requests.isEmpty())
    }

    @Test fun legacyRestoreKeepsRecallMaskAndLocalOnlyEvenWhenReopened() = runBlocking<Unit> {
        open()
        val withheld = "请把仅本项目的合成测量原稿发给我"
        val withdrawn = "请把已撤回的合成图纸发给我"
        val attachment = "SYNTHETIC-LEGACY-WITHDRAWN-EXCLUSIVE-QUOTE"
        val peer = "旧备份同名组"
        val restoredId = seed(peer, withheld, at = now - 1000)
        val withdrawnId = seed(peer, withdrawn, at = now - 2000)
        val dao = db.messageDao()
        val keptKey = requireNotNull(dao.findById(restoredId)).dedupKey
        val revokedKey = requireNotNull(dao.findById(withdrawnId)).dedupKey
        db.openHelper.writableDatabase.execSQL(
            "INSERT INTO attach_item(msg_id,type,content,ts) VALUES(?,?,?,?)",
            arrayOf(withdrawnId, "QUOTE", attachment, now - 2000),
        )
        assertTrue(policy.setLocalOnly("wechat", peer, true, now))
        // An older official export could store a tombstone with its body and quote intact.
        val legacy = org.json.JSONObject(ExportService(db).export()).put("schema_version", 6)
        val oldRows = legacy.getJSONObject("tables").getJSONArray("wechat_message")
        (0 until oldRows.length()).map(oldRows::getJSONObject).single { it.getLong("id") == withdrawnId }
            .put("recalled", 1)
        assertTrue(legacy.toString().contains(withdrawn))
        assertTrue(legacy.toString().contains(attachment))
        db.close()
        db = InfoAgentDatabase.build(context, "ai-conversation-clean.db")
        policy = AiConversationPrivacy(db)
        assertEquals(2, ImportService(db).restore(legacy.toString()).messagesImported)
        assertEquals(0L, policy.snapshot().revision)
        val revoked = requireNotNull(db.messageDao().findByDedupKey(revokedKey))
        val kept = requireNotNull(db.messageDao().findByDedupKey(keptKey))
        assertEquals(1L, revoked.recalled)
        assertEquals("", revoked.content)
        assertTrue(db.messageDao().attachesOf(revoked.id).isEmpty())
        assertFalse(ExportService(db).export().contains(attachment))
        assertEquals("backup_notification", kept.source)
        assertEquals(withheld, kept.content)
        assertTrue(db.ftsStore.search("合成测量原稿").contains(kept.id))
        assertFalse(policy.snapshot().allows(kept))
        assertEquals("SKIPPED", brief().generateSlice("MANUAL", force = true).state)
        assertEquals(AutoMemoPipeline.Outcome.Nothing, auto().run())
        assertTrue(requests.isEmpty())
        now += 7 * 60_000
        val allowed = "请把新收到的合成测量地图发给我"
        seed(peer, allowed, at = now - 500)
        assertEquals("OK", brief().generateSlice("MANUAL", force = true).state)
        assertTrue(requests.single().contains(allowed))
        assertFalse(requests.single().contains(withheld))
        assertFalse(requests.single().contains(withdrawn))
    }

    @Test fun aRenamedStableConversationSharesOneSwitchAndOneRuleAndWideScopeIsVisible() = runBlocking<Unit> {
        open()
        val known = "shared-stable-shortcut"
        seed("改名之前", "请把合成地图旧名发给我", token = known)
        assertTrue(policy.setLocalOnly("wechat", "改名之前", true, now))
        seed("改名之后", "请把合成地图新名发给我", token = known)
        val view = policy.observe(listOf("改名之前", "改名之后")).first()
        assertEquals(listOf(true, true), view.map { it.localOnly })
        val alias = view.single { it.peer == "改名之后" }
        assertTrue(policy.setLocalOnly("wechat", alias.peer, false, now, expected = alias))
        assertEquals(1, policy.snapshot().rules.size)
        assertTrue(policy.observe(listOf("改名之前", "改名之后")).first().none { it.localOnly })
        now += 5000
        val next = seed("改名之后", "请把确实之后的数据发给我", token = known)
        assertTrue(policy.snapshot().allows(requireNotNull(db.messageDao().findById(next))))
        seed("系统不提供身份", "请把另一条未识别的合成项发来", token = null)
        assertTrue(policy.setLocalOnly("wechat", "系统不提供身份", true, now))
        assertTrue(policy.observe(listOf("改名之后")).first().single().blockedElsewhere)
        assertFalse(policy.snapshot().allows(requireNotNull(db.messageDao().findById(next))))
    }

}
