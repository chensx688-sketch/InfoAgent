package com.infoagent.agent

import android.content.Context
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import com.infoagent.data.db.ConversationEntity
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.MemoItemEntity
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
import org.junit.After
import org.junit.Assert.assertEquals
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

    private fun pipeline(client: AgentClient, date: String = "2026-11-04") = AutoMemoPipeline(
        db = db,
        client = client,
        configProvider = { ApiConfig("https://example.com", apiKey = "sk-test", model = "deepseek-chat") },
        clock = { 1_791_000_000_000L },
        dateProvider = { date },
    )

    private suspend fun seedTwoMessages() {
        val repo = MessageRepository(db)
        val base = 1_791_000_000_000L
        repo.ingest(IncomingMessage("wechat", "王总", "王总", "王总", "IN", "text", "明天下午三点开会，记得带合同", base - 60_000))
        repo.ingest(IncomingMessage("wechat", "家人群", "家人群", "妈妈", "IN", "text", "周末回家吃饭", base - 30_000, isGroup = true))
    }

    private suspend fun message(key: String, text: String, peer: String = "课程群", type: String = "text"): Long {
        val ts = 1_791_000_000_000L
        return db.messageDao().insert(
            WechatMessageEntity(
                peerId = peer, peerName = peer, direction = "IN", msgType = type, content = text,
                ts = ts, firstTs = ts, lastTs = ts, dedupKey = key,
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
        val first = message("a", "明天交作业")
        message("media", "[图片]")
        val second = message("b", "下午领仪器")
        val third = message("c", "晚上还书")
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
        val id = message("a", "明天交作业")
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
        message("b", "到办公室交作业")
        pipeline(client).run()
        assertEquals(1, client.calls)
    }

    @Test
    fun `额度耗尽不跳过消息也不反复创建失败批次`() = runBlocking {
        db = InfoAgentDatabase.build(context, "automemo-limit.db")
        val budget = BudgetGuard(db.agentDao()) { "2026-11-04" }
        repeat(8) { budget.record(BudgetGuard.USE_AUTO_MEMO, 1, 1) }
        val id = message("a", "提交报告")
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
        val a = message("a", "明天下午三点\n交作业")
        val b = message("b", "地点在办公室")
        val client = FakeClient("""{"items":[{"title":"去办公室交作业","source_msg_ids":[999,$a,$a,$b]}]}""")
        client.beforeReply = { message("new", "领取测量仪器") }
        assertTrue(pipeline(client).run() is AutoMemoPipeline.Outcome.Created)
        val memo = db.memoDao().list("2026-11-04", "TEMP").single()
        assertEquals(a, memo.sourceMsgId)
        assertEquals("课程群", memo.sourceConv)
        assertEquals(listOf(a, b), db.memoDao().sourcesOfMemo(memo.id).map { it.msgId })
        assertEquals(b, db.agentDao().autoMemoProgress())
        assertTrue(DayBoundary.dayOf(1_791_000_000_000L) in client.prompts.single())
        assertTrue("明天下午三点\\n交作业" in client.prompts.single())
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
            pipeline(client).run()
        }
        assertEquals(null, db.agentDao().autoMemoProgress())
        client.beforeReply = {}
        pipeline(client).run()
        assertEquals(4, client.calls)
        assertEquals(id, db.agentDao().autoMemoProgress())
    }

    @Test
    fun `抽取事项落为 AI 备忘并标注来源与多来源回跳`() = runBlocking {
        db = InfoAgentDatabase.build(context, "automemo-ok.db")
        seedTwoMessages()
        val msgs = db.messageDao().messagesSince(0, 10)
        val first = msgs.first()
        val payload = """
        {"items":[{"title":"明天下午三点带合同开会","due":"2026-11-05T15:00:00+08:00","urgency":"urgent","source_msg_ids":[${first.id}]}],"skip":false}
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
        val client = FakeClient(
            """{"items":[{"title":"明天下午三点带合同开会","source_msg_ids":[]}],"skip":false}""",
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
        val base = 1_791_000_000_000L
        val old = messageAt("old", "明天下午三点开会", base - 60L * 24 * 60 * 60 * 1000)
        val client = FakeClient("""{"items":[]}""")
        assertEquals(AutoMemoPipeline.Outcome.Nothing, pipeline(client).run())
        assertEquals("超出时间窗口的消息不应送模型", 0, client.calls)
        assertEquals("游标必须推进，否则每次都会重扫历史", old, db.agentDao().autoMemoProgress())
    }

    @Test
    fun `旧消息与近期消息混合时只送近期的`() = runBlocking {
        db = InfoAgentDatabase.build(context, "automemo-window-mix.db")
        val base = 1_791_000_000_000L
        val old = messageAt("old", "上周的旧事", base - 30L * 24 * 60 * 60 * 1000)
        val fresh = messageAt("fresh", "明天下午三点开会", base - 60_000L)
        val client = FakeClient("""{"items":[]}""")
        pipeline(client).run()
        val prompt = client.prompts.single()
        assertTrue("近期消息要送", "[#$fresh]" in prompt)
        assertTrue("旧消息不能送", "[#$old]" !in prompt)
    }

    @Test
    fun `早于今天的 due 整条丢弃并计入 dropped`() = runBlocking {
        db = InfoAgentDatabase.build(context, "automemo-past-due.db")
        val id = message("a", "九月那次开会改到十月")
        val client = FakeClient(
            """{"items":[{"title":"过期事项","due":"2026-09-01T15:00:00+08:00","source_msg_ids":[$id]},""" +
                """{"title":"明天开会","due":"2026-11-05T15:00:00+08:00","source_msg_ids":[$id]}]}""",
        )
        val outcome = pipeline(client).run()
        assertTrue(outcome is AutoMemoPipeline.Outcome.Created)
        val memos = db.memoDao().list("2026-11-04", "TEMP")
        assertEquals("只保留未过期的一条", listOf("明天开会"), memos.map { it.text })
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
        message("a", "明天下午三点开会")
        val client = FakeClient("""{"items":[]}""")
        pipeline(client).run()
        val system = client.systemPrompts.single()
        assertTrue("必须告诉模型今天是哪天", "今天是 2026-11-04" in system)
        assertTrue("相对时间要换算", "明天" in system)
        assertTrue("不允许输出过去的 due", "早于今天" in system)
    }

    @Test
    fun `死信批次可列出并重试`() = runBlocking {
        db = InfoAgentDatabase.build(context, "automemo-retry.db")
        seedTwoMessages()
        val bad = FakeClient("""{"ok":true}""")
        repeat(3) { pipeline(bad).run() }

        val dead = pipeline(bad).deadBatches()
        assertEquals(1, dead.size)
        assertTrue("要能定位批次起点", dead.single().fromMsgId >= 0L)

        assertTrue("重试应成功", pipeline(bad).retryDead(dead.single().jobId))
        assertTrue("重试后不再算死信", pipeline(bad).deadBatches().isEmpty())

        val good = FakeClient("""{"items":[]}""")
        val outcome = pipeline(good).run()
        assertTrue("重试后应重新请求模型", outcome !is AutoMemoPipeline.Outcome.Failed)
        assertEquals(1, good.calls)
    }
    @Test
    fun `启动清理只抹掉过去的临时提醒时间`() = runBlocking {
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
        val cleared = db.memoDao().clearPastTempTimes(todayStart, 1L)
        assertEquals(1, cleared)
        assertEquals("过期项只抹时间、保留事项", null, db.memoDao().byId(past)?.assignedTime)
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
}



