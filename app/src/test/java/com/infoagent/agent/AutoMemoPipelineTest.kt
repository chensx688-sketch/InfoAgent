package com.infoagent.agent

import android.content.Context
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import com.infoagent.data.db.ConversationEntity
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.MemoItemEntity
import com.infoagent.data.db.WatchRuleEntity
import com.infoagent.data.db.WechatMessageEntity
import com.infoagent.data.repo.IncomingMessage
import com.infoagent.data.repo.MessageRepository
import com.infoagent.data.util.AgentLockGuard
import com.infoagent.data.util.DayBoundary
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

/** FR-06 验收：自动整理生成 AI 备忘（来源/多来源回跳/去重/批次幂等） */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class AutoMemoPipelineTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var db: InfoAgentDatabase

    private class FakeClient(var payload: String) : AgentClient {
        var calls = 0
        val prompts = mutableListOf<String>()
        val systemPrompts = mutableListOf<String>()
        var beforeReply: suspend () -> Unit = {}
        override suspend fun complete(config: ApiConfig, messages: List<ChatMessage>, onDelta: ((String) -> Unit)?): ChatResult {
            calls++
            prompts += messages.last().content
            systemPrompts += messages.first().content
            beforeReply()
            return ChatResult(payload, 80, 40)
        }

        override fun cancel() {}
    }

    @After
    fun close() {
        if (::db.isInitialized) db.close()
    }

    private val fixtureNow = java.time.LocalDateTime.parse("2026-11-04T12:00:00")
        .atZone(DayBoundary.zone).toInstant().toEpochMilli()

    private fun pipeline(client: AgentClient, date: String = "2026-11-04") = AutoMemoPipeline(
        db = db,
        client = client,
        configProvider = { ApiConfig("https://example.com", apiKey = "sk-test", model = "deepseek-chat") },
        clock = { fixtureNow },
        dateProvider = { date },
    )

    private suspend fun seedTwoMessages() {
        val repo = MessageRepository(db)
        val base = fixtureNow
        repo.ingest(IncomingMessage("wechat", "王总", "王总", "王总", "IN", "text", "2026-11-05T15:00:00+08:00 开会，记得带合同", base - 60_000))
        repo.ingest(IncomingMessage("wechat", "家人群", "家人群", "妈妈", "IN", "text", "周末回家吃饭", base - 30_000, isGroup = true))
    }

    private suspend fun message(
        key: String, text: String, peer: String = "课程联系人", type: String = "text",
        ts: Long = fixtureNow, source: String = "notification",
    ): Long {
        if (db.messageDao().conversation(peer) == null) {
            db.messageDao().upsertConversation(ConversationEntity(peer, name = peer, isGroup = 0))
        }
        return db.messageDao().insert(
            WechatMessageEntity(
                peerId = peer, peerName = peer, sender = peer, direction = "IN", msgType = type, content = text,
                ts = ts, firstTs = ts, lastTs = ts, dedupKey = key, source = source,
            ),
        )
    }

    @Test
    fun `整页噪声后仍能取到待办且不会越过下一批`() = runBlocking {
        db = InfoAgentDatabase.build(context, "automemo-backlog.db")
        db.withTransaction {
            db.messageDao().upsertConversation(ConversationEntity("静音群", muted = 1))
            message("muted", "不应发送的内容", peer = "静音群")
            message("system", "系统通知", type = "system")
            message("folded", "折叠通知", type = "folded")
            db.messageDao().updateRecalled(message("recalled", "已撤回的消息"), 1)
            repeat(135) { message("noise-$it", "领取红包 $it") }
        }
        val first = message("a", "请交作业")
        message("media", "[图片]")
        val second = message("b", "请领取仪器")
        val third = message("c", "请归还图书")
        val client = FakeClient("""{"items":[],"skip":true}""")
        pipeline(client).run(batchLimit = 2)
        assertEquals(1, client.calls)
        val prompt = client.prompts.single()
        assertTrue("[#$first]" in prompt && "[#$second]" in prompt && "[#$third]" !in prompt)
        for (hidden in listOf("静音群", "系统通知", "折叠通知", "已撤回", "领取红包", "[图片]")) {
            assertTrue(hidden !in prompt)
        }
        pipeline(client).run(batchLimit = 2)
        assertEquals(2, client.calls)
        assertTrue("[#$third]" in client.prompts.last() && "[#$second]" !in client.prompts.last())
        pipeline(client).run()
        assertEquals(2, client.calls)
    }

    @Test
    fun `两个入口并发只请求一次且取消后立即可重试`() = runBlocking {
        db = InfoAgentDatabase.build(context, "automemo-lock.db")
        seedTwoMessages()
        val started = CompletableDeferred<Unit>()
        val first = FakeClient("""{"items":[]}""")
        first.beforeReply = {
            started.complete(Unit)
            kotlinx.coroutines.awaitCancellation()
        }
        val second = FakeClient("""{"items":[]}""")
        withTimeout(10_000) {
            val task = launch { pipeline(first).run() }
            started.await()
            try {
                assertEquals(AutoMemoPipeline.Outcome.Busy, pipeline(second).run())
                assertEquals(0, second.calls)
            } finally {
                task.cancelAndJoin()
            }
            assertEquals(null, db.scheduleDao().lock(AgentLockGuard.AUTOMEMO)?.owner)
            pipeline(second).run()
            assertEquals(1, second.calls)
        }
    }

    @Test
    fun `写入来源失败时不会留下残缺的备忘或跳过原消息`() = runBlocking {
        db = InfoAgentDatabase.build(context, "automemo-atomic.db")
        val id = message("a", "请交作业")
        val client = FakeClient("""{"items":[{"title":"交作业","source_msg_ids":[$id]}]}""")
        val sql = db.openHelper.writableDatabase
        sql.execSQL("CREATE TRIGGER fail_source BEFORE INSERT ON memo_source BEGIN SELECT RAISE(ABORT, 'test'); END")
        assertTrue(pipeline(client).run() is AutoMemoPipeline.Outcome.Failed)
        assertTrue(db.memoDao().list("2026-11-04", "TEMP").isEmpty())
        assertEquals(null, db.agentDao().autoMemoProgress())
        sql.execSQL("DROP TRIGGER fail_source")
        assertTrue(pipeline(client).run() is AutoMemoPipeline.Outcome.Created)
        val memo = db.memoDao().list("2026-11-04", "TEMP").single()
        assertEquals(id, db.memoDao().sourcesOfMemo(memo.id).single().msgId)
    }

    @Test
    fun `纯噪声只推进进度且不请求模型不计费`() = runBlocking {
        db = InfoAgentDatabase.build(context, "automemo-noise.db")
        val last = message("a", "点击领取优惠券")
        val client = FakeClient("""{"items":[]}""")
        assertEquals(AutoMemoPipeline.Outcome.Nothing, pipeline(client).run())
        assertEquals(last, db.agentDao().autoMemoProgress())
        assertEquals(0, client.calls)
        assertEquals(null, db.agentDao().budgetOf("2026-11-04", BudgetGuard.USE_AUTO_MEMO))
        message("b", "请到办公室交作业")
        pipeline(client).run()
        assertEquals(1, client.calls)
    }

    @Test
    fun `额度耗尽不跳过消息也不反复创建失败批次`() = runBlocking {
        db = InfoAgentDatabase.build(context, "automemo-limit.db")
        val budget = BudgetGuard(db.agentDao()) { "2026-11-04" }
        repeat(8) { budget.record(BudgetGuard.USE_AUTO_MEMO, 1, 1) }
        val id = message("a", "请提交报告")
        val client = FakeClient("""{"items":[]}""")
        assertTrue(pipeline(client).run() is AutoMemoPipeline.Outcome.Skipped)
        assertEquals(null, db.agentDao().autoMemoProgress())
        assertTrue(db.agentDao().jobsByState("FAILED", 1).isEmpty())
        assertEquals(0, client.calls)
        pipeline(client, "2026-11-05").run()
        assertEquals(1, client.calls)
        assertEquals(id, db.agentDao().autoMemoProgress())
    }

    @Test
    fun `整理期间新消息留到下批且只关联本批有效来源`() = runBlocking {
        db = InfoAgentDatabase.build(context, "automemo-snapshot.db")
        val a = message("a", "请\n交作业")
        val b = message("b", "请在办公室递交")
        val client = FakeClient("""{"items":[{"title":"去办公室交作业","source_msg_ids":[$a,$a,$b]}]}""")
        client.beforeReply = { message("new", "请领取测量仪器") }
        assertTrue(pipeline(client).run() is AutoMemoPipeline.Outcome.Created)
        val memo = db.memoDao().list("2026-11-04", "TEMP").single()
        assertEquals(a, memo.sourceMsgId)
        assertEquals("课程联系人", memo.sourceConv)
        assertEquals(listOf(a, b), db.memoDao().sourcesOfMemo(memo.id).map { it.msgId })
        assertEquals(b, db.agentDao().autoMemoProgress())
        assertTrue(DayBoundary.dayOf(fixtureNow) in client.prompts.single())
        assertTrue("请\\n交作业" in client.prompts.single())
        val next = FakeClient("""{"items":[]}""")
        pipeline(next).run()
        assertTrue("领取测量仪器" in next.prompts.single())
        assertTrue("办公室" !in next.prompts.single())
    }

    @Test
    fun `凭证错误和限流不应让未处理消息进入死信`() = runBlocking {
        db = InfoAgentDatabase.build(context, "automemo-auth.db")
        val id = message("a", "记得交报告")
        val client = FakeClient("""{"items":[]}""")
        for (code in listOf(401, 403, 429)) {
            client.beforeReply = { throw ApiHttpException(code, "HTTP $code") }
            val outcome = pipeline(client).run()
            if (code == 429) assertEquals(AutoMemoPipeline.Outcome.RateLimited, outcome)
            else assertTrue(outcome is AutoMemoPipeline.Outcome.Skipped)
        }
        assertEquals(null, db.agentDao().autoMemoProgress())
        assertTrue(pipeline(client).deadBatches().isEmpty())
        val job = db.agentDao().jobsByState("FAILED", 10).single()
        assertEquals(0, org.json.JSONObject(job.resultJson!!).getInt("attempts"))
        client.beforeReply = {}
        pipeline(client).run()
        assertEquals(4, client.calls)
        assertEquals(id, db.agentDao().autoMemoProgress())
    }

    @Test
    fun `最后一个游标检查之后到的通知需要且只需一个后继`() = runBlocking {
        db = InfoAgentDatabase.build(context, "automemo-late-handoff.db")
        val first = message("first", "第一次实训记得交报告")
        val client = FakeClient("""{"items":[]}""")
        assertEquals(AutoMemoPipeline.Outcome.Nothing, pipeline(client).run())
        assertEquals(first, db.agentDao().autoMemoProgress())
        assertEquals(first, db.messageDao().maxMessageId()) // active worker could now be about to return
        val late = message("last", "请确认最后一份测量报告")
        val running = androidx.work.WorkInfo.State.RUNNING
        val blocked = androidx.work.WorkInfo.State.BLOCKED
        val queued = androidx.work.WorkInfo.State.ENQUEUED
        assertEquals(androidx.work.ExistingWorkPolicy.APPEND_OR_REPLACE,
            AutoMemoWorker.enqueuePolicy(listOf(running)))
        assertEquals(null, AutoMemoWorker.enqueuePolicy(listOf(running, blocked)))
        assertEquals(null, AutoMemoWorker.enqueuePolicy(listOf(queued)))
        assertEquals(androidx.work.ExistingWorkPolicy.KEEP,
            AutoMemoWorker.enqueuePolicy(listOf(androidx.work.WorkInfo.State.SUCCEEDED)))
        assertEquals(AutoMemoPipeline.Outcome.Nothing, pipeline(client).run())
        assertEquals(late, db.agentDao().autoMemoProgress())
        assertEquals(AutoMemoPipeline.Outcome.Nothing, pipeline(client).run())
        assertEquals(2, client.calls)
        val retry = androidx.work.ListenableWorker.Result.retry().javaClass
        val success = androidx.work.ListenableWorker.Result.success().javaClass
        assertTrue("429 有限续跑", (0..2).all {
            AutoMemoWorker.resultFor(AutoMemoPipeline.Outcome.RateLimited, it).javaClass == retry
        })
        assertTrue("耗尽不继续自旋", (3..12).all {
            AutoMemoWorker.resultFor(AutoMemoPipeline.Outcome.RateLimited, it).javaClass == success
        })
        assertTrue(!AutoMemoWorker.shouldContinue(AutoMemoPipeline.Outcome.RateLimited))
        for (reason in listOf("未配置 API", "请检查 API 凭证和权限", "今日自动整理额度已用完")) {
            val skip = AutoMemoPipeline.Outcome.Skipped(reason)
            assertEquals(success, AutoMemoWorker.resultFor(skip, 0).javaClass)
            assertTrue(!AutoMemoWorker.shouldContinue(skip))
        }
    }

    @Test
    fun `抽取事项落为 AI 备忘并标注来源与多来源回跳`() = runBlocking {
        db = InfoAgentDatabase.build(context, "automemo-ok.db")
        seedTwoMessages()
        val msgs = db.messageDao().messagesSince(0, 10)
        val first = msgs.first()
        val payload = """
        {"items":[{"title":"带合同开会","due":"2026-11-05T15:00:00+08:00","urgency":"urgent","source_msg_ids":[${first.id}]}],"skip":false}
        """.trimIndent()
        val client = FakeClient(payload)

        val outcome = pipeline(client).run()
        assertTrue(outcome is AutoMemoPipeline.Outcome.Created)
        assertEquals(1, client.calls)

        val memos = db.memoDao().list("2026-11-04", "TEMP")
        assertEquals(1, memos.size)
        val memo = memos.first()
        assertEquals("AI", memo.origin)
        assertEquals("王总", memo.sourceConv)
        assertEquals("wechat", memo.sourceApp)
        assertEquals(first.id, memo.sourceMsgId)
        assertTrue(memo.assignedTime != null)
        assertEquals(1, db.memoDao().sourcesOfMemo(memo.id).size)

        // 同批次再跑：幂等不重复调用、不重复落库
        val second = pipeline(client).run()
        assertTrue(second is AutoMemoPipeline.Outcome.Skipped || second is AutoMemoPipeline.Outcome.Nothing)
        assertEquals(1, client.calls)
        assertEquals(1, db.memoDao().list("2026-11-04", "TEMP").size)
    }

    @Test
    fun `标题规范化去重避免重复待办`() = runBlocking {
        db = InfoAgentDatabase.build(context, "automemo-dup.db")
        seedTwoMessages()
        // 已存在一条相同语义的手动备忘
        db.memoDao().insert(
            MemoItemEntity(kind = "TEMP", text = "明天下午三点带合同开会！", sortOrder = 1, cycleDate = "2026-11-04", createdAt = 1, updatedAt = 1),
        )
        val id = db.messageDao().messagesSince(0, 10).first().id
        val client = FakeClient(
            """{"items":[{"title":"带合同开会","due":"2026-11-05T15:00:00+08:00","source_msg_ids":[$id]}],"skip":false}""",
        )
        pipeline(client).run()
        // 原有 1 条 + 不新增重复
        assertEquals(1, db.memoDao().list("2026-11-04", "TEMP").size)
    }

    @Test
    fun `无新消息时不调用 API`() = runBlocking {
        db = InfoAgentDatabase.build(context, "automemo-none.db")
        val client = FakeClient("""{"items":[],"skip":true}""")
        val outcome = pipeline(client).run()
        assertTrue(outcome is AutoMemoPipeline.Outcome.Nothing)
        assertEquals(0, client.calls)
    }

    @Test
    fun `响应缺少 items 时按失败处理且不推进水位（A2）`() = runBlocking {
        db = InfoAgentDatabase.build(context, "automemo-noitems.db")
        seedTwoMessages()
        val client = FakeClient("""{"ok":true}""")
        val first = pipeline(client).run()
        assertTrue("缺 items 必须走 Failed", first is AutoMemoPipeline.Outcome.Failed)
        val job = db.agentDao().jobsByState("FAILED", 5).first()
        assertTrue("失败批次不能写 maxMsgId（否则消息永久丢弃）", !job.resultJson.orEmpty().contains("maxMsgId"))
        assertEquals(null, db.agentDao().autoMemoProgress())
        assertEquals("failed", db.agentDao().recentTraces(1).single().parseResult)

        // 再跑一次仍应处理同一批消息，而不是把它们当成已处理
        val second = pipeline(client).run()
        assertTrue(second is AutoMemoPipeline.Outcome.Failed)
        assertEquals(2, client.calls)
    }

    @Test
    fun `同一批连续失败三次后进入死信并推进水位（A3）`() = runBlocking {
        db = InfoAgentDatabase.build(context, "automemo-dead.db")
        seedTwoMessages()
        val client = FakeClient("""{"ok":true}""")
        repeat(3) { pipeline(client).run() }

        val job = db.agentDao().jobsByState("FAILED", 5).first()
        val json = org.json.JSONObject(job.resultJson.orEmpty())
        assertTrue("第 3 次应打 dead 标记", json.optBoolean("dead", false))
        assertTrue("死信必须写 maxMsgId 以推进水位", json.optLong("maxMsgId", 0L) > 0L)

        // 水位已推进：没有新消息时不再调用模型
        val callsBefore = client.calls
        val outcome = pipeline(client).run()
        assertTrue(outcome is AutoMemoPipeline.Outcome.Nothing)
        assertEquals(callsBefore, client.calls)
    }
    // ── 历史消息不应生成过期待办（P0 回归）─────────────────────

    private suspend fun messageAt(key: String, text: String, ts: Long, peer: String = "课程群"): Long =
        db.messageDao().insert(
            WechatMessageEntity(
                peerId = peer, peerName = peer, direction = "IN", msgType = "text",
                content = text, ts = ts, firstTs = ts, lastTs = ts, dedupKey = key,
            ),
        )

    @Test
    fun `六十天前的消息不送模型且游标推进`() = runBlocking {
        db = InfoAgentDatabase.build(context, "automemo-window.db")
        val base = fixtureNow
        val old = messageAt("old", "明天下午三点开会", base - 60L * 24 * 60 * 60 * 1000)
        val client = FakeClient("""{"items":[]}""")
        assertEquals(AutoMemoPipeline.Outcome.Nothing, pipeline(client).run())
        assertEquals("超出时间窗口的消息不应送模型", 0, client.calls)
        assertEquals("游标必须推进，否则每次都会重扫历史", old, db.agentDao().autoMemoProgress())
    }

    @Test
    fun `旧消息与近期消息混合时只送近期的`() = runBlocking {
        db = InfoAgentDatabase.build(context, "automemo-window-mix.db")
        val base = fixtureNow
        val old = messageAt("old", "上周的旧事", base - 30L * 24 * 60 * 60 * 1000)
        val fresh = message("fresh", "明天下午三点请来开会", ts = base - 60_000L)
        val client = FakeClient("""{"items":[]}""")
        pipeline(client).run()
        val prompt = client.prompts.single()
        assertTrue("近期消息要送", "[#$fresh]" in prompt)
        assertTrue("旧消息不能送", "[#$old]" !in prompt)
    }

    @Test
    fun `早于今天的 due 整条丢弃并计入 dropped`() = runBlocking {
        db = InfoAgentDatabase.build(context, "automemo-past-due.db")
        val id = message("a", "2026-11-05T15:00:00+08:00 请来开会")
        val client = FakeClient(
            """{"items":[{"title":"过期事项","due":"2026-09-01T15:00:00+08:00","source_msg_ids":[$id]},""" +
                """{"title":"参加会议","due":"2026-11-05T15:00:00+08:00","source_msg_ids":[$id]}]}""",
        )
        val outcome = pipeline(client).run()
        assertTrue(outcome is AutoMemoPipeline.Outcome.Created)
        val memos = db.memoDao().list("2026-11-04", "TEMP")
        assertEquals("只保留未过期的一条", listOf("参加会议"), memos.map { it.text })
        // due 带显式 +08:00，解析结果是绝对时间；不能用系统时区的 dayRange 去比，
        // 否则 CI（UTC）会差 8 小时。这里按绝对时刻断言。
        assertEquals(
            java.time.OffsetDateTime.parse("2026-11-05T15:00:00+08:00").toInstant().toEpochMilli(),
            memos.single().assignedTime,
        )
        val job = db.agentDao().jobsByState("DONE", 5).single()
        assertEquals(1, org.json.JSONObject(job.resultJson.orEmpty()).optInt("dropped", -1))
    }

    @Test
    fun `提示词带今天日期锚点`() = runBlocking {
        db = InfoAgentDatabase.build(context, "automemo-anchor.db")
        message("a", "明天下午三点请来开会")
        val client = FakeClient("""{"items":[]}""")
        pipeline(client).run()
        val system = client.systemPrompts.single()
        assertTrue("必须告诉模型今天是哪天", "今天是 2026-11-04" in system)
        assertTrue("相对时间要换算", "明天" in system)
        assertTrue("不允许把过期项改为无日期", "过去、转发" in system)
        assertTrue(DayBoundary.zone.id in system)
    }

    @Test
    fun `旧死信只读保留而自动整理仅发送尚未处理的新消息`() = runBlocking {
        db = InfoAgentDatabase.build(context, "automemo-dead-readonly.db")
        val originalId = message("dead-original", "明天下午三点请来开会，带旧批的合同")
        val bad = FakeClient("""{"ok":true}""")
        repeat(3) { pipeline(bad).run() }
        val dead = AutoMemoPipeline.deadBatchesOf(db).single()
        val frozen = db.agentDao().jobById(dead.jobId)
        assertEquals(originalId, db.agentDao().autoMemoProgress())
        assertEquals(3, bad.calls)

        val newId = message("after-dead", "明天下午四点请来开会，带新批的图纸")
        assertEquals(originalId, db.agentDao().autoMemoProgress())
        assertEquals(frozen, db.agentDao().jobById(dead.jobId))

        val good = FakeClient("""{"items":[]}""")
        assertEquals(AutoMemoPipeline.Outcome.Nothing, pipeline(good).run())
        assertEquals(1, good.calls)
        assertTrue("[#$newId]" in good.prompts.single())
        assertFalse("[#$originalId]" in good.prompts.single())
        assertEquals(newId, db.agentDao().autoMemoProgress())
        assertEquals(frozen, db.agentDao().jobById(dead.jobId))
    }

    @Test
    fun `启动补回待整理不会抹掉手工事项的过期时间`() = runBlocking {
        db = InfoAgentDatabase.build(context, "automemo-cleanup.db")
        val today = "2026-11-04"
        val todayStart = DayBoundary.dayRange(today)[0]
        val past = db.memoDao().insert(
            MemoItemEntity(
                kind = "TEMP", text = "六十天前的旧事", sortOrder = 1, cycleDate = today,
                assignedTime = todayStart - 60L * 24 * 60 * 60 * 1000, createdAt = 0, updatedAt = 0,
            ),
        )
        val upcoming = db.memoDao().insert(
            MemoItemEntity(
                kind = "TEMP", text = "明天开会", sortOrder = 2, cycleDate = today,
                assignedTime = todayStart + 3L * 60 * 60 * 1000, createdAt = 0, updatedAt = 0,
            ),
        )
        var requestCount = 0
        com.infoagent.recoverPendingAutoMemo(db) { requestCount++ }
        assertEquals(0, requestCount)
        val pending = message("startup-missing", "请提交签到记录")
        com.infoagent.recoverPendingAutoMemo(db) { requestCount++ }
        assertEquals(1, requestCount)
        db.agentDao().advanceAutoMemoProgress(pending)
        com.infoagent.recoverPendingAutoMemo(db) { requestCount++ }
        assertEquals(1, requestCount)
        assertEquals("冷启动保留手工事项原设时间",
            todayStart - 60L * 24 * 60 * 60 * 1000, db.memoDao().byId(past)?.assignedTime)
        assertEquals(
            "未来的提醒时间不能动",
            todayStart + 3L * 60 * 60 * 1000,
            db.memoDao().byId(upcoming)?.assignedTime,
        )
    }

    @Test fun missingOrForeignSourcesNeverCreateTasks() = runBlocking {
        db = InfoAgentDatabase.build(context, "automemo-no-evidence.db")
        seedTwoMessages()
        val client = FakeClient("""{"items":[{"title":"无来源","source_msg_ids":[]},{"title":"错误来源","source_msg_ids":[99999]}]}""")
        pipeline(client).run()
        assertEquals(1, client.calls)
        assertTrue(db.memoDao().list("2026-11-04", "TEMP").isEmpty())
    }
    @Test
    fun exactRelativeDeadlineSurvivesButGuessedAndConflictingItemsAreNotCreated() = runBlocking {
        db = InfoAgentDatabase.build(context, "automemo-grounded-due.db")
        val zone = DayBoundary.zone
        val now = java.time.LocalDateTime.parse("2026-11-04T12:00:00").atZone(zone)
        val repo = MessageRepository(db)
        suspend fun add(peer: String, body: String): Long {
            repo.ingest(IncomingMessage("wechat", peer, peer, peer, "IN", "text", body, now.toInstant().toEpochMilli()))
            return requireNotNull(db.messageDao().maxMessageId())
        }
        val exact = add("甲", "明天下午三点请交作业")
        val vague = add("乙", "有空把合同发我")
        val conflict = add("丙", "明天下午四点请带仪器")
        val due = now.plusDays(1).withHour(15).toOffsetDateTime()
        val client = FakeClient("""{"items":[
            {"title":"晚上六点交作业","due":"$due","source_msg_ids":[$exact]},
            {"title":"交作业","due":"$due","source_msg_ids":[$exact,$exact]},
            {"title":"寄合同","due":"$due","source_msg_ids":[$vague]},
            {"title":"带仪器","due":"$due","source_msg_ids":[$conflict]}
        ]}""")
        val run = AutoMemoPipeline(db, client, { ApiConfig("https://unused.invalid", apiKey = "fake", model = "fake") },
            { now.toInstant().toEpochMilli() }, { "2026-11-04" })
        assertTrue(run.run() is AutoMemoPipeline.Outcome.Created)
        val tasks = db.memoDao().list("2026-11-04", "TEMP").associateBy { it.text }
        assertEquals(due.toInstant().toEpochMilli(), tasks.getValue("交作业").assignedTime)
        assertEquals(setOf("交作业"), tasks.keys)
        assertEquals(1, db.memoDao().sourcesOfMemo(tasks.getValue("交作业").id).size)
        assertEquals(exact, tasks.getValue("交作业").sourceMsgId)
        assertEquals(AutoMemoPipeline.Outcome.Nothing, run.run())
        assertEquals(1, client.calls)
    }

    @Test
    fun mutedBeforePromptAndMutedOrRecalledInFlightCannotCreateMemo() = runBlocking {
        db = InfoAgentDatabase.build(context, "automemo-revalidate.db")
        db.messageDao().upsertConversation(ConversationEntity("已静音", muted = 1))
        message("mute-before", "排除暗号", "已静音")
        val mute = message("mute-after", "请交作业", "稍后静音")
        val recalled = message("recall-after", "请还仪器", "稍后撤回")
        val client = FakeClient("""{"items":[
            {"title":"交作业","source_msg_ids":[$mute]},
            {"title":"还仪器","source_msg_ids":[$recalled]}
        ]}""")
        client.beforeReply = {
            db.messageDao().upsertConversation(ConversationEntity("稍后静音", muted = 1))
            db.messageDao().updateRecalled(recalled, 1)
        }
        assertEquals(AutoMemoPipeline.Outcome.Nothing, pipeline(client).run())
        assertEquals(1, client.calls)
        assertTrue("排除暗号" !in client.prompts.single())
        assertTrue(db.memoDao().list("2026-11-04", "TEMP").isEmpty())
    }

    @Test
    fun staleAndForwardedChronologyNeverReachModelWhileExplicitCurrentActionCreatesMemo() = runBlocking {
        db = InfoAgentDatabase.build(context, "automemo-chronology.db")
        val ids = listOf(
            messageAt("old-undated", "请把表格发给我", fixtureNow - 86_400_000),
            messageAt("old-relative", "明天下午三点请交记录", fixtureNow - 86_400_000),
            message("forward", "转发聊天记录：明天下午三点请交稿"),
            message("same-day-past", "今天上午十点提交报告"),
            message("old-explicit", "2026-09-01T10:00:00+08:00 集合"),
            message("unresolved", "改天带工具"),
            message("future-record", "请归档", ts = fixtureNow + 60_000),
        )
        val good = message("clear", "请发测量原始记录")
        val client = FakeClient("""{"items":[
            {"title":"跨批引用","source_msg_ids":[$good,${ids.first()}]},
            {"title":"明天发记录","source_msg_ids":[$good]},
            {"title":"发送测量记录","source_msg_ids":[$good]}
        ]}""")
        assertTrue(pipeline(client).run() is AutoMemoPipeline.Outcome.Created)
        assertTrue(ids.none { "[#$it]" in client.prompts.single() })
        val memo = db.memoDao().list("2026-11-04", "TEMP").single()
        assertEquals("发送测量记录", memo.text)
        assertEquals(null, memo.assignedTime)
        assertEquals("AI", memo.origin)
        assertEquals(good, db.memoDao().sourcesOfMemo(memo.id).single().msgId)
    }

    @Test
    fun importingATranscriptDoesNotOptItInToAutomaticModelRequests() = runBlocking {
        db = InfoAgentDatabase.build(context, "automemo-paste-anchor.db")
        val rel = message("paste-relative", "明天下午三点交表", source = "paste")
        val plain = message("paste-unknown", "请去归档", source = "paste")
        val stale = message("paste-stale", "2026年11月2日 15:00 还仪器", source = "paste")
        val uncertainZone = message("paste-local-zone", "2026年11月5日 15:30 UTC 集合", source = "paste")
        val valid = message("paste-dated", "2026年11月5日 15:30 请归还工具", source = "paste")
        val client = FakeClient("""{"items":[]}""")
        assertEquals(AutoMemoPipeline.Outcome.Nothing, pipeline(client).run())
        assertEquals(0, client.calls)
        assertEquals(valid, db.agentDao().autoMemoProgress())
        assertTrue(db.memoDao().list("2026-11-04", "TEMP").isEmpty())
        assertEquals(setOf(rel, plain, stale, uncertainZone, valid),
            db.messageDao().byIds(listOf(rel, plain, stale, uncertainZone, valid)).map { it.id }.toSet())
    }

    @Test
    fun groupChatterAndOtherAssigneesNeverReachAutoMemoEvenIfMentionedByModel() = runBlocking {
        db = InfoAgentDatabase.build(context, "automemo-owner-group.db")
        val peer = "实训会话"
        db.messageDao().upsertConversation(ConversationEntity(peer, isGroup = 1))
        val omitted = listOf(
            message("group-chatter", "这个表看着怪怪的，可以吗？", peer),
            message("other-owner", "请小王提交测量记录", peer),
            message("other-ping", "@小王 麻烦你确认表格", peer),
            message("group-info", "我们已经发过测量记录了", peer),
        )
        val public = message("public-group", "@所有人 请提交实训作业", peer)
        val genuine = message("direct-action", "请把测量原始记录发给我", "直接会话")
        val client = FakeClient("""{"items":[
            {"title":"提交测量记录","source_msg_ids":[${omitted[1]}]},
            {"title":"发送测量原始记录","source_msg_ids":[$genuine]}
        ]}""")
        assertTrue(pipeline(client).run() is AutoMemoPipeline.Outcome.Created)
        assertEquals(1, client.calls)
        assertTrue((omitted + public).none { "[#$it]" in client.prompts.single() })
        val memo = db.memoDao().list("2026-11-04", "TEMP").single()
        assertEquals("发送测量原始记录", memo.text)
        assertEquals(genuine, db.memoDao().sourcesOfMemo(memo.id).single().msgId)
    }

    @Test
    fun switchingToGroupWhileModelRunsRevalidatesOwnerBeforeSaving() = runBlocking {
        db = InfoAgentDatabase.build(context, "automemo-owner-live.db")
        val peer = "会话"
        db.messageDao().upsertConversation(ConversationEntity(peer, isGroup = 0))
        val id = message("new-group", "请把测量原始记录发给我", peer)
        val client = FakeClient("""{"items":[{"title":"发送测量原始记录","source_msg_ids":[$id]}]}""")
        client.beforeReply = { db.messageDao().upsertConversation(ConversationEntity(peer, isGroup = 1)) }
        assertEquals(AutoMemoPipeline.Outcome.Nothing, pipeline(client).run())
        assertEquals(1, client.calls)
        assertTrue("[#$id]" in client.prompts.single())
        assertTrue(db.memoDao().list("2026-11-04", "TEMP").isEmpty())
        assertEquals(id, db.agentDao().autoMemoProgress())
    }

    @Test
    fun textualGroupAddressAndUnknownConversationDoNotLeaveTheDevice() = runBlocking {
        db = InfoAgentDatabase.build(context, "automemo-owner-confirmed-group.db")
        db.messageDao().upsertConversation(ConversationEntity("课程群", isGroup = 1))
        val forged = message("group-personal", "[有人@我] 请把测量原始记录发给我", peer = "课程群")
        val unknown = messageAt("unconfirmed-direct", "请把仪器借用单发给我", fixtureNow, "未认出会话")
        val client = FakeClient("""{"items":[{"title":"发送测量原始记录","source_msg_ids":[$forged]}]}""")
        assertEquals(AutoMemoPipeline.Outcome.Nothing, pipeline(client).run())
        assertEquals(0, client.calls)
        assertEquals(unknown, db.agentDao().autoMemoProgress())
        assertEquals(setOf(forged, unknown), db.messageDao().byIds(listOf(forged, unknown)).map { it.id }.toSet())
        assertTrue(db.memoDao().list("2026-11-04", "TEMP").isEmpty())
    }

    @Test
    fun ignoredChatsAreOmittedBeforeSendingAndNewIgnorePreventsSavingTheProposal() = runBlocking {
        db = InfoAgentDatabase.build(context, "automemo-ignore-evidence.db")
        suspend fun ignore(peer: String) = db.messageDao().insertWatchRule(
            WatchRuleEntity(ruleType = "PEER", value = peer, action = "IGNORE", createdAt = fixtureNow),
        )
        val before = message("ignore-old", "麻烦你确认旧实训报告", "忽略联系人")
        val during = message("ignore-late", "请把实训表发给我", "稍后忽略联系人")
        val allowed = message("ordinary", "记得把测量报告发给我", "保留联系人")
        ignore("忽略联系人")
        val client = FakeClient("""{"items":[{"title":"发送实训表","source_msg_ids":[$during]},
            {"title":"发送测量报告","source_msg_ids":[$allowed]}]}""")
        client.beforeReply = { ignore("稍后忽略联系人") }
        assertTrue(pipeline(client).run() is AutoMemoPipeline.Outcome.Created)
        assertTrue("[#$before]" !in client.prompts.single())
        assertTrue("[#$during]" in client.prompts.single())
        assertEquals("发送测量报告", db.memoDao().list("2026-11-04", "TEMP").single().text)
        assertEquals(3, db.messageDao().byIds(listOf(before, during, allowed)).size)
    }
    @Test
    fun recalledAfterPromptSelectionIsNeverDisclosedAndLiveNeighborIsNotLost() = runBlocking {
        db = InfoAgentDatabase.build(context, "automemo-recall-before-dispatch.db")
        val recalled = message("preflight-recalled", "麻烦你今天15:30前发送旧图纸", "待撤回联系人")
        val other = message("preflight-valid", "请把测量报告发给我", "仍有效联系人")
        val fake = FakeClient("""{"items":[{"title":"发送测量报告","source_msg_ids":[$other]}]}""")
        var configReads = 0
        val pipeline = AutoMemoPipeline(db, fake, {
            if (++configReads == 2) db.messageDao().updateRecalled(recalled, 1)
            ApiConfig("https://fixture.invalid", apiKey = "fixture", model = "fixture")
        }, clock = { fixtureNow }, dateProvider = { "2026-11-04" })
        val cursor = db.agentDao().autoMemoProgress()
        assertEquals(AutoMemoPipeline.Outcome.Busy, pipeline.run())
        assertEquals(0, fake.calls)
        assertEquals(cursor, db.agentDao().autoMemoProgress())
        assertTrue(db.memoDao().list("2026-11-04", "TEMP").isEmpty())
        assertTrue(pipeline.run() is AutoMemoPipeline.Outcome.Created)
        assertEquals(1, fake.calls)
        assertFalse(fake.prompts.single().contains("[#$recalled]"))
        assertTrue(fake.prompts.single().contains("[#$other]"))
    }

    @Test
    fun compatibilityRerequestMustNotDiscloseNewlyMutedOrExpiredSources() = runBlocking {
        db = InfoAgentDatabase.build(context, "automemo-compatible-expiry.db")
        val expired = message("compat-expired", "记得今天中午12:01前发给我旧测量表", "即将到期联系人")
        val muted = message("compat-muted", "请把模型图纸发给我", "即将暂停联系人")
        val other = message("compat-valid", "请把实训报告发给我", "保留联系人")
        var now = fixtureNow
        val prompts = mutableListOf<String>()
        val intercepted = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val buffer = Buffer()
            requireNotNull(request.body).writeTo(buffer)
            prompts.add(buffer.readUtf8())
            val status = if (prompts.size == 1) {
                runBlocking {
                    db.messageDao().insertWatchRule(WatchRuleEntity(
                        ruleType = "PEER", value = "即将暂停联系人", action = "IGNORE", createdAt = now,
                    ))
                }
                now += 120_000
                400
            } else 200
            val text = if (status == 400) """{"error":"unsupported response_format"}"""
                else """{"choices":[{"message":{"content":"{\"items\":[]}"}}]}"""
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(status)
                .message("intercepted").body(text.toResponseBody("application/json".toMediaType())).build()
        }.build()
        val pipeline = AutoMemoPipeline(db, OpenAiCompatibleClient(intercepted, transportRetry = false),
            { ApiConfig("https://fixture.invalid", apiKey = "fixture", model = "fixture") },
            clock = { now }, dateProvider = { "2026-11-04" })
        val cursor = db.agentDao().autoMemoProgress()
        assertEquals(AutoMemoPipeline.Outcome.Busy, pipeline.run())
        assertEquals(1, prompts.size)
        assertTrue(prompts.single().contains("[#$expired]"))
        assertTrue(prompts.single().contains("[#$muted]"))
        assertEquals(cursor, db.agentDao().autoMemoProgress())
        assertEquals(AutoMemoPipeline.Outcome.Nothing, pipeline.run())
        assertEquals(2, prompts.size)
        assertFalse(prompts.last().contains("[#$expired]"))
        assertFalse(prompts.last().contains("[#$muted]"))
        assertTrue(prompts.last().contains("[#$other]"))
    }

    @Test
    fun pauseBeforeDispatchPreservesCursorAndAllowsResume() = runBlocking {
        db = InfoAgentDatabase.build(context, "automemo-paused-before-dispatch.db")
        message("pause-fixture", "请把测量报告发给我")
        val fake = FakeClient("""{"items":[]}""")
        var checks = 0
        var resume = false
        val guarded = AutoMemoPipeline(db, fake,
            { ApiConfig("https://fixture.invalid", apiKey = "fixture", model = "fixture") },
            clock = { fixtureNow }, dateProvider = { "2026-11-04" },
            isPaused = { !resume && ++checks >= 4 })
        val cursor = db.agentDao().autoMemoProgress()
        assertEquals(AutoMemoPipeline.Outcome.Skipped(AutoMemoPause.Reason), guarded.run())
        assertEquals("entered the immediate pre-dispatch pause check", 4, checks)
        assertEquals(0, fake.calls)
        assertEquals(cursor, db.agentDao().autoMemoProgress())
        resume = true
        guarded.run()
        assertEquals(1, fake.calls)
    }

    @Test
    fun pausedAfterNotificationIntakeDoesNotReadConfigAndSurvivesNewPipeline() = runBlocking {
        db = InfoAgentDatabase.build(context, "automemo-pause-reopen-pipeline.db")
        message("pending-notification", "请把测量报告发给我")
        val fake = FakeClient("""{"items":[]}""")
        fun restarted() = AutoMemoPipeline(db, fake, { error("paused must not read config") },
            isPaused = { true })
        val cursor = db.agentDao().autoMemoProgress()
        repeat(2) {
            assertEquals(AutoMemoPipeline.Outcome.Skipped(AutoMemoPause.Reason), restarted().run())
        }
        assertEquals(0, fake.calls)
        assertEquals(cursor, db.agentDao().autoMemoProgress())
    }
}
