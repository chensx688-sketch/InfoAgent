package com.infoagent.remind

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.infoagent.agent.AgentClient
import com.infoagent.agent.ApiConfig
import com.infoagent.agent.BriefingPipeline
import com.infoagent.agent.ChatMessage
import com.infoagent.agent.ChatResult
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.repo.IncomingMessage
import com.infoagent.data.repo.MessageRepository
import com.infoagent.data.util.DayBoundary
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

/** The production Room scheduler/claim/material/model/persistence boundary; not Android OS dispatch timing. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class ScheduledBriefBoundaryProofTest {
    private lateinit var db: InfoAgentDatabase
    private val day = LocalDate.parse("2026-12-18")
    private val zone = DayBoundary.zone
    private val snapshot = BriefDurablePlanStore.Snapshot("scheduled-proof", zone, BriefingScheduler.SLOTS)
    private val config = ApiConfig(baseUrl = "https://unused.invalid", apiKey = "synthetic-only", model = "fixture")

    private fun at(hour: Int, min: Int, previous: Boolean = false): Long =
        (if (previous) day.minusDays(1) else day).atTime(hour, min).atZone(zone).toInstant().toEpochMilli()

    private fun open(name: String) {
        db = InfoAgentDatabase.build(ApplicationProvider.getApplicationContext<Context>(), name)
    }

    @After fun close() {
        if (::db.isInitialized) db.close()
    }

    private suspend fun seed(text: String, time: Long) = MessageRepository(db).ingest(
        IncomingMessage("wechat", "fixture-peer", "合成老师", "合成老师", "IN", "text", text, time),
    )

    private suspend fun register(): BriefingScheduler.Dispatch {
        val queued = mutableListOf<BriefingScheduler.Dispatch>()
        BriefingScheduler.dispatchDurable(db, { at(9, 0) }, { snapshot }) { queued.add(it) }
        return queued.single { it.window == "MORNING" }.also {
            assertEquals(60 * 60_000L, it.delayMs)
            assertFalse(it.recovery)
        }
    }

    @Test fun actualScheduledMaterialCallsOneFakeModelAtDueSlotAndPersistsOneSlice() = runBlocking {
        open("brief-scheduled-valid-boundary.db")
        val primary = register()
        val timestamp = { at(10, 5) }
        val followup = mutableListOf<BriefingScheduler.Dispatch>()
        BriefingScheduler.dispatchDurable(db, timestamp, { snapshot }) { followup.add(it) }
        val recovered = followup.single { it.id == primary.id && it.recovery }
        assertEquals(primary.ticket, recovered.ticket)

        seed("请把昨天归档的旧合同发给我", at(21, 2, previous = true))
        seed("晚安哈哈哈哈", at(9, 51))
        seed("请把测量报告发给我", at(9, 59))
        seed("请把十一点的明细发给我", at(10, 2))

        val calls = AtomicInteger()
        val material = AtomicReference<String>()
        val recipient = object : AgentClient {
            override suspend fun complete(
                config: ApiConfig, messages: List<ChatMessage>, onDelta: ((String) -> Unit)?,
            ): ChatResult {
                calls.incrementAndGet()
                material.set(messages.single { it.role == "user" }.content)
                return ChatResult("""{"window":"MORNING","wechat_points":[],"memo_status":{"done":0},
                    "plan":{"timeline":[]},"risks":[]}""", tokensIn = 12L, tokensOut = 3L)
            }
            override fun cancel() = Unit
        }
        val results = listOf(primary, recovered).mapIndexed { index, planned ->
            async(Dispatchers.Default) {
                BriefingWorker.executeTicket(db, planned.id, planned.window, planned.ticket, "worker-$index",
                    timestamp, { snapshot }) { claim ->
                    val client = GuardedScheduledBriefClient(recipient) {
                        BriefDurablePlanStore.isCurrent(db, claim) { snapshot }
                    }
                    val run = BriefingPipeline(db, client, { config }, timestamp, { day.toString() }).generateSlice(
                        trigger = planned.window, historicalUpperBoundTs = claim.row.expectedAt,
                        scheduledBizDate = day.toString(),
                    )
                    assertEquals("OK", run.state)
                    assertTrue(BriefDurablePlanStore.updateClaim(db, claim, "FIRED", run.sliceId,
                        null, timestamp, { snapshot }))
                    run
                }
            }
        }.awaitAll().filterNotNull()
        assertEquals(1, results.size)
        val outcome = results.single()
        assertEquals(at(10, 0), outcome.toTs)
        assertEquals(1, outcome.stats?.materialCount)
        assertEquals(1, calls.get())
        assertTrue("请把测量报告发给我" in material.get())
        assertFalse("昨天归档的旧合同" in material.get())
        assertFalse("晚安哈哈哈哈" in material.get())
        assertFalse("十一点的明细" in material.get())
        assertEquals(listOf(outcome.sliceId), db.briefSliceDao().listByDay(day.toString()).map { it.id })
        assertEquals("FIRED", db.scheduleDao().scheduledRun(primary.id)?.state)
        assertEquals(outcome.sliceId, db.scheduleDao().scheduledRun(primary.id)?.runId)
    }

    @Test fun actualEmptyScheduledWindowBecomesNoContentAndDoesNotCallApi() = runBlocking {
        open("brief-scheduled-empty-boundary.db")
        val plan = register()
        val timestamp = { at(10, 1) }
        val fake = object : AgentClient {
            override suspend fun complete(
                config: ApiConfig, messages: List<ChatMessage>, onDelta: ((String) -> Unit)?,
            ): ChatResult = error("An empty scheduled window must not dispatch")
            override fun cancel() = Unit
        }
        val result = BriefingWorker.executeTicket(db, plan.id, plan.window, plan.ticket, "empty-worker",
            timestamp, { snapshot }) { claim ->
            val run = BriefingPipeline(db, fake, { config }, timestamp, { day.toString() }).generateSlice(
                trigger = plan.window, historicalUpperBoundTs = claim.row.expectedAt,
                scheduledBizDate = day.toString(),
            )
            assertEquals("SKIPPED", run.state)
            assertEquals("NO_CONTENT", briefTerminalWithoutOutput(run.state, run.error))
            assertTrue(BriefDurablePlanStore.updateClaim(db, claim, "NO_CONTENT", run.sliceId,
                run.error, timestamp, { snapshot }))
            run
        }
        assertNotNull(result)
        assertEquals("NO_CONTENT", db.scheduleDao().scheduledRun(plan.id)?.state)
    }
}