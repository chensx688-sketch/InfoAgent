package com.infoagent.remind

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.infoagent.agent.ApiConfig
import com.infoagent.agent.AutoMemoPause
import com.infoagent.agent.AutoMemoPipeline
import com.infoagent.agent.BriefingPipeline
import com.infoagent.agent.OpenAiCompatibleClient
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.StoredContentEpoch
import com.infoagent.data.repo.IncomingMessage
import com.infoagent.data.repo.IngestResult
import com.infoagent.data.repo.MessageRepository
import com.infoagent.data.util.DayBoundary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode
import java.io.IOException
import java.net.InetAddress
import java.time.LocalDate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.TimeUnit.MILLISECONDS
import java.util.concurrent.TimeUnit.SECONDS

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class ScheduledBriefSharedAmbiguityTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext<Context>()
    private val date = LocalDate.parse("2026-12-18")
    private val zone = DayBoundary.zone
    private val snapshot = BriefDurablePlanStore.Snapshot("shared-wire-evidence", zone, BriefingScheduler.SLOTS)
    private val a = "请今天14:30前把合成甲测量报告发给我"
    private val b = "请今天15:30前把合成乙测量材料发给我"
    private fun at(hour: Int, minute: Int) = date.atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()

    private data class Witness(
        val auto: AutoMemoPipeline.Outcome, val state: String, val permanent: Boolean,
        val accumulated: Boolean, val shouldRetry: Boolean,
    )

    @Test fun knownUnsentAutoPreparationDoesNotSuppressIndependent429Retry() = exercise(false)
    @Test fun genuinelyWrittenAutoPreparationRetainsExistingConservativeRetryDecision() = exercise(true)

    private enum class BeforeEnqueue { RECALL, PAUSE, ROUTE }

    @Test fun rereadRecallBeforeFirstEnqueueDoesNotSuppressBrief429() = beforeEnqueue(BeforeEnqueue.RECALL, false)
    @Test fun pauseBeforeFirstEnqueueDoesNotSuppressBrief429() = beforeEnqueue(BeforeEnqueue.PAUSE, false)
    @Test fun routeChangeBeforeFirstEnqueueDoesNotSuppressBrief429() = beforeEnqueue(BeforeEnqueue.ROUTE, false)
    @Test fun rereadRecallAfterUnknown400RetainsAmbiguity() = beforeEnqueue(BeforeEnqueue.RECALL, true)
    @Test fun pauseAfterUnknown400RetainsAmbiguity() = beforeEnqueue(BeforeEnqueue.PAUSE, true)
    @Test fun routeChangeAfterUnknown400RetainsAmbiguity() = beforeEnqueue(BeforeEnqueue.ROUTE, true)

    private fun beforeEnqueue(kind: BeforeEnqueue, previousBody: Boolean) = runBlocking<Unit> {
        val db = InfoAgentDatabase.build(context, "schedule-before-enqueue-$kind-$previousBody.db")
        val clock = { at(10, 2) }
        try {
            val tickets = mutableListOf<BriefingScheduler.Dispatch>()
            BriefingScheduler.dispatchDurable(db, { at(9, 0) }, { snapshot }) { tickets += it }
            val ticket = tickets.single { it.window == "MORNING" }
            val repo = MessageRepository(db)
            suspend fun add(peer: String, text: String, at: Long): Long =
                (repo.ingest(IncomingMessage("wechat", peer, peer, "合成发送者", "IN", "text", text, at,
                    conversationToken = "schedule/$peer", reportedMessageTime = at)) as IngestResult.Created).id
            val one = add("甲", a, at(9, 40))
            add("乙", b, at(9, 45))
            MockWebServer().use { server ->
                server.dispatcher = object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val body = JSONObject(request.body.clone().readUtf8())
                        return if (body.getString("model") == "auto-fixture") {
                            // This is not evidence that the first body was rejected for a protocol option.
                            MockResponse().setResponseCode(400)
                                .setBody("""{"error":{"message":"unknown upstream processing outcome"}}""")
                        } else {
                            MockResponse().setResponseCode(429)
                        }
                    }
                }
                server.start(InetAddress.getByName("127.0.0.1"), 0)
                fun config(model: String) = ApiConfig(server.url("/v1").newBuilder().host("127.0.0.1")
                    .build().toString(), apiKey = "synthetic-only", model = model)
                val entries = AtomicInteger()
                val paused = AtomicBoolean()
                val changedRoute = AtomicBoolean()
                val witness = requireNotNull(withTimeout(12_000) {
                    StoredContentEpoch.scoped(db) {
                        BriefingWorker.executeTicket(db, ticket.id, ticket.window, ticket.ticket, "synthetic-veto",
                            clock, { snapshot }) { claim ->
                            val current: suspend () -> Boolean = { BriefDurablePlanStore.isCurrent(db, claim) { snapshot } }
                            val transport = OpenAiCompatibleClient(OkHttpClient(), transportRetry = false, beforeRequest = {
                                if (!current()) throw ObsoleteBriefTicket()
                                val entry = entries.incrementAndGet()
                                // Runs after AutoMemo chose its prompt but before the real transport
                                // asks ensureDispatch and before a permit or Call is created.
                                if (entry == if (previousBody) 2 else 1) {
                                    when (kind) {
                                        BeforeEnqueue.RECALL -> repo.markRecalled(one)
                                        BeforeEnqueue.PAUSE -> paused.set(true)
                                        BeforeEnqueue.ROUTE -> changedRoute.set(true)
                                    }
                                }
                            })
                            val shared = GuardedScheduledBriefClient(transport, current)
                            assertTrue(BriefingWorker.autoPrepare(false, 0, claim.row.expectedAt, clock()))
                            val auto = AutoMemoPipeline(db, shared,
                                { config(if (changedRoute.get()) "changed-auto-fixture" else "auto-fixture") },
                                clock, { date.toString() }, isPaused = paused::get).run()
                            val brief = BriefingPipeline(db, shared, { config("brief-fixture") }, clock, { date.toString() })
                                .generateSlice("MORNING", historicalUpperBoundTs = claim.row.expectedAt, scheduledBizDate = date.toString())
                            Witness(auto, brief.state, brief.permanent, shared.ambiguousOutcome,
                                BriefingWorker.shouldRetry(brief.state, brief.permanent, 0, shared.ambiguousOutcome))
                        }
                    }
                })
                assertEquals("FAILED", witness.state)
                assertFalse(witness.permanent)
                assertEquals(previousBody, witness.accumulated)
                assertEquals(!previousBody, witness.shouldRetry)
                assertEquals(if (previousBody) 3 else 2, entries.get())
                val expectedAuto = when {
                    previousBody -> AutoMemoPipeline.Outcome.Nothing
                    kind == BeforeEnqueue.PAUSE -> AutoMemoPipeline.Outcome.Skipped(AutoMemoPause.Reason)
                    else -> AutoMemoPipeline.Outcome.Busy
                }
                assertEquals(expectedAuto, witness.auto)
                if (previousBody) {
                    val auto = requireNotNull(server.takeRequest(4, SECONDS))
                    val body = auto.body.readUtf8()
                    assertEquals("POST", auto.method)
                    assertTrue(a in body && b in body && "auto-fixture" in body)
                    assertTrue("response_format" in body)
                    assertEquals(1, db.agentDao().jobsByState("WIRE_DISCARDED", 5).size)
                } else {
                    assertTrue(db.agentDao().jobsByState("WIRE_DISCARDED", 5).isEmpty())
                }
                val brief = requireNotNull(server.takeRequest(4, SECONDS))
                val safe = brief.body.readUtf8()
                assertEquals("POST", brief.method)
                assertTrue(b in safe && "brief-fixture" in safe)
                assertEquals(kind != BeforeEnqueue.RECALL, a in safe)
                assertFalse("auto-fixture" in safe)
                assertNull(server.takeRequest(250, MILLISECONDS))
                assertEquals(if (previousBody) 2 else 1, server.requestCount)
            }
        } finally { db.close() }
    }

    private fun exercise(written: Boolean) = runBlocking<Unit> {
        val db = InfoAgentDatabase.build(context, "schedule-shared-ambiguity-$written.db")
        val clock = { at(10, 2) }
        try {
            val planned = mutableListOf<BriefingScheduler.Dispatch>()
            BriefingScheduler.dispatchDurable(db, { at(9, 0) }, { snapshot }) { planned += it }
            val ticket = planned.single { it.window == "MORNING" }
            val repo = MessageRepository(db)
            suspend fun add(peer: String, text: String, at: Long): Long =
                (repo.ingest(IncomingMessage("wechat", peer, peer, "合成发送者", "IN", "text", text, at,
                    conversationToken = "schedule/$peer", reportedMessageTime = at)) as IngestResult.Created).id
            val one = add("甲", a, at(9, 40))
            add("乙", b, at(9, 45))
            MockWebServer().use { server ->
                val respondToAuto = CountDownLatch(1)
                server.dispatcher = object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        if (request.method == "GET") return MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
                        val raw = request.body.clone().readUtf8()
                        val model = JSONObject(raw).getString("model")
                        if (model == "auto-fixture") {
                            if (!written || !respondToAuto.await(8, SECONDS)) return MockResponse().setResponseCode(504)
                            return MockResponse().setBody("""{"choices":[{"message":{"content":"{\"items\":[]}"}}]}""")
                        }
                        return MockResponse().setResponseCode(429)
                    }
                }
                server.start(InetAddress.getByName("127.0.0.1"), 0)
                fun url(path: String) = server.url(path).newBuilder().host("127.0.0.1").build()
                fun config(model: String) = ApiConfig(url("/v1").toString(), apiKey = "synthetic-only", model = model)
                val http = OkHttpClient.Builder().build().apply { dispatcher.maxRequests = 1 }
                val held = if (!written) http.newCall(Request.Builder().url(url("/hold")).build()).also {
                    it.enqueue(object : Callback {
                        override fun onFailure(call: Call, e: IOException) = Unit
                        override fun onResponse(call: Call, response: Response) = response.close()
                    })
                } else null
                try {
                    if (!written) assertEquals("GET", server.takeRequest(5, SECONDS)?.method)
                    val run = async(Dispatchers.Default) {
                        StoredContentEpoch.scoped(db) {
                            BriefingWorker.executeTicket(db, ticket.id, ticket.window, ticket.ticket, "synthetic-shared", clock, { snapshot }) { claim ->
                                val current: suspend () -> Boolean = { BriefDurablePlanStore.isCurrent(db, claim) { snapshot } }
                                val transport = OpenAiCompatibleClient(http, transportRetry = false, beforeRequest = {
                                    if (!current()) throw ObsoleteBriefTicket()
                                })
                                val shared = GuardedScheduledBriefClient(transport, current)
                                assertTrue(BriefingWorker.autoPrepare(false, 0, claim.row.expectedAt, clock()))
                                val auto = AutoMemoPipeline(db, shared, { config("auto-fixture") }, clock, { date.toString() }).run()
                                val brief = BriefingPipeline(db, shared, { config("brief-fixture") }, clock, { date.toString() })
                                    .generateSlice("MORNING", historicalUpperBoundTs = claim.row.expectedAt, scheduledBizDate = date.toString())
                                Witness(auto, brief.state, brief.permanent, shared.ambiguousOutcome,
                                    BriefingWorker.shouldRetry(brief.state, brief.permanent, 0, shared.ambiguousOutcome))
                            }
                        }
                    }
                    if (written) {
                        val first = requireNotNull(server.takeRequest(5, SECONDS))
                        val body = first.body.readUtf8()
                        assertEquals("POST", first.method)
                        assertTrue(a in body && b in body && "auto-fixture" in body)
                    } else {
                        withTimeout(8_000) { while (http.dispatcher.queuedCallsCount() != 1) delay(10) }
                    }
                    repo.markRecalled(one)
                    held?.cancel()
                    respondToAuto.countDown()
                    val witness = requireNotNull(withTimeout(12_000) { run.await() })
                    assertEquals(if (written) AutoMemoPipeline.Outcome.Nothing else AutoMemoPipeline.Outcome.Busy, witness.auto)
                    assertEquals("FAILED", witness.state)
                    assertFalse(witness.permanent)
                    assertTrue(BriefingWorker.shouldRetry(witness.state, witness.permanent, 0, false))
                    assertEquals("only the real prior body is ambiguous", written, witness.accumulated)
                    assertEquals("allow retry only after the definitely unsent prepass", !written, witness.shouldRetry)
                    val brief = requireNotNull(server.takeRequest(3, SECONDS))
                    assertEquals("POST", brief.method)
                    val body = brief.body.readUtf8()
                    assertTrue(b in body && "brief-fixture" in body)
                    assertFalse(a in body || "auto-fixture" in body)
                    assertNull(server.takeRequest(250, MILLISECONDS))
                    assertEquals(2, server.requestCount)
                } finally { respondToAuto.countDown(); held?.cancel() }
            }
        } finally { db.close() }
    }
}
