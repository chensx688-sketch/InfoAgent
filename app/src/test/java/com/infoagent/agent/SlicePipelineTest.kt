package com.infoagent.agent

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.repo.IncomingMessage
import com.infoagent.data.repo.MessageRepository
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

/**
 * v3 时间轴验收：片段首尾相接、间隔不足 5 分钟跳过、seq 递增。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class SlicePipelineTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var db: InfoAgentDatabase
    private var now: Long = java.time.LocalDate.parse("2026-11-04")
        .atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli() + 10 * 3_600_000L

    private class FakeClient(var payload: String) : AgentClient {
        var calls = 0
        var lastPrompt: String = ""
        /** 只看 user 消息：system 提示词里也提到「外部信息」，不能拿整串判断 */
        var lastUserPrompt: String = ""
        override suspend fun complete(
            config: ApiConfig,
            messages: List<ChatMessage>,
            onDelta: ((String) -> Unit)?,
        ): ChatResult {
            calls++
            lastPrompt = messages.joinToString("\n") { it.content }
            lastUserPrompt = messages.filter { it.role == "user" }.joinToString("\n") { it.content }
            return ChatResult(payload, tokensIn = 80, tokensOut = 40)
        }

        override fun cancel() {}
    }

    private val payload = """
        {"window":"MANUAL","generated_at":"2026-11-04T10:00:00+08:00",
         "wechat_points":[{"conv":"王总","point":"下午三点开会","key_time":"15:00"}],
         "memo_status":{"done":0,"pending_daily":[],"pending_temp":[]},
         "plan":{"timeline":[]},"recommendations":[],"tomorrow":null,"risks":[]}
    """.trimIndent()

    @After
    fun close() {
        if (::db.isInitialized) db.close()
    }

    private fun pipeline(client: AgentClient): BriefingPipeline = BriefingPipeline(
        db = db,
        client = client,
        configProvider = { ApiConfig(baseUrl = "https://example.com", apiKey = "sk-test", model = "m") },
        clock = { now },
        dateProvider = { "2026-11-04" },
    )

    private fun localTime(date: String, hour: Int, minute: Int): Long =
        java.time.LocalDate.parse(date).atTime(hour, minute)
            .atZone(com.infoagent.data.util.DayBoundary.zone).toInstant().toEpochMilli()

    @Test
    fun firstScheduledMorningUsesPreviousEveningAndPinnedCutoff() = runBlocking {
        db = InfoAgentDatabase.build(context, "slice-overnight-scheduled.db")
        val yesterday = "2026-11-03"
        val today = "2026-11-04"
        val yesterdayClose = localTime(yesterday, 22, 0)
        val morning = localTime(today, 10, 0)
        now = localTime(today, 11, 0) // delayed real execution; schedule still ends at 10:00
        val dao = db.briefSliceDao()
        dao.insert(com.infoagent.data.db.BriefSliceEntity(
            bizDate = yesterday, seq = 1, trigger = "EVENING",
            fromTs = localTime(yesterday, 13, 30), toTs = yesterdayClose,
            state = "OK", createdAt = yesterdayClose,
        ))
        val repo = MessageRepository(db)
        suspend fun ingest(text: String, ts: Long) = repo.ingest(IncomingMessage(
            "wechat", "实训同学", "实训同学", "实训同学", "IN", "text", text, ts,
        ))
        val oldEndpoint = "请提交边界标本甲"
        val overnight = "请提交夜间测量记录乙"
        val early = "请发送晨间测量记录丙"
        val afterCut = "请确认档期之后记录丁"
        ingest(oldEndpoint, yesterdayClose)
        ingest(overnight, localTime(yesterday, 23, 30))
        ingest(early, localTime(today, 8, 30))
        ingest(afterCut, localTime(today, 10, 1))
        val client = FakeClient(payload)
        val result = pipeline(client).generateSlice(
            "MORNING", historicalUpperBoundTs = morning, scheduledBizDate = today,
        )
        assertEquals("OK", result.state)
        assertEquals(yesterdayClose + 1L, result.fromTs)
        assertEquals(morning, result.toTs)
        assertTrue(overnight in client.lastUserPrompt)
        assertTrue(early in client.lastUserPrompt)
        assertTrue(oldEndpoint !in client.lastUserPrompt)
        assertTrue(afterCut !in client.lastUserPrompt)
    }

    @Test
    fun firstManualSliceIncludesOvernightButDoesNotRepeatPreviousAttempt() = runBlocking {
        db = InfoAgentDatabase.build(context, "slice-overnight-manual.db")
        val yesterday = "2026-11-03"
        val today = "2026-11-04"
        val priorAttemptEnd = localTime(yesterday, 23, 0)
        now = localTime(today, 8, 55)
        db.briefSliceDao().insert(com.infoagent.data.db.BriefSliceEntity(
            bizDate = yesterday, seq = 1, trigger = "MANUAL",
            fromTs = localTime(yesterday, 21, 0), toTs = priorAttemptEnd,
            state = "FAILED", createdAt = priorAttemptEnd,
        ))
        val repo = MessageRepository(db)
        suspend fun ingest(text: String, ts: Long) = repo.ingest(IncomingMessage(
            "wechat", "实训同学", "实训同学", "实训同学", "IN", "text", text, ts,
        ))
        val uncertainPrior = "请发送旧请求范围的记录甲"
        val overnight = "请发送新夜间测量记录乙"
        val early = "请发送晨间测量记录丙"
        ingest(uncertainPrior, localTime(yesterday, 22, 45))
        ingest(overnight, localTime(yesterday, 23, 30))
        ingest(early, localTime(today, 8, 30))
        val client = FakeClient(payload)
        val pipe = pipeline(client)
        val first = pipe.generateSlice("MANUAL", force = true)
        assertEquals("OK", first.state)
        assertEquals(priorAttemptEnd + 1L, first.fromTs)
        assertTrue(overnight in client.lastUserPrompt)
        assertTrue(early in client.lastUserPrompt)
        assertTrue(uncertainPrior !in client.lastUserPrompt)
        val before = client.calls
        now = localTime(today, 10, 0)
        pipe.generateSlice("MORNING", historicalUpperBoundTs = now, scheduledBizDate = today)
        assertEquals(before, client.calls)
    }

    @Test
    fun morningWindowUsesLocalWallClockThroughSpringDst() {
        val zone = java.time.ZoneId.of("Europe/Berlin")
        val range = BriefingPipeline.range("MORNING", "2026-03-29", 0L, zone = zone)
        assertEquals(
            java.time.ZonedDateTime.parse("2026-03-28T22:00:00+01:00[Europe/Berlin]").toInstant().toEpochMilli(),
            range[0],
        )
        assertEquals(
            java.time.ZonedDateTime.parse("2026-03-29T10:00:00+02:00[Europe/Berlin]").toInstant().toEpochMilli(),
            range[1],
        )
    }

    @Test
    fun historicalCatchUpDefersFutureRowsWithoutLosingOutOfOrderIds() = runBlocking {
        db = InfoAgentDatabase.build(context, "slice-historical-bound.db")
        val expected = now
        now = expected - 3_600_000L
        seed()
        val client = FakeClient(payload)
        val pipe = pipeline(client)
        assertEquals("OK", pipe.generateSlice("MANUAL", force = true).state)

        val repo = MessageRepository(db)
        suspend fun ingest(text: String, ts: Long) {
            repo.ingest(IncomingMessage("wechat", "王总", "王总", "王总", "IN", "text", text, ts))
        }
        val eligible = "历史片段：你能不能在九点开会前把文件发给我？"
        val future = "次日片段：你能不能在下午开会前带上文件？"
        val late = "补到的旧通知：你能不能在上午开会前带上文件？"
        ingest(eligible, expected - 10_000L)
        ingest(future, expected + 86_400_000L)
        ingest(late, expected - 7_200_000L)
        now = expected

        val historical = pipe.generateSlice("MORNING", force = true, historicalUpperBoundTs = expected)
        assertEquals("OK", historical.state)
        assertTrue(eligible in client.lastUserPrompt)
        assertTrue(future !in client.lastUserPrompt)
        assertTrue(late !in client.lastUserPrompt)

        now = expected + 86_400_000L
        assertEquals("OK", pipe.generateSlice("MANUAL", force = true).state)
        assertTrue(future in client.lastUserPrompt)
        assertTrue(late in client.lastUserPrompt)
    }

    @Test
    fun historicalContentDateDoesNotUsePastDaysRequestBudget() = runBlocking {
        db = InfoAgentDatabase.build(context, "slice-historical-budget.db")
        val today = "2026-11-04"
        val yesterday = "2026-11-03"
        val expected = com.infoagent.data.util.DayBoundary.dayRange(yesterday)[0] + 10 * 3_600_000L
        MessageRepository(db).ingest(IncomingMessage(
            "wechat", "合成会话", "合成会话", "合成会话", "IN", "text", "记得交测量手簿", expected - 1000L,
        ))
        val dao = db.agentDao()
        dao.ensureBudget(today, BudgetGuard.USE_BRIEF)
        repeat(3) { dao.addBudgetUsage(today, BudgetGuard.USE_BRIEF, 0, 0, 0.0) }
        val client = FakeClient(payload)
        val run = pipeline(client).generateSlice("MORNING", force = true,
            historicalUpperBoundTs = expected, scheduledBizDate = yesterday)
        assertEquals("SKIPPED", run.state)
        assertEquals(0, client.calls)
        assertEquals(yesterday, db.briefSliceDao().byId(run.sliceId)?.bizDate)
        assertEquals(3L, dao.budgetOf(today, BudgetGuard.USE_BRIEF)?.count)
        assertEquals(null, dao.budgetOf(yesterday, BudgetGuard.USE_BRIEF))
    }

    private suspend fun seed() {
        MessageRepository(db).ingest(
            IncomingMessage("wechat", "王总", "王总", "王总", "IN", "text", "你能不能在三点开会前把合同发给我？", now - 600_000L),
        )
    }

    private suspend fun seed2() {
        MessageRepository(db).ingest(
            IncomingMessage("wechat", "李总", "李总", "李总", "IN", "text", "合同报价单已发送给你", now - 60_000L),
        )
    }

    @Test
    fun importedLegacySliceDoesNotHideNewMessagesFromTheNextBrief() = runBlocking {
        val from = now - 3_600_000L
        val oldEnding = now - 600_000L
        val initial = IncomingMessage(
            "wechat", "跨日值班", "跨日值班", "跨日值班", "IN", "text",
            "旧的待办原话，不应重复进入", from + 30_000L,
        )
        val source = InfoAgentDatabase.build(context, "slice-legacy-src.db")
        val backup = try {
            val old = MessageRepository(source).ingest(initial) as com.infoagent.data.repo.IngestResult.Created
            source.briefSliceDao().insert(
                com.infoagent.data.db.BriefSliceEntity(
                    bizDate = "2026-11-04", seq = 1, trigger = "MORNING", state = "OK",
                    fromTs = from, toTs = oldEnding, createdAt = oldEnding,
                    payloadJson = payload, coveredMaxId = old.id,
                ),
            )
            com.infoagent.data.export.ExportService(source).export()
        } finally {
            source.close()
        }
        db = InfoAgentDatabase.build(context, "slice-legacy-dst.db")
        com.infoagent.data.export.ImportService(db).restore(backup)
        assertEquals(0L, db.briefSliceDao().maxCoveredId("2026-11-04"))
        val fresh = "新的原话：实训改到四楼"
        val added = MessageRepository(db).ingest(initial.copy(content = fresh, ts = oldEnding + 30_000L))
            as com.infoagent.data.repo.IngestResult.Created
        val client = FakeClient(payload)
        val next = pipeline(client).generateSlice("MANUAL")
        assertEquals("OK", next.state)
        assertEquals(2, next.seq)
        assertEquals(oldEnding, next.fromTs)
        assertEquals(1, next.newCount)
        assertTrue(fresh in client.lastUserPrompt)
        assertTrue(initial.content !in client.lastUserPrompt)
        assertEquals(added.id, db.briefSliceDao().maxCoveredId("2026-11-04"))
    }

    @Test
    fun `两条片段首尾相接且 seq 递增`() = runBlocking {
        db = InfoAgentDatabase.build(context, "slice-continuity.db")
        val client = FakeClient(payload)
        seed()
        val first = pipeline(client).generateSlice("MORNING")
        assertEquals("OK", first.state)
        assertEquals(1, first.seq)

        now += 60 * 60_000L
        seed()
        val second = pipeline(client).generateSlice("MANUAL")
        assertEquals("OK", second.state)
        assertEquals(2, second.seq)
        assertEquals("第二条的起点必须等于第一条的终点", first.toTs, second.fromTs)
        assertTrue(second.toTs > second.fromTs)
    }

    @Test
    fun `重试失败片段原地更新且不新增行`() = runBlocking {
        db = InfoAgentDatabase.build(context, "slice-retry.db")
        seed()
        val failing = object : AgentClient {
            override suspend fun complete(
                config: ApiConfig,
                messages: List<ChatMessage>,
                onDelta: ((String) -> Unit)?,
            ): ChatResult = throw java.io.IOException("网络炸了")
            override fun cancel() {}
        }
        val failed = pipeline(failing).generateSlice("MANUAL", force = true)
        assertEquals("FAILED", failed.state)
        val id = failed.sliceId
        assertTrue(id > 0)
        assertEquals(1, db.briefSliceDao().listByDay("2026-11-04").size)

        val retried = pipeline(FakeClient(payload)).retrySlice(id)
        assertEquals("OK", retried.state)
        assertEquals("重试必须原地更新同一条", id, retried.sliceId)
        val rows = db.briefSliceDao().listByDay("2026-11-04")
        assertEquals("重试后片段总数不变", 1, rows.size)
        assertEquals(id, rows.single().id)
        assertEquals(1, rows.single().seq)
    }

    @Test
    fun `删除旧片段后seq仍取最大值加一`() = runBlocking {
        db = InfoAgentDatabase.build(context, "slice-seq.db")
        repeat(3) { index ->
            db.briefSliceDao().insert(
                com.infoagent.data.db.BriefSliceEntity(
                    bizDate = "2026-11-04",
                    seq = index + 1,
                    trigger = "MANUAL",
                    fromTs = now - 3_600_000L,
                    toTs = now,
                    state = "SKIPPED",
                    error = "test",
                    createdAt = now,
                ),
            )
        }
        db.openHelper.writableDatabase.execSQL("DELETE FROM brief_slice WHERE seq = 1")

        val run = pipeline(FakeClient(payload)).generateSlice("MANUAL", force = true)
        assertEquals("删过片段后应取 MAX(seq)+1 = 4，而不是 count+1 = 3", 4, run.seq)
    }

    @Test
    fun `间隔不足5分钟直接跳过且不调用模型`() = runBlocking {
        db = InfoAgentDatabase.build(context, "slice-toosoon.db")
        val client = FakeClient(payload)
        seed()
        val first = pipeline(client).generateSlice("MORNING")
        assertEquals("OK", first.state)
        val callsAfterFirst = client.calls

        // 自动触发（非手动）才受 5 分钟防抖约束
        val tooSoon = pipeline(client).generateSlice("AFTERNOON")
        assertEquals("SKIPPED", tooSoon.state)
        assertEquals("间隔不足时不应调用模型", callsAfterFirst, client.calls)
        assertTrue(tooSoon.error.orEmpty().contains("5 分钟"))
    }

    @Test
    fun `手动补一份不受5分钟防抖限制`() = runBlocking {
        db = InfoAgentDatabase.build(context, "slice-manual-force.db")
        val client = FakeClient(payload)
        seed()
        assertEquals("OK", pipeline(client).generateSlice("MORNING").state)
        val callsAfterFirst = client.calls

        // 用户显式点击：即使 1 分钟不到也必须真的跑一次，否则界面上就是「点了没反应」
        seed2() // 有新消息，才有东西可总结
        val manual = pipeline(client).generateSlice("MANUAL", force = true)
        assertEquals("OK", manual.state)
        assertTrue("手动必须真的调用模型", client.calls > callsAfterFirst)
    }

    @Test
    fun `时间戳比上一条片段更早的新消息也会被读到`() = runBlocking {
        db = InfoAgentDatabase.build(context, "slice-late-arrival.db")
        val client = FakeClient(payload)

        // 第一条片段覆盖到 10:00 之前
        seed()
        assertEquals("OK", pipeline(client).generateSlice("MORNING").state)

        // 新消息晚到，而且时间戳被系统写成 09:00（早于上一条片段的终点）——
        // 按时间窗切的话它会被永久挡在水位线之外，正是「再补一份还是旧内容」的成因
        now += 60 * 60_000L
        MessageRepository(db).ingest(
            IncomingMessage("wechat", "李总", "李总", "李总", "IN", "text", "合同今天下午必须签字", now - 2 * 3_600_000L),
        )

        val second = pipeline(client).generateSlice("MANUAL", force = true)
        assertEquals("OK", second.state)
        assertTrue(
            "迟到的新消息必须进入本轮素材（按消息 id 增量）",
            client.lastPrompt.contains("合同今天下午必须签"),
        )
    }

    @Test
    fun `没有新消息时跳过原因写清覆盖区间与今日条数`() = runBlocking {
        db = InfoAgentDatabase.build(context, "slice-empty-reason.db")
        val client = FakeClient(payload)
        seed()
        assertEquals("OK", pipeline(client).generateSlice("MORNING").state)

        val empty = pipeline(client).generateSlice("MANUAL", force = true)
        assertEquals("SKIPPED", empty.state)
        val reason = empty.error.orEmpty()
        assertTrue("要说清是哪一段：" + reason, reason.contains("这一段没有新消息"))
        assertTrue("要给出今日总条数：" + reason, reason.contains("当天截至本段结束共记录"))
    }

    @Test
    fun `失败或跳过的片段不推进水位`() = runBlocking {
        db = InfoAgentDatabase.build(context, "slice-no-advance.db")
        val bad = FakeClient("这不是 JSON")
        seed()
        assertEquals("OK", pipeline(FakeClient(payload)).generateSlice("MORNING").state)

        // 新消息 + 解析失败 → 该批消息必须留给下一次，不能被判成"已覆盖"
        seed2()
        val failed = pipeline(bad).generateSlice("MANUAL", force = true)
        assertEquals("FAILED", failed.state)

        val good = FakeClient(payload)
        val retry = pipeline(good).generateSlice("MANUAL", force = true)
        assertEquals("OK", retry.state)
        assertTrue("失败片段覆盖过的消息必须还能被读到", good.lastPrompt.contains("合同报价单已发送给你"))
    }

    @Test
    fun `设为不采集的会话历史也不进素材`() = runBlocking {
        db = InfoAgentDatabase.build(context, "slice-muted-peer.db")
        val client = FakeClient(payload)
        seed()
        MessageRepository(db).ingest(
            IncomingMessage("wechat", "公众号群", "公众号群", "某号", "IN", "text", "广告：限时秒杀", now - 500_000L, isGroup = true),
        )
        db.messageDao().setConversationMuted("公众号群", 1L)

        val run = pipeline(client).generateSlice("MANUAL", force = true)
        assertEquals("OK", run.state)
        assertTrue("不该采集的会话不能进 prompt", !client.lastPrompt.contains("限时秒杀"))
        assertTrue("其他会话照旧", client.lastPrompt.contains("三点开会"))
    }

    @Test
    fun `外部信息会进 prompt 并落库`() = runBlocking {
        db = InfoAgentDatabase.build(context, "slice-external.db")
        val client = FakeClient(payload)
        seed()
        val fake = object : Enricher {
            override suspend fun enrich(
                client: com.infoagent.agent.AgentClient?,
                config: com.infoagent.agent.ApiConfig?,
                wechatLines: String,
                bizDate: String,
            ) = ExternalFacts(
                lines = listOf("2026-11-07 杭州：多云转小雨，12~19℃，降水概率 60%"),
                ok = true,
            )
        }
        val p = com.infoagent.agent.BriefingPipeline(
            db, client, { com.infoagent.agent.ApiConfig("https://a/v1", "/chat/completions", "k", "m") },
            clock = { now }, dateProvider = { "2026-11-04" },
        ).withEnricher(fake)

        val run = p.generateSlice("MANUAL", force = true)
        assertEquals("OK", run.state)
        assertTrue("外部事实必须进 prompt", client.lastUserPrompt.contains("12~19℃"))
        assertTrue("要标明来源节", client.lastUserPrompt.contains("【外部信息】"))
        val row = db.briefSliceDao().latestOk("2026-11-04")
        assertTrue("参考了什么要能追溯", row?.contextJson.orEmpty().contains("12~19℃"))
    }

    @Test
    fun `没有外部信息时 prompt 不出现那一节`() = runBlocking {
        db = InfoAgentDatabase.build(context, "slice-no-external.db")
        val client = FakeClient(payload)
        seed()
        val empty = object : Enricher {
            override suspend fun enrich(
                client: com.infoagent.agent.AgentClient?,
                config: com.infoagent.agent.ApiConfig?,
                wechatLines: String,
                bizDate: String,
            ) = ExternalFacts()
        }
        val p = com.infoagent.agent.BriefingPipeline(
            db, client, { com.infoagent.agent.ApiConfig("https://a/v1", "/chat/completions", "k", "m") },
            clock = { now }, dateProvider = { "2026-11-04" },
        ).withEnricher(empty)
        assertEquals("OK", p.generateSlice("MANUAL", force = true).state)
        assertTrue("查不到就不许出现外部信息节", !client.lastUserPrompt.contains("【外部信息】"))
    }

    // ---------- 截断/不乱答（1.4.2）：用户报的「响应不是 json / 解析失败」 ----------

    /** 按顺序返回不同内容的假客户端，用来验「截断→加长重试」 */
    private class ScriptedClient(
        private val script: List<Triple<String, String?, Long>>, // content, finishReason, maxTokens 记录
    ) : AgentClient {
        var calls = 0
        var lastMaxTokens = -1
        override suspend fun complete(
            config: ApiConfig,
            messages: List<ChatMessage>,
            onDelta: ((String) -> Unit)?,
        ): ChatResult {
            val idx = calls.coerceAtMost(script.lastIndex)
            calls++
            lastMaxTokens = config.maxTokens
            val (content, finish, _) = script[idx]
            return ChatResult(content, tokensIn = 80, tokensOut = 40, finishReason = finish)
        }

        override fun cancel() {}
    }

    @Test
    fun `被截断时自动加长重试一次并采用更完整的结果`() = runBlocking {
        db = InfoAgentDatabase.build(context, "slice-truncate.db")
        // 砍到连 window/generated_at 都补不回来的程度：这才是「补不回来，必须加长重试」
        val cut = payload.substring(0, 30)
        val client = ScriptedClient(
            listOf(Triple(cut, "length", 2048L), Triple(payload, "stop", 2048L)),
        )
        seed()
        val p = com.infoagent.agent.BriefingPipeline(
            db, client,
            { com.infoagent.agent.ApiConfig("https://a/v1", "/chat/completions", "k", "m", maxTokens = 2048) },
            clock = { now }, dateProvider = { "2026-11-04" },
        )
        val run = p.generateSlice("MANUAL", force = true)
        assertEquals("OK", run.state)
        assertEquals("应当重试一次", 2, client.calls)
        assertEquals("重试要把 max_tokens 翻倍", 4096, client.lastMaxTokens)
    }

    @Test
    fun `模型返回空内容时给出可操作的说明`() = runBlocking {
        db = InfoAgentDatabase.build(context, "slice-empty.db")
        val client = ScriptedClient(listOf(Triple("", "stop", 2048L)))
        seed()
        val p = com.infoagent.agent.BriefingPipeline(
            db, client,
            { com.infoagent.agent.ApiConfig("https://a/v1", "/chat/completions", "k", "m") },
            clock = { now }, dateProvider = { "2026-11-04" },
        )
        val run = p.generateSlice("MANUAL", force = true)
        assertEquals("FAILED", run.state)
        assertTrue("要说人话：" + run.error, run.error.orEmpty().contains("空内容"))
    }

    @Test
    fun `模型说了人话时错误信息里带上它开头说了什么`() = runBlocking {
        db = InfoAgentDatabase.build(context, "slice-prose.db")
        val client = ScriptedClient(listOf(Triple("好的，我来帮你整理今天的消息：", "stop", 2048L)))
        seed()
        val p = com.infoagent.agent.BriefingPipeline(
            db, client,
            { com.infoagent.agent.ApiConfig("https://a/v1", "/chat/completions", "k", "m") },
            clock = { now }, dateProvider = { "2026-11-04" },
        )
        val run = p.generateSlice("MANUAL", force = true)
        assertEquals("FAILED", run.state)
        assertTrue("要把模型原话回显：" + run.error, run.error.orEmpty().contains("好的，我来帮你整理"))
    }

    @Test fun priorityConversationAloneDoesNotAuthorizeSendingOrdinaryChat() = runBlocking {
        db = InfoAgentDatabase.build(context, "priority-brief.db")
        val dao = db.messageDao()
        val repo = MessageRepository(db)
        val ordinary = "项目资料已同步到文件夹"
        repo.ingest(IncomingMessage("wechat", "priority-peer", "优先同学", "同学", "IN", "text", ordinary, now - 5000))
        repo.ingest(IncomingMessage("wechat", "control-peer", "普通同学", "同学", "IN", "text", "蓝色文件夹里有照片", now - 6000))
        dao.setConversationPriority("priority-peer", 1L)
        val rows = dao.messagesBetween(now - 60_000, now + 1000)
        val peers = listOfNotNull(dao.conversation("priority-peer"), dao.conversation("control-peer"))
        val receipts = com.infoagent.data.repo.TodayAgenda.classify(rows, peers)
        assertEquals(com.infoagent.capture.Attention.Kind.NORMAL, receipts.single { it.message.content == ordinary }.kind)
        assertEquals(com.infoagent.capture.Attention.Kind.NORMAL, receipts.single { it.message.peerId == "control-peer" }.kind)
        val client = FakeClient(payload)
        pipeline(client).generateSlice("MORNING")
        assertEquals("A focus or priority toggle alone is not permission to send ordinary chat", 0, client.calls)
    }

    @Test fun scheduledBriefHonorsFocusPriorityIgnoreMuteAndGroupRules() = runBlocking {
        db = InfoAgentDatabase.build(context, "brief-rule-precedence.db")
        val dao = db.messageDao()
        val repo = MessageRepository(db)
        suspend fun add(peer: String, text: String, group: Boolean = false) {
            repo.ingest(IncomingMessage("wechat", peer, peer, if (group) "测试同学" else peer, "IN", "text", text, now - 5000, isGroup = group))
        }
        suspend fun rule(peer: String, action: String) {
            dao.insertWatchRule(com.infoagent.data.db.WatchRuleEntity(ruleType = "PEER", value = peer, action = action, createdAt = now))
        }
        val direct = "能不能把今天的测量数据发我一份？"
        val notice = "@所有人 群公告：明天实训地点改到二号楼302，记得带尺子。"
        val selfMention = "[@我] 能不能把今天的实训数据发我一份？"
        val thirdParty = "小王，请你今晚把测量图纸发给老师。"
        val focusedNoise = "绿色文件夹里有照片"
        val muted = "你能不能把黄色图纸发我一份？"
        val ignored = "你能不能把紫色图纸发我一份？"
        add("priority", direct)
        add("focused", focusedNoise)
        add("ignored", ignored)
        add("muted", muted)
        add("group", "有人能帮我看一下吗", group = true)
        add("priority-group", thirdParty, group = true)
        add("notice", notice, group = true)
        add("mention", selfMention, group = true)
        for (peer in listOf("priority", "ignored", "muted", "priority-group")) dao.setConversationPriority(peer, 1L)
        for (peer in listOf("focused", "muted", "ignored")) rule(peer, "FOCUS")
        rule("ignored", "IGNORE")
        dao.setConversationMuted("muted", 1L)
        val client = FakeClient(payload)
        val pipe = pipeline(client)
        val scheduled = pipe.generateSlice("MORNING")
        assertEquals("OK", scheduled.state)
        assertEquals(1, client.calls)
        val prompt = client.lastUserPrompt
        for (included in listOf(direct, notice)) assertTrue("Missing: $included", included in prompt)
        for (excluded in listOf(muted, ignored, focusedNoise, thirdParty, selfMention, "有人能帮我看一下吗")) {
            assertTrue("Unexpected scheduled brief material: $excluded", excluded !in prompt)
        }
        val rows = dao.messagesBetween(now - 60_000, now + 1)
        val id = rows.single { it.content == thirdParty }.id
        val noticeId = rows.single { it.content == notice }.id
        client.payload = """
            {"window":"MANUAL","generated_at":"2026-11-04T10:00:00+08:00",
             "wechat_points":[{"conv":"priority-group","point":"小王负责发送测量图纸","refs":[$id]},
                {"conv":"notice","point":"实训地点调整到二号楼，请核对行程","refs":[$noticeId]}],
             "advice":[{"who":"老师","ask":"把测量图纸发给老师","say":"我现在发","why":"群里有消息",
                "kind":"reply","basis":"原文","refs":[$id]}],
             "memo_status":{"done":0,"pending_daily":[],"pending_temp":[]},
             "plan":{"timeline":[{"time":"18:00","title":"我负责把图纸发给老师","source":"chat",
                 "kind":"must","refs":[$id]}, {"time":"19:00","title":"我个人负责通知大家实训改地点","source":"chat",
                 "kind":"must","refs":[$noticeId]}]},"recommendations":[],"risks":[]}
        """.trimIndent()
        val manual = pipe.generate("MANUAL", force = true, manual = true)
        assertTrue(manual.brief != null)
        assertTrue(thirdParty !in client.lastUserPrompt)
        assertTrue(muted !in client.lastUserPrompt && ignored !in client.lastUserPrompt)
        assertEquals(listOf(noticeId), manual.brief?.wechatPoints?.single()?.refs)
        assertTrue(manual.brief?.advice?.isEmpty() == true)
        assertTrue(manual.brief?.plan?.timeline?.isEmpty() == true)
        // Same period is now covered; automatic continuation doesn't send the messages again.
        assertEquals("SKIPPED", pipe.generateSlice("AFTERNOON", force = true).state)
        assertEquals(2, client.calls)
    }

    @Test
    fun filteredNotificationsDoNotStartAutomaticBrief() = runBlocking {
        db = InfoAgentDatabase.build(context, "slice-muted-noise.db")
        val client = FakeClient(payload)
        for (text in listOf("收到", "扫码领券", "哈哈哈", "这部电影还挺好看的")) {
            MessageRepository(db).ingest(IncomingMessage("wechat", "群", "群", "人", "IN", "text", text, now - 5000))
        }
        assertEquals("SKIPPED", pipeline(client).generateSlice("MORNING").state)
        assertEquals(0, client.calls)
        seed()
        val next = pipeline(client).generateSlice("MANUAL")
        assertEquals("OK", next.state)
        assertEquals(1, next.newCount.toInt())
        assertTrue("三点开会" in client.lastUserPrompt)
        assertTrue("扫码领券" !in client.lastUserPrompt)
    }

    @Test
    fun invalidEvidenceRemovedFromSavedBriefAndUi() = runBlocking {
        db = InfoAgentDatabase.build(context, "slice-invalid-refs.db")
        seed()
        val client = FakeClient(payload.replace("\"15:00\"", "\"15:00\",\"refs\":[999999]"))
        val result = pipeline(client).generateSlice("MORNING")
        assertTrue(result.brief?.wechatPoints?.isEmpty() == true)
        val saved = db.briefSliceDao().byId(result.sliceId)?.payloadJson.orEmpty()
        assertTrue(saved.isNotBlank() && "999999" !in saved && "下午三点开会" !in saved)
    }

    @Test fun preferenceReachesPromptUntilDisabled() = runBlocking {
        db = InfoAgentDatabase.build(context, "slice-preference.db")
        val dao = db.memoryDao()
        val pref = "实训消息优先标明场地"
        val id = dao.insertFact(com.infoagent.data.db.MemoryFactEntity(
            category = "PREFERENCE", subject = "user:sample", factText = pref, confidence = 100,
            evidenceCount = 1, sourceRefs = "user", status = "ACTIVE", createdAt = now, updatedAt = now,
        ))
        val client = FakeClient(payload)
        seed()
        assertEquals("OK", pipeline(client).generateSlice("MANUAL").state)
        assertTrue(pref in client.lastUserPrompt)
        dao.dismissFact(id, now)
        seed2()
        assertEquals("OK", pipeline(client).generateSlice("MANUAL").state)
        assertTrue(pref !in client.lastUserPrompt)
    }

    @Test fun scheduledRetryKeepsOriginalScopeAndNeverReplaysUnverifiedAiMemos() = runBlocking {
        db = InfoAgentDatabase.build(context, "brief-retry-context-isolation.db")
        val message = db.messageDao().insert(
            com.infoagent.data.db.WechatMessageEntity(
                peerId = "assigned-other", peerName = "合成班群", sender = "同学",
                direction = "IN", msgType = "text", content = "小王，请你把实训表交给老师。",
                ts = now - 500, firstTs = now - 500, lastTs = now - 500, dedupKey = "assigned-other",
            ),
        )
        suspend fun memo(title: String, origin: String, kind: String = "TEMP") = db.memoDao().insert(
            com.infoagent.data.db.MemoItemEntity(kind = kind, text = title, origin = origin, cycleDate = "2026-11-04",
                sortOrder = 1, createdAt = now, updatedAt = now),
        )
        val unverified = memo("错误草稿：给老师交表", "AI")
        db.memoDao().insertSource(com.infoagent.data.db.MemoSourceEntity(unverified, message))
        memo("没有任何原话的旧 AI 草稿", "AI")
        memo("改过分类但仍未确认的 AI 草稿", "AI", "STAGE")
        memo("用户手写的待办", "MANUAL")
        // Reminder confirmation is not authorization to send old or third-party prose.
        memo("已确认提醒但没有原话的旧稿", "AI_CONFIRMED")
        val ineligibleConfirmed = memo("已确认提醒但属于别人的旧稿", "AI_CONFIRMED")
        db.memoDao().insertSource(com.infoagent.data.db.MemoSourceEntity(ineligibleConfirmed, message))
        val eligibleSource = requireNotNull((MessageRepository(db).ingest(IncomingMessage(
            "wechat", "处理老师", "处理老师", "处理老师", "IN", "text",
            "请把新的合成实训报告发给我。", now - 7_000L,
        )) as? com.infoagent.data.repo.IngestResult.Created)?.id)
        val eligibleConfirmed = memo("确认过且有合格原话的任务", "AI_CONFIRMED")
        db.memoDao().insertSource(com.infoagent.data.db.MemoSourceEntity(eligibleConfirmed, eligibleSource))
        val copiedText = "单独留下的合成聊天原话"
        val copySource = db.messageDao().insert(requireNotNull(db.messageDao().findById(message)).copy(
            id = 0, content = copiedText, dedupKey = "explicitly-saved-local-context",
        ))
        val localCopy = requireNotNull(com.infoagent.data.repo.MemoRepository(db).addFromMessage(copySource, "2026-11-04"))
        assertEquals("MANUAL", db.memoDao().byId(localCopy)?.origin)
        seed()
        val client = FakeClient("不是 JSON")
        val pipe = pipeline(client)
        val failed = pipe.generateSlice("MORNING", force = true)
        assertEquals("FAILED", failed.state)
        client.payload = payload
        val retry = pipe.retrySlice(failed.sliceId)
        assertEquals("OK", retry.state)
        assertEquals(failed.sliceId, retry.sliceId)
        assertTrue("小王，请你把实训表交给老师" !in client.lastUserPrompt)
        assertTrue("错误草稿：给老师交表" !in client.lastUserPrompt)
        assertTrue("没有任何原话的旧 AI 草稿" !in client.lastUserPrompt)
        assertTrue("改过分类但仍未确认的 AI 草稿" !in client.lastUserPrompt)
        assertTrue("用户手写的待办" in client.lastUserPrompt)
        assertTrue("已确认提醒但没有原话的旧稿" !in client.lastUserPrompt)
        assertTrue("已确认提醒但属于别人的旧稿" !in client.lastUserPrompt)
        assertTrue("确认过且有合格原话的任务" in client.lastUserPrompt)
        assertTrue(copiedText !in client.lastUserPrompt)
        val manual = pipe.generate("MANUAL", force = true, manual = true)
        assertTrue(manual.brief != null)
        assertTrue("错误草稿：给老师交表" !in client.lastUserPrompt)
        assertTrue("没有任何原话的旧 AI 草稿" !in client.lastUserPrompt)
        assertTrue("用户手写的待办" in client.lastUserPrompt)
        assertTrue("已确认提醒但没有原话的旧稿" !in client.lastUserPrompt)
        assertTrue("已确认提醒但属于别人的旧稿" !in client.lastUserPrompt)
        assertTrue("确认过且有合格原话的任务" in client.lastUserPrompt)
        assertTrue("小王，请你把实训表交给老师" !in client.lastUserPrompt)
        assertTrue(copiedText !in client.lastUserPrompt)
        assertEquals(copySource, db.memoDao().byId(localCopy)?.sourceMsgId)
    }

    @Test fun automaticIncrementPreservesOnlyIdsFromPriorGeneratedProse() = runBlocking {
        db = InfoAgentDatabase.build(context, "brief-old-digest-no-prose.db")
        seed()
        val first = db.messageDao().messagesBetween(now - 20 * 60_000L, now).single()
        val poisoned = "这段历史模型文字夹带了不应再次发送的群聊"
        val client = FakeClient(payload.replace("下午三点开会", poisoned).replace(
            "\"key_time\":\"15:00\"", "\"key_time\":\"15:00\",\"refs\":[${first.id}]"
        ))
        val pipe = pipeline(client)
        assertEquals("OK", pipe.generateSlice("MORNING", force = true).state)
        assertTrue(poisoned in db.briefSliceDao().latestOk("2026-11-04")?.payloadJson.orEmpty())
        now += 60 * 60_000L
        val fresh = "你能不能把新的实训报告发给我？"
        MessageRepository(db).ingest(IncomingMessage("wechat", "同学", "同学", "同学", "IN", "text", fresh, now - 4000))
        client.payload = payload
        assertEquals("OK", pipe.generateSlice("AFTERNOON", force = true).state)
        assertTrue(fresh in client.lastUserPrompt)
        assertTrue("已覆盖的证据编号：${first.id}" in client.lastUserPrompt)
        assertTrue(poisoned !in client.lastUserPrompt)
        assertTrue(first.content !in client.lastUserPrompt)
    }
}
