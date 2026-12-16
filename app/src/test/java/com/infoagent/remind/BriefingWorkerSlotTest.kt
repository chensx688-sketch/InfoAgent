package com.infoagent.remind

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.infoagent.agent.AgentClient
import com.infoagent.agent.ApiConfig
import com.infoagent.agent.ApiHttpException
import com.infoagent.agent.ChatMessage
import com.infoagent.agent.ChatResult
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.ScheduledRunEntity
import java.io.IOException
import java.time.ZonedDateTime
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class BriefingWorkerSlotTest {
    private val start = ZonedDateTime.parse("2026-11-04T09:00:00+08:00[Asia/Shanghai]")
    private val snapshot = BriefDurablePlanStore.Snapshot("revision", start.zone, BriefingScheduler.SLOTS)
    private fun db(name: String) = InfoAgentDatabase.build(ApplicationProvider.getApplicationContext<Context>(), name)
    private fun time(t: ZonedDateTime) = t.toInstant().toEpochMilli()

    @Test fun processExitsBeforeEnqueueThenBootFindsOnlyRegisteredDueRowAndOneRunnerWins() = runBlocking {
        val name = "brief-durable-worker-process.db"
        var database = db(name)
        val stage = AtomicInteger()
        var now = time(start)
        try {
            val legacy = database.scheduleDao().insertScheduledRun(ScheduledRunEntity(
                kind = "BRIEF_MORNING", expectedAt = now - 5000, state = "PENDING", updatedAt = now,
            ))
            var abandoned: BriefingScheduler.Dispatch? = null
            val firstStart = runCatching {
                BriefingScheduler.dispatchDurable(database, { now }, { snapshot }) {
                    assertFalse(it.recovery)
                    val row = requireNotNull(database.scheduleDao().scheduledRun(it.id))
                    assertEquals(BriefDurablePlanStore.PLANNED, row.state)
                    abandoned = it
                    throw CancellationException("process stopped before queue commit")
                }
            }
            assertTrue(firstStart.exceptionOrNull() is CancellationException)
            val normal = requireNotNull(abandoned)
            assertEquals("MORNING", normal.window)
            database.close()
            database = db(name)
            now = time(start.plusHours(2))
            val boot = mutableListOf<BriefingScheduler.Dispatch>()
            BriefingScheduler.dispatchDurable(database, { now }, { snapshot }, { boot.add(it) })
            val delayed = boot.single { it.recovery }
            assertEquals(normal.id, delayed.id)
            assertEquals(normal.ticket, delayed.ticket)
            assertTrue(delayed.uniqueName != normal.uniqueName)
            assertFalse(boot.any { it.id == legacy })
            assertEquals(0L, delayed.delayMs)
            val races = listOf("ordinary", "recover").map { owner ->
                async(Dispatchers.Default) {
                    BriefingWorker.executeTicket(database, delayed.id, delayed.window, delayed.ticket, owner,
                        { now }, { snapshot }) { claim ->
                        stage.incrementAndGet() // the exact same entry that precedes real client use
                        assertTrue(BriefDurablePlanStore.updateClaim(database, claim, "FIRED", 123, null,
                            { now }, { snapshot }))
                        true
                    }
                }
            }.awaitAll()
            assertEquals(1, stage.get())
            assertEquals(listOf(true), races.filterNotNull())
            assertEquals("FIRED", database.scheduleDao().scheduledRun(delayed.id)?.state)
            assertEquals("PENDING", database.scheduleDao().scheduledRun(legacy)?.state)
        } finally {
            database.close()
        }
    }

    @Test fun laterDueTicketWaitsForEarlierUnownedSlotInSameDay() = runBlocking {
        val database = db("brief-durable-worker-chronology.db")
        try {
            val planned = mutableListOf<BriefingScheduler.Dispatch>()
            BriefingScheduler.dispatchDurable(database, { time(start) }, { snapshot }, { planned.add(it) })
            val morning = planned.single { it.window == "MORNING" }
            val afternoon = planned.single { it.window == "AFTERNOON" }
            val now = { time(start.plusHours(6)) }
            val modelSlots = mutableListOf<String>()
            suspend fun process(item: BriefingScheduler.Dispatch) =
                BriefingWorker.executeTicket(database, item.id, item.window, item.ticket, item.window,
                    now, { snapshot }) { claim ->
                    modelSlots.add(item.window)
                    BriefDurablePlanStore.updateClaim(database, claim, "FIRED", item.id, null, now, { snapshot })
                }
            assertTrue(runCatching { process(afternoon) }.exceptionOrNull() is BriefDurablePlanStore.EarlierPlanPending)
            assertTrue(modelSlots.isEmpty())
            assertEquals(true, process(morning))
            assertEquals(true, process(afternoon))
            assertEquals(listOf("MORNING", "AFTERNOON"), modelSlots)
        } finally {
            database.close()
        }
    }

    @Test fun unknownRemoteOutcomeAfterCancellationCannotBeReopenedBySameWorkOrCatchUp() = runBlocking {
        val name = "brief-durable-worker-unknown.db"
        var database = db(name)
        try {
            val queued = mutableListOf<BriefingScheduler.Dispatch>()
            BriefingScheduler.dispatchDurable(database, { time(start) }, { snapshot }, { queued.add(it) })
            val plan = queued.first()
            val now = { time(start.plusHours(2)) }
            var networkCalls = 0
            val processDeath = runCatching {
                BriefingWorker.executeTicket(database, plan.id, plan.window, plan.ticket, "physical-worker",
                    now, { snapshot }) {
                    networkCalls++
                    throw CancellationException("request might already have completed remotely")
                }
            }
            assertTrue(processDeath.exceptionOrNull() is CancellationException)
            database.close()
            database = db(name)
            for (owner in listOf("physical-worker", "competing-catchup")) {
                val result = BriefingWorker.executeTicket(database, plan.id, plan.window, plan.ticket, owner,
                    now, { snapshot }) { networkCalls++; true }
                assertNull(result)
            }
            assertEquals(1, networkCalls)
            assertEquals("RUNNING_BRIEF", database.scheduleDao().scheduledRun(plan.id)?.state)
        } finally {
            database.close()
        }
    }

    @Test fun guardedModelOnlyRetriesKnownFailuresAndRejectsInvalidatedTicket() = runBlocking {
        var actualCalls = 0
        var current = true
        var failure: Exception = ApiHttpException(429, "test limit")
        val client = GuardedScheduledBriefClient(object : AgentClient {
            override suspend fun complete(config: ApiConfig, messages: List<ChatMessage>, onDelta: ((String) -> Unit)?): ChatResult {
                actualCalls++
                throw failure
            }
            override fun cancel() = Unit
        }) { current }
        val config = ApiConfig(baseUrl = "https://unused.invalid", apiKey = "synthetic", model = "no-network")
        assertTrue(runCatching { client.complete(config, emptyList()) }.exceptionOrNull() is ApiHttpException)
        assertFalse(client.ambiguousOutcome)
        assertTrue(BriefingWorker.shouldRetry("FAILED", false, 0, client.ambiguousOutcome))
        current = false
        assertTrue(runCatching { client.complete(config, emptyList()) }.exceptionOrNull() is ObsoleteBriefTicket)
        assertEquals(1, actualCalls)
        current = true
        failure = IOException("server completion unknown")
        assertTrue(runCatching { client.complete(config, emptyList()) }.exceptionOrNull() is IOException)
        assertTrue(client.ambiguousOutcome)
        assertFalse(BriefingWorker.shouldRetry("FAILED", false, 0, client.ambiguousOutcome))
        assertFalse(BriefingWorker.shouldRetry("FAILED", false, 2))
        assertFalse(BriefingWorker.shouldRetry("FAILED", true, 0))
        assertFalse(BriefingWorker.shouldRetry("SKIPPED", true, 0))
        val expectedAt = time(start)
        assertTrue(BriefingWorker.autoPrepare(false, 0, expectedAt, expectedAt + 1))
        assertFalse(BriefingWorker.autoPrepare(false, 0, expectedAt, expectedAt + 86_400_000))
        assertFalse(BriefingWorker.autoPrepare(true, 0, expectedAt, expectedAt))
        assertFalse(BriefingWorker.autoPrepare(false, 1, expectedAt, expectedAt + 1))
    }

    @Test fun latestClockRuleIsDeterministicAcrossDstJumpAndOverlap() {
        val gap = ZonedDateTime.parse("2026-03-08T00:00:00-05:00[America/New_York]")
        val overlap = ZonedDateTime.parse("2026-11-01T01:25:00-05:00[America/New_York]")
        assertEquals("03:30", BriefingScheduler.nextTrigger(gap, 2, 30).toLocalTime().toString())
        // The second 01:30 during fall-back does not create a second ticket for that local day.
        assertEquals(overlap.toLocalDate().plusDays(1), BriefingScheduler.nextTrigger(overlap, 1, 30).toLocalDate())
    }
}
