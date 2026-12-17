package com.infoagent.agent

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.repo.IncomingMessage
import com.infoagent.data.repo.IngestResult
import com.infoagent.data.repo.MessageRepository
import com.infoagent.data.util.DayBoundary
import com.infoagent.remind.GuardedScheduledBriefClient
import kotlinx.coroutines.CompletableDeferred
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
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.TimeUnit.MILLISECONDS
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class WireCompatibilityAttemptTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext<Context>()
    private val day = "2026-12-17"
    private val now = DayBoundary.dayRange(day)[0] + 11 * 3_600_000L
    private val a = "请今天14:30前把合成撤回甲测量报告发给我"
    private val b = "请今天14:30前把合成保留乙测量报告发给我"

    private suspend fun seed(db: InfoAgentDatabase, peer: String, text: String, at: Long) =
        (MessageRepository(db).ingest(IncomingMessage("wechat", peer, peer, "合成发送者", "IN", "text", text,
            at, conversationToken = "proof/$peer", reportedMessageTime = at)) as IngestResult.Created).id

    @Test fun positiveEvidenceSettlesOnlyItsOwnAttemptAndOpaqueWrapperNeverSelfCertifies() {
        val delivery = WireBodyDelivery()
        val unknown = delivery.newAttempt().also { it.begin() }
        delivery.newAttempt().also { it.begin(); it.rejectCompatibility() }
        assertTrue(delivery.mayHaveStarted())
        unknown.rejectCompatibility()
        assertFalse(delivery.mayHaveStarted())
        val unknownClient = GuardedScheduledBriefClient(object : AgentClient {
            override suspend fun complete(config: ApiConfig, messages: List<ChatMessage>, onDelta: ((String) -> Unit)?) =
                error("this fixture is never sent")
            override fun cancel() = Unit
        }) { true }
        delivery.entering(unknownClient)
        assertTrue("unknown delegates cannot claim an observed zero-write path", delivery.mayHaveStarted())
        assertTrue(WireBodyDelivery.observesRealBody(GuardedScheduledBriefClient(OpenAiCompatibleClient()) { true }))
    }

    @Test fun explicit400ThenRealQueuedVariantRecallWritesNothingElseAndEligibleNeighborCanRescan() =
        compatibility(rejected = true)

    @Test fun firstBodyAlreadyReceivedButResponseTimedOutKeepsOfferEvenWhenNextQueuedAttemptWritesNothing() =
        compatibility(rejected = false)

    @Test fun providerDetailsCannotConvertAnUnknownUpstreamResultIntoACompatibilityRejection() =
        authorityBetweenVariants(
            """{"error":{"message":"unknown upstream processing state","details":{"parameter":"response_format"}}}""",
            proven = false,
        )

    @Test fun maxTokensWithAnUnknownProcessingResultStillKeepsTheAlreadyWrittenAttempt() =
        authorityBetweenVariants(
            """{"error":{"message":"unknown upstream processing state","details":{"max_tokens":"max_completion_tokens"}}}""",
            proven = false,
        )

    @Test fun explicitStructuredMaxTokensRejectionPermitsRescanWhenNextVariantLosesAuthorityBeforeEnqueue() =
        authorityBetweenVariants(
            """{"error":{"code":"unsupported_parameter","param":"max_tokens","message":"unsupported max_tokens"}}""",
            proven = true,
        )

    @Test fun onlyExactNamedAndActuallySentFieldRejectionsCanSettle() {
        val allowed = setOf("response_format", "max_tokens")
        assertTrue(ProviderCompatibilityRejection.matches("""{"error":"unsupported response_format"}""", allowed))
        assertTrue(ProviderCompatibilityRejection.matches(
            """{"error":{"message":"Unsupported parameter: 'max_tokens' is not supported with this model. Use 'max_completion_tokens' instead."}}""",
            allowed,
        ))
        assertTrue(ProviderCompatibilityRejection.matches(
            """{"error":{"code":"unsupported_parameter","param":"response_format"}}""", allowed,
        ))
        assertFalse(ProviderCompatibilityRejection.matches(
            """{"error":{"code":"unsupported_parameter","param":"stream_options"}}""", allowed,
        ))
        assertFalse(ProviderCompatibilityRejection.matches(
            """{"error":{"code":"upstream_state_unknown","param":"response_format","message":"Unknown upstream outcome for response_format"}}""",
            allowed,
        ))
        assertFalse(ProviderCompatibilityRejection.matches(
            """{"error":{"message":"unsupported response_format; previous model may have already processed the request"}}""",
            allowed,
        ))
        assertFalse(ProviderCompatibilityRejection.matches(
            """{"error":{"message":"use max_completion_tokens instead of max_tokens", "details":"processing not known"}}""",
            allowed,
        ))
        assertFalse(ProviderCompatibilityRejection.matches(
            """{"error":"unsupported response_format"} trailing unknown response""", allowed,
        ))
    }

    private fun authorityBetweenVariants(rejection: String, proven: Boolean) = runBlocking<Unit> {
        val db = InfoAgentDatabase.build(context, "wire-between-variants-" + rejection.hashCode() + ".db")
        try {
            val one = seed(db, "合成甲", a, now - 2_000)
            val two = seed(db, "合成乙", b, now - 1_000)
            MockWebServer().use { server ->
                server.start(InetAddress.getByName("127.0.0.1"), 0)
                server.enqueue(MockResponse().setResponseCode(400).setBody(rejection))
                server.enqueue(MockResponse().setBody(
                    """{"choices":[{"message":{"content":"{\"items\":[],\"skip\":true}"}}]}""",
                ))
                val entries = AtomicInteger()
                val transport = OpenAiCompatibleClient(OkHttpClient(), transportRetry = false, beforeRequest = {
                    // Variant entry begins but ensureDispatch runs before a permit is created.
                    if (entries.incrementAndGet() == 2) MessageRepository(db).markRecalled(one)
                })
                val conf = ApiConfig(server.url("/v1").newBuilder().host("127.0.0.1").build().toString(),
                    apiKey = "synthetic-only", model = "fixture")
                val auto = AutoMemoPipeline(db, GuardedScheduledBriefClient(transport) { true },
                    { conf }, { now }, { day })
                val outcome = withTimeout(10_000) { auto.run() }
                assertEquals(2, entries.get())
                assertEquals(1, server.requestCount)
                val delivered = requireNotNull(server.takeRequest(4, SECONDS))
                assertEquals("POST", delivered.method)
                val body = delivered.body.readUtf8()
                assertTrue(a in body && b in body)
                assertEquals(0L, db.agentDao().autoMemoProgress() ?: 0L)
                val jobs = db.agentDao().jobsByState("WIRE_DISCARDED", 10)
                val attempts = db.agentDao().budgetOf(day, BudgetGuard.USE_AUTO_MEMO)?.count ?: 0L
                if (proven) {
                    assertEquals(AutoMemoPipeline.Outcome.Busy, outcome)
                    assertTrue(jobs.isEmpty())
                    assertEquals(0L, attempts)
                    assertEquals(AutoMemoPipeline.Outcome.Nothing, withTimeout(10_000) { auto.run() })
                    val allowedNext = requireNotNull(server.takeRequest(4, SECONDS)).body.readUtf8()
                    assertFalse(a in allowedNext)
                    assertTrue(b in allowedNext)
                    assertEquals(2, server.requestCount)
                } else {
                    assertEquals(AutoMemoPipeline.Outcome.Nothing, outcome)
                    assertEquals(1, jobs.size)
                    assertEquals(1L, attempts)
                    assertTrue(db.memoDao().list(day, "TEMP").isEmpty())
                    assertEquals(listOf(two), db.messageDao().byIds(listOf(two)).map { it.id })
                    assertEquals(AutoMemoPipeline.Outcome.Nothing, withTimeout(10_000) { auto.run() })
                    assertNull("do not repeat the already attempted neighbor", server.takeRequest(250, MILLISECONDS))
                    assertEquals(1, server.requestCount)
                }
            }
        } finally { db.close() }
    }

    private fun compatibility(rejected: Boolean) = runBlocking<Unit> {
        val db = InfoAgentDatabase.build(context, "wire-per-attempt-$rejected.db")
        try {
            val one = seed(db, "合成甲", a, now - 2_000)
            val two = seed(db, "合成乙", b, now - 1_000)
            if (!rejected) BriefOverflowStore(db).record(db.messageDao().byIds(listOf(one, two)), emptyList(), null, now)
            MockWebServer().use { server ->
                server.start(InetAddress.getByName("127.0.0.1"), 0)
                server.enqueue(if (rejected) MockResponse().setResponseCode(400)
                    .setBody("""{"error":{"message":"unsupported response_format"}}""")
                else MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
                server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)) // slow fixture GET slot
                server.enqueue(MockResponse().setBody(
                    """{"choices":[{"message":{"content":"{\"items\":[],\"skip\":true}"}}]}""",
                ))
                val http = OkHttpClient.Builder().readTimeout(if (rejected) 10_000 else 500, MILLISECONDS).build()
                    .apply { dispatcher.maxRequests = 1 }
                // This client uses the same Dispatcher but the holding GET has no short read timeout.
                val holdingClient = http.newBuilder().readTimeout(12, SECONDS).build()
                val held = AtomicReference<Call>()
                val slotObserved = CompletableDeferred<Unit>()
                val entries = AtomicInteger()
                val transport = OpenAiCompatibleClient(http, transportRetry = !rejected, beforeRequest = {
                    if (entries.incrementAndGet() == 2) {
                        val hold = holdingClient.newCall(Request.Builder()
                            .url(server.url("/hold-next-variant").newBuilder().host("127.0.0.1").build()).build())
                        held.set(hold)
                        hold.enqueue(object : Callback {
                            override fun onFailure(call: Call, e: IOException) = Unit
                            override fun onResponse(call: Call, response: Response) = response.close()
                        })
                        withTimeout(7_000) { slotObserved.await() }
                    }
                })
                val conf = ApiConfig(server.url("/v1").newBuilder().host("127.0.0.1").build().toString(),
                    apiKey = "synthetic-only", model = "fixture")
                val auto = AutoMemoPipeline(db, GuardedScheduledBriefClient(transport) { true },
                    { conf }, { now }, { day })
                val brief = BriefingPipeline(db, transport, { conf }, { now }, { day })
                try {
                    val active = async(Dispatchers.Default) {
                        if (rejected) auto.run() else brief.generateSlice("MANUAL", force = true)
                    }
                    val first = requireNotNull(server.takeRequest(5, SECONDS))
                    assertEquals("POST", first.method)
                    val body = first.body.readUtf8()
                    assertTrue(a in body && b in body)
                    if (rejected) assertTrue("the rejected protocol was actually JSON-mode", "response_format" in body)
                    assertEquals("GET", server.takeRequest(7, SECONDS)?.method)
                    slotObserved.complete(Unit)
                    withTimeout(7_000) { while (http.dispatcher.queuedCallsCount() != 1) delay(10) }
                    MessageRepository(db).markRecalled(one)
                    held.get()?.cancel()
                    val stopped = withTimeout(10_000) { active.await() }
                    assertNull(server.takeRequest(250, MILLISECONDS))
                    assertEquals("no second POST after the selected source was revoked", 2, server.requestCount)
                    assertEquals(2, entries.get())
                    if (rejected) {
                        assertEquals(AutoMemoPipeline.Outcome.Busy, stopped)
                        assertEquals(0L, db.agentDao().budgetOf(day, BudgetGuard.USE_AUTO_MEMO)?.count ?: 0L)
                        assertEquals(0L, db.agentDao().autoMemoProgress() ?: 0L)
                        assertTrue(db.agentDao().jobsByState("WIRE_DISCARDED", 5).isEmpty())
                        assertEquals(AutoMemoPipeline.Outcome.Nothing, auto.run())
                        val survivor = requireNotNull(server.takeRequest(4, SECONDS))
                        assertEquals("POST", survivor.method)
                        val stillAllowed = survivor.body.readUtf8()
                        assertTrue(b in stillAllowed)
                        assertFalse(a in stillAllowed)
                        assertEquals(1L, db.agentDao().budgetOf(day, BudgetGuard.USE_AUTO_MEMO)?.count)
                        assertEquals(3, server.requestCount)
                    } else {
                        assertEquals("SKIPPED", (stopped as SliceRun).state)
                        assertEquals(setOf("OFFERED"), db.briefOverflowDao().receipts(listOf(one, two)).map { it.state }.toSet())
                        assertEquals("SKIPPED", brief.generateSlice("MANUAL", force = true).state)
                        assertNull("unknown delivery cannot replay the neighbor", server.takeRequest(250, MILLISECONDS))
                        assertEquals(2, server.requestCount)
                    }
                } finally {
                    held.get()?.cancel()
                    slotObserved.complete(Unit)
                }
            }
        } finally { db.close() }
    }
}
