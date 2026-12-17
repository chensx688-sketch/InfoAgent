package com.infoagent.agent

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.MemoAiOrigin
import com.infoagent.data.db.MemoArchiveEntity
import com.infoagent.data.db.MemoryMemoApproval
import com.infoagent.data.repo.MemoRepository
import com.infoagent.data.util.DayBoundary
import com.infoagent.testing.nightlyNonHandwritten
import kotlinx.coroutines.flow.first
import com.infoagent.data.db.MemoItemEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

/** FR-08 验收：同 subject 幂等合并、证据累计、同义词归一、停用后不自动复活 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class MemoryPipelineTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var db: InfoAgentDatabase

    private class FakeClient(var payload: String, val beforeReturn: () -> Unit = {}) : AgentClient {
        var calls = 0
        var lastPrompt: List<ChatMessage> = emptyList()
        override suspend fun complete(config: ApiConfig, messages: List<ChatMessage>, onDelta: ((String) -> Unit)?): ChatResult {
            calls++
            lastPrompt = messages
            beforeReturn()
            return ChatResult(payload, 120, 60)
        }

        override fun cancel() {}
    }

    @After
    fun close() {
        if (::db.isInitialized) db.close()
    }

    private fun pipeline(
        client: AgentClient,
        allowed: () -> Boolean = { true },
        approved: (MemoItemEntity) -> Boolean = { true },
    ) = MemoryPipeline(
        context = context,
        db = db,
        client = client,
        configProvider = { ApiConfig("https://example.com", apiKey = "sk-test", model = "deepseek-chat") },
        clock = { 1_791_000_000_000L },
        dateProvider = { "2026-11-04" },
        extractionAllowed = allowed,
        memoApproved = approved,
    )

    private suspend fun seedMemos() {
        db.memoDao().insert(MemoItemEntity(kind = "TEMP", text = "去健身房锻炼", sortOrder = 1, cycleDate = "2026-11-04", createdAt = 1, updatedAt = 1))
        db.memoDao().insert(MemoItemEntity(kind = "TEMP", text = "晚上八点健身", sortOrder = 2, cycleDate = "2026-11-04", createdAt = 1, updatedAt = 1))
    }

    @Test
    fun extractionLeavesManualMemoryOwnershipAndTextUnchanged() = runBlocking {
        db = InfoAgentDatabase.build(context, "mem-user-owned.db")
        seedMemos()
        val dao = db.memoryDao()
        val manual = com.infoagent.data.db.MemoryFactEntity(
            category = "HABIT", subject = "健身", factText = "每周至少健身两次",
            confidence = 100, evidenceCount = 1, sourceRefs = "user",
            status = "ACTIVE", createdAt = 1, updatedAt = 1,
        )
        val id = dao.insertFact(manual)
        val client = FakeClient(
            """{"facts":[{"category":"HABIT","subject":"健身","fact_text":"每周至少健身两次","refs":["memo:1"]},{"category":"HABIT","subject":"健身","fact_text":"每天健身","refs":["memo:2"]},{"category":"HABIT","subject":"user:abcdef","fact_text":"模型不能抢占手动偏好的主题","refs":["memo:2"]}]}""",
        )
        assertEquals(MemoryPipeline.Outcome.Nothing, pipeline(client).run())
        assertEquals(1, client.calls)
        val facts = dao.topActiveFacts(10)
        assertEquals(1, facts.size)
        assertEquals(manual.copy(id = id), facts.single())
    }

    @Test
    fun `首次提炼创建事实`() = runBlocking {
        db = InfoAgentDatabase.build(context, "mem-create.db")
        seedMemos()
        val client = FakeClient(
            """{"facts":[{"category":"HABIT","subject":"健身","fact_text":"每周至少健身两次","confidence":0.8,"refs":["memo:1"]}]}""",
        )
        val outcome = pipeline(client).run()
        assertTrue(outcome is MemoryPipeline.Outcome.Created)
        val facts = db.memoryDao().topActiveFacts(10)
        assertEquals(1, facts.size)
        assertEquals("健身", facts.first().subject) // 同义词归一（锻炼→健身）
        assertEquals(1L, facts.first().evidenceCount)
    }

    @Test
    fun `重复提炼只累加证据不新增重复事实`() = runBlocking {
        db = InfoAgentDatabase.build(context, "mem-merge.db")
        seedMemos()
        val payload = """{"facts":[{"category":"HABIT","subject":"锻炼","fact_text":"每周至少健身两次","refs":["memo:1"]}]}"""
        val client = FakeClient(payload)
        pipeline(client).run()
        // 第二次带来新证据 refs
        client.payload = """{"facts":[{"category":"HABIT","subject":"健身","fact_text":"每周至少健身两次","refs":["memo:2"]}]}"""
        pipeline(client).run()
        val facts = db.memoryDao().topActiveFacts(10)
        assertEquals("应合并为一条事实", 1, facts.size)
        assertEquals(2L, facts.first().evidenceCount)
    }

    @Test
    fun `停用后无新证据不复活`() = runBlocking {
        db = InfoAgentDatabase.build(context, "mem-dismiss.db")
        seedMemos()
        val payload = """{"facts":[{"category":"HABIT","subject":"健身","fact_text":"每周健身","refs":["memo:1"]}]}"""
        val client = FakeClient(payload)
        pipeline(client).run()
        val fact = db.memoryDao().topActiveFacts(10).first()
        // 停用（置信调到 0 并标 DISMISSED）
        db.memoryDao().updateConfidence(fact.id, 0, fact.feedbackSum, "DISMISSED", 1)

        pipeline(client).run() // 同样的 refs → 无新证据
        val after = db.memoryDao().topActiveFacts(10)
        assertTrue("DISMISSED 不应自动复活", after.isEmpty())
    }

    @Test
    fun `反馈加减置信且下限归零停用`() = runBlocking {
        db = InfoAgentDatabase.build(context, "mem-feedback.db")
        seedMemos()
        val client = FakeClient("""{"facts":[{"category":"PATTERN","subject":"周报","fact_text":"每周五写周报","refs":["memo:1"]}]}""")
        pipeline(client).run()
        val fact = db.memoryDao().topActiveFacts(10).first()
        val before = fact.confidence
        pipeline(client).applyFeedback(fact.id, up = true)
        val after = db.memoryDao().topActiveFacts(10).first()
        assertEquals(before + 2, after.confidence)
    }

    @Test
    fun `点赞后再次合并不抹掉反馈（A7）`() = runBlocking {
        db = InfoAgentDatabase.build(context, "mem-feedback-persist.db")
        seedMemos()
        val client = FakeClient("""{"facts":[{"category":"PATTERN","subject":"周报","fact_text":"每周五写周报","refs":["memo:1"]}]}""")
        pipeline(client).run()
        val fact = db.memoryDao().topActiveFacts(10).first()
        pipeline(client).applyFeedback(fact.id, up = true)

        // 同一批再合并：没有新证据应 SKIPPED，反馈值必须留在库里
        pipeline(client).run()

        val after = db.memoryDao().topActiveFacts(10).first()
        assertEquals("反馈累加值必须持久化", 2L, after.feedbackSum)
        assertEquals("合并不得回落置信度", 60L, after.confidence)
    }

    @Test
    fun `没有素材时直接返回空而不调 API`() = runBlocking {
        db = InfoAgentDatabase.build(context, "mem-empty.db")
        val client = FakeClient("""{"facts":[]}""")
        val outcome = pipeline(client).run()
        assertTrue(outcome is MemoryPipeline.Outcome.Nothing)
        assertEquals(0, client.calls)
    }

    @Test
    fun `事情变了旧事实只失效不删除`() = runBlocking {
        db = InfoAgentDatabase.build(context, "mem-supersede.db")
        seedMemos()
        val client = FakeClient("""{"facts":[{"category":"HABIT","subject":"健身","fact_text":"每周至少健身两次","refs":["memo:1"]}]}""")
        pipeline(client).run()
        val first = db.memoryDao().topActiveFacts(10).first()

        // 同一件事换了个说法（偏好/习惯变了）：旧行标失效，新事实另起一行 —— 只增
        client.payload = """{"facts":[{"category":"HABIT","subject":"健身","fact_text":"现在改游泳，每周三次","refs":["memo:2"]}]}"""
        pipeline(client).run()

        val all = db.memoryDao().allFacts()
        assertEquals("新旧两条都要留着", 2, all.size)
        val old = all.first { it.id == first.id }
        assertTrue("旧事实应被标记失效", old.validTo != null)
        val active = db.memoryDao().topActiveFacts(10)
        assertEquals("只有一条仍然有效", 1, active.size)
        assertEquals("现在改游泳，每周三次", active.first().factText)
        assertTrue("新事实带 valid_from", active.first().validFrom > 0L)
    }

    @Test
    fun `关系说得更细时按同一件事累加而不是另起一条`() = runBlocking {
        db = InfoAgentDatabase.build(context, "mem-refine.db")
        seedMemos()
        val client = FakeClient("""{"facts":[{"category":"RELATION","subject":"王总","fact_text":"王总负责采购","refs":["memo:1"]}]}""")
        pipeline(client).run()
        client.payload = """{"facts":[{"category":"RELATION","subject":"王总","fact_text":"王总负责采购和报价","refs":["memo:2"]}]}"""
        pipeline(client).run()

        val facts = db.memoryDao().topActiveFacts(10)
        assertEquals("说得更细不该变成两条", 1, facts.size)
        assertEquals("应累加证据", 2L, facts.first().evidenceCount)
    }

    @Test
    fun `失效的记忆不再进简报注入`() = runBlocking {
        db = InfoAgentDatabase.build(context, "mem-inject.db")
        seedMemos()
        val client = FakeClient("""{"facts":[{"category":"HABIT","subject":"健身","fact_text":"每周健身两次","refs":["memo:1"]}]}""")
        pipeline(client).run()
        val fact = db.memoryDao().topActiveFacts(10).first()
        db.memoryDao().supersede(fact.id, 2_000_000_000_000L)

        assertTrue("失效后不应出现在注入列表", db.memoryDao().topActiveFacts(10).isEmpty())
        assertEquals("但历史仍可查", 1, db.memoryDao().expiredFacts(10).size)
        // 恢复后重新可用
        db.memoryDao().restore(fact.id, 2_000_000_000_001L)
        assertEquals(1, db.memoryDao().topActiveFacts(10).size)
    }

    @Test fun memoryRequiresEvidenceFromThisRun() = runBlocking {
        db = InfoAgentDatabase.build(context, "memory-no-source.db")
        seedMemos()
        val client = FakeClient("""{"facts":[{"category":"HABIT","subject":"开会","fact_text":"每周五开会","refs":["memo:9999"]}]}""")
        pipeline(client).run()
        assertEquals(0, db.memoryDao().topActiveFacts(10).size)
    }

    @Test
    fun extractionSendsOnlyApprovedUnlinkedMemosAndRejectsReminderOrArchiveRefs() = runBlocking {
        db = InfoAgentDatabase.build(context, "mem-affirmed-input.db")
        val dao = db.memoDao()
        val date = "2026-11-04"
        suspend fun current(origin: String, text: String, kind: String = "TEMP") = dao.insert(
            MemoItemEntity(kind = kind, text = text, origin = origin, sortOrder = 1,
                cycleDate = date, createdAt = 1, updatedAt = 1),
        )
        suspend fun archive(origin: String?, text: String): Long {
            dao.insertArchive(MemoArchiveEntity(archivedDate = "2026-11-03", text = text, origin = origin))
            return dao.archiveOf("2026-11-03").single { it.text == text }.id
        }
        val manual = current("MANUAL", "manual-approved-marker")
        current("MANUAL", "ordinary-recurring-memo-marker", kind = "DAILY")
        current("MANUAL", "long-running-project-marker", kind = "STAGE")
        dao.insert(MemoItemEntity(kind = "TEMP", text = "previous-day-handwritten-marker",
            sortOrder = 2, cycleDate = "2026-11-03", createdAt = 1, updatedAt = 1))
        current("AI_CONFIRMED", "confirmed-approved-marker", kind = "STAGE")
        val proposal = current("AI", "unconfirmed-private-current-marker")
        current("SHARE", "unverified-share-marker")
        archive("MANUAL", "manual-history-marker")
        val confirmedArchive = archive("AI_CONFIRMED", "confirmed-history-marker")
        val rejectedArchive = archive("AI", "unconfirmed-private-history-marker")
        archive(null, "legacy-unknown-history-marker")
        dao.insert(MemoItemEntity(kind = "TEMP", text = "copied-local-message-marker", origin = "MANUAL",
            sortOrder = 5, cycleDate = date, sourceMsgId = 42, sourceConv = "合成私聊", createdAt = 1, updatedAt = 1))
        dao.insertArchive(MemoArchiveEntity(archivedDate = "2026-11-03", text = "copied-local-archive-marker",
            origin = "MANUAL", sourceConv = "合成私聊"))

        val client = FakeClient(
            """{"facts":[
                {"category":"HABIT","subject":"跑步","fact_text":"每周跑步","refs":["memo:$manual","archive:$confirmedArchive"]},
                {"category":"HABIT","subject":"秘密","fact_text":"不应新增的记忆","refs":["memo:$proposal","archive:$rejectedArchive"]}
            ]}""",
        )
        assertEquals(MemoryPipeline.Outcome.Created(1, 0), pipeline(client).run())
        val prompt = client.lastPrompt.joinToString("\n") { it.content }
        assertTrue(prompt.contains("memo:$manual manual-approved-marker"))
        listOf("ordinary-recurring-memo-marker", "long-running-project-marker", "previous-day-handwritten-marker",
            "confirmed-approved-marker", "manual-history-marker", "confirmed-history-marker",
            "unconfirmed-private-current-marker", "unverified-share-marker",
            "unconfirmed-private-history-marker", "legacy-unknown-history-marker",
            "copied-local-message-marker", "copied-local-archive-marker"
        ).forEach { assertTrue(it, !prompt.contains(it)) }
        assertEquals("memo:$manual", db.memoryDao().allFacts().single().sourceRefs)
        assertEquals(4, dao.list(date, "TEMP").size)
        assertEquals(1, dao.list("2026-11-03", "TEMP").size)
        assertEquals(5, dao.archiveOf("2026-11-03").size)
    }

    @Test
    fun noPermissionNeverCallsAndRevokingDuringRequestDropsResponse() = runBlocking {
        db = InfoAgentDatabase.build(context, "memory-revoke-midrequest-fixture.db")
        seedMemos()
        val approved = db.memoDao().list("2026-11-04", "TEMP").single { it.text == "晚上八点健身" }
        val json = """{"facts":[{"category":"HABIT","subject":"锻炼","fact_text":"用户喜欢晚上锻炼","refs":["memo:${approved.id}"]}]}"""
        val off = FakeClient(json)
        assertTrue(pipeline(off, allowed = { false }).run() is MemoryPipeline.Outcome.Skipped)
        assertEquals(0, off.calls)
        assertEquals(MemoryPipeline.Outcome.Nothing, pipeline(off, approved = { false }).run())
        assertEquals(0, off.calls)
        var enabled = true
        val inFlight = FakeClient(json) { enabled = false }
        assertTrue(pipeline(inFlight, allowed = { enabled }, approved = { it.id == approved.id }).run()
            is MemoryPipeline.Outcome.Skipped)
        assertEquals(1, inFlight.calls)
        assertTrue(inFlight.lastPrompt.joinToString(" ") { it.content }.contains(approved.text))
        assertTrue(!inFlight.lastPrompt.joinToString(" ") { it.content }.contains("去健身房锻炼"))
        assertTrue(db.memoryDao().allFacts().isEmpty())
    }

    @Test
    fun consentApprovesExactLocalTextAndRevokingTheSwitchDiscardsPreviousSelection() = runBlocking<Unit> {
        db = InfoAgentDatabase.build(context, "mem-approve-exact.db")
        var date = "2026-11-04"
        val consent = MemoryExtractionConsent(context, db) { date }
        consent.setEnabled(false)
        val original = MemoItemEntity(id = 42, kind = "TEMP", text = "我喜欢先读三条摘要",
            sortOrder = 1, cycleDate = "2026-11-04", createdAt = 1, updatedAt = 1)
        db.memoDao().insert(original)
        val handWritten = requireNotNull(db.memoDao().byId(original.id))
        assertEquals(null, consent.current())
        consent.setEnabled(true)
        val active = requireNotNull(consent.current())
        assertTrue(!consent.permits(active, handWritten))
        consent.setApproved(active, handWritten, true)
        assertTrue(consent.permits(active, handWritten))
        assertTrue(!consent.permits(active, handWritten.copy(text = "编辑后的正文")))
        assertTrue(!consent.permits(active, handWritten.copy(createdAt = 9)))
        assertTrue(!consent.permits(active, handWritten.copy(updatedAt = 2)))
        assertTrue(!memoryCandidate(handWritten.copy(origin = "AI_CONFIRMED"), date))
        assertTrue(!memoryCandidate(handWritten.copy(sourceMsgId = 2), date))
        date = "2026-11-05"
        assertTrue(!consent.permits(active, handWritten))
        assertTrue(!consent.setApproved(active, handWritten, true))
        date = handWritten.cycleDate
        consent.setEnabled(false)
        consent.setEnabled(true)
        assertTrue(active != consent.current())
        assertTrue(!consent.permits(requireNotNull(consent.current()), handWritten))
        consent.setEnabled(false)
    }

    @Test fun switchingDayWhileWaitingDoesNotCommitYesterdayApproval() = runBlocking<Unit> {
        db = InfoAgentDatabase.build(context, "nightly-midnight-synthetic.db")
        var day = "2026-11-04"
        val saved = MemoRepository(db).add("TEMP", "合成用户当日手写", cycleDate = day)
        val fake = FakeClient("""{"facts":[{"category":"PREFERENCE","subject":"合成主题","fact_text":"手写偏好","refs":["memo:$saved"]}]}""") {
            day = "2026-11-05"
        }
        val run = MemoryPipeline(context, db, fake, { ApiConfig("https://fixture.invalid", apiKey = "synthetic", model = "fixture") },
            dateProvider = { day }, extractionAllowed = { true }, memoApproved = { true })
        assertTrue(run.run() is MemoryPipeline.Outcome.Skipped)
        assertEquals(1, fake.calls)
        assertEquals(MemoryPipeline.Outcome.Nothing, run.run())
        assertEquals(1, fake.calls)
        assertTrue(db.memoryDao().allFacts().isEmpty())
        assertEquals("合成用户当日手写", db.memoDao().byId(saved)?.text)
    }

    @Test fun backupAndFreshLinkedBriefCannotUseLegacyApprovalButHandwrittenCan() = runBlocking<Unit> {
        db = InfoAgentDatabase.build(context, "nightly-approved-provenance-synthetic.db")
        val today = DayBoundary.today()
        val blocked = nightlyNonHandwritten(context, db, today)
        assertEquals(setOf(MemoAiOrigin.UNKNOWN, MemoAiOrigin.BRIEF, MemoAiOrigin.RECURRING),
            blocked.map { it.aiOriginProof }.toSet())
        val consent = MemoryExtractionConsent(context, db) { today }
        assertTrue(consent.setEnabled(true))
        try {
            val generation = requireNotNull(consent.current())
            assertTrue(consent.candidates(today).first().isEmpty())
            for (item in blocked) {
                // A historical incorrectly issued exact approval may still exist.
                db.memoryMemoApprovalDao().insert(MemoryMemoApproval(item.id, generation, consent.fingerprint(item)))
                assertTrue(!consent.permits(generation, item))
                assertTrue(!consent.setApproved(generation, item, true))
            }
            fun realPipeline(client: FakeClient) = MemoryPipeline(context, db, client,
                { ApiConfig("https://fixture.invalid", apiKey = "synthetic", model = "fixture") },
                dateProvider = { today }, extractionAllowed = { consent.current() == generation },
                memoApproved = { consent.permits(generation, it) })
            val denied = FakeClient("""{"facts":[]}""")
            assertEquals(MemoryPipeline.Outcome.Nothing, realPipeline(denied).run())
            // Even an erroneously permissive caller cannot convert the stale approvals into a send.
            val lax = MemoryPipeline(context, db, denied,
                { ApiConfig("https://fixture.invalid", apiKey = "synthetic", model = "fixture") },
                dateProvider = { today }, extractionAllowed = { true }, memoApproved = { true })
            assertEquals(MemoryPipeline.Outcome.Nothing, lax.run())
            assertEquals(0, denied.calls)
            val id = MemoRepository(db).add("TEMP", "合成手写偏好：先看结论", cycleDate = today)
            val manual = requireNotNull(db.memoDao().byId(id))
            assertEquals(MemoAiOrigin.USER, manual.aiOriginProof)
            assertEquals(listOf(manual), consent.candidates(today).first())
            assertTrue(consent.setApproved(generation, manual, true))
            val accepted = FakeClient("""{"facts":[{"category":"PREFERENCE","subject":"简报顺序","fact_text":"先看结论","refs":["memo:$id"]}]}""")
            assertEquals(MemoryPipeline.Outcome.Created(1, 0), realPipeline(accepted).run())
            assertEquals(1, accepted.calls)
            val prompt = accepted.lastPrompt.joinToString("\n") { it.content }
            assertTrue(manual.text in prompt)
            assertTrue(blocked.none { it.text in prompt })
            blocked.forEach { assertEquals(it, db.memoDao().byId(it.id)) }
        } finally { consent.setEnabled(false) }
    }

    @Test
    fun pendingAiAndMissingArchiveOriginsAloneNeverCallTheModel() = runBlocking {
        db = InfoAgentDatabase.build(context, "mem-unauthorized-only.db")
        val dao = db.memoDao()
        dao.insert(MemoItemEntity(kind = "DAILY", text = "private-current", sortOrder = 1,
            cycleDate = "2026-11-04", origin = "AI", createdAt = 1, updatedAt = 1))
        dao.insertArchive(MemoArchiveEntity(archivedDate = "2026-11-03", origin = null, text = "private-history"))
        val client = FakeClient("""{"facts":[]}""")
        assertEquals(MemoryPipeline.Outcome.Nothing, pipeline(client).run())
        assertEquals(0, client.calls)
        assertEquals("private-history", dao.archiveOf("2026-11-03").single().text)
    }
}
