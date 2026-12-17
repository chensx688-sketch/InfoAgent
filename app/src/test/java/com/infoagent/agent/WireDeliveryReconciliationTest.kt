package com.infoagent.agent

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.repo.IncomingMessage
import com.infoagent.data.repo.IngestResult
import com.infoagent.data.repo.MessageRepository
import com.infoagent.data.util.DayBoundary
import com.infoagent.remind.GuardedScheduledBriefClient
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
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit.MILLISECONDS
import java.util.concurrent.TimeUnit.SECONDS

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class WireDeliveryReconciliationTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext<Context>()
    private val day = "2026-12-17"
    private val now = DayBoundary.dayRange(day)[0] + 11 * 3_600_000L
    private val a = "请今天14:30前把合成撤回甲测量报告发给我"
    private val b = "请今天14:30前把合成保留乙测量报告发给我"
    private val c = "请今天14:30前把合成新到丙测量报告发给我"

    private suspend fun seed(db: InfoAgentDatabase, role: String, text: String, ts: Long): Long =
        (MessageRepository(db).ingest(IncomingMessage("wechat", role, role, "合成发送人", "IN", "text", text,
            ts, conversationToken = role, reportedMessageTime = ts)) as IngestResult.Created).id

    private suspend fun deferred(db: InfoAgentDatabase): Pair<Long, Long> {
        val one = seed(db, "合成甲", a, now - 3_000)
        val two = seed(db, "合成乙", b, now - 2_000)
        BriefOverflowStore(db).record(db.messageDao().byIds(listOf(one, two)), emptyList(), null, now)
        return one to two
    }

    private fun config(server: MockWebServer) = ApiConfig(
        server.url("/v1").newBuilder().host("127.0.0.1").build().toString(), apiKey = "synthetic-only", model = "fixture",
    )

    private fun response(inner: String): MockResponse =
        MockResponse().setBody(JSONObject()
            .put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("content", inner))))
            .put("usage", JSONObject().put("prompt_tokens", 17).put("completion_tokens", 5)).toString())

    private fun briefOutput() = response("""{"window":"MANUAL","wechat_points":[],"memo_status":{"done":0},"plan":{"timeline":[]}}""")
    private fun memoOutput(id: Long, title: String): MockResponse {
        val groundedDue = java.time.Instant.ofEpochMilli(DayBoundary.dayRange(day)[0])
            .atZone(DayBoundary.zone).withHour(14).withMinute(30).toOffsetDateTime().toString()
        return response(JSONObject().put("items", JSONArray().put(JSONObject().put("title", title)
            .put("due", groundedDue).put("source_msg_ids", JSONArray().put(id)))).toString())
    }

    private fun brief(db: InfoAgentDatabase, http: OkHttpClient, server: MockWebServer, scheduled: Boolean): BriefingPipeline {
        val transport = OpenAiCompatibleClient(http, transportRetry = !scheduled)
        val client = if (scheduled) GuardedScheduledBriefClient(transport) { true } else transport
        return BriefingPipeline(db, client, { config(server) }, { now }, { day })
    }
    private suspend fun generate(pipeline: BriefingPipeline, scheduled: Boolean): SliceRun =
        if (scheduled) pipeline.generateSlice("MORNING", force = true, historicalUpperBoundTs = now, scheduledBizDate = day)
        else pipeline.generateSlice("MANUAL", force = true)
    private fun auto(db: InfoAgentDatabase, http: OkHttpClient, server: MockWebServer, scheduled: Boolean): AutoMemoPipeline {
        val transport = OpenAiCompatibleClient(http, transportRetry = false)
        val client = if (scheduled) GuardedScheduledBriefClient(transport) { true } else transport
        return AutoMemoPipeline(db, client, { config(server) }, { now }, { day })
    }

    @Test fun definitelyUnsentOfferReturnsOnlyEligibleNeighborAndNextBriefConsumesItOnce() = unsentBrief(false)
    @Test fun scheduledWrapperZeroWriteRequeuesOnlyEligibleClaimAndNextSlotConsumesItOnce() = unsentBrief(true)

    private fun unsentBrief(scheduled: Boolean) = runBlocking<Unit> {
        val db = InfoAgentDatabase.build(context, "brief-offer-unsent-synthetic-$scheduled.db")
        try {
            val (one, two) = deferred(db)
            MockWebServer().use { server ->
                server.start(InetAddress.getByName("127.0.0.1"), 0)
                server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
                server.enqueue(briefOutput())
                val http = OkHttpClient.Builder().build().apply { dispatcher.maxRequests = 1 }
                val hold = http.newCall(Request.Builder()
                    .url(server.url("/hold").newBuilder().host("127.0.0.1").build()).build())
                hold.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) = Unit
                    override fun onResponse(call: Call, response: Response) = response.close()
                })
                try {
                    assertEquals("GET", server.takeRequest(5, SECONDS)?.method)
                    val pipeline = brief(db, http, server, scheduled)
                    val queued = async { generate(pipeline, scheduled) }
                    withTimeout(8_000) { while (http.dispatcher.queuedCallsCount() != 1) delay(10) }
                    val claimed = db.briefOverflowDao().receipts(listOf(one, two))
                    assertEquals(setOf("OFFERED"), claimed.map { it.state }.toSet())
                    val offer = requireNotNull(claimed.map { it.offer }.toSet().single())
                    MessageRepository(db).markRecalled(one)
                    hold.cancel()
                    assertEquals("SKIPPED", withTimeout(10_000) { queued.await() }.state)
                    assertNull(server.takeRequest(250, MILLISECONDS))
                    assertEquals(1, server.requestCount)
                    val resumed = db.briefOverflowDao().receipts(listOf(one, two)).associateBy { it.messageId }
                    assertEquals("WITHHELD", resumed.getValue(one).state)
                    assertEquals("QUEUED", resumed.getValue(two).state)
                    assertTrue(db.briefOverflowDao().offered(offer).isEmpty())
                    val next = generate(pipeline, scheduled)
                    assertEquals("OK", next.state)
                    val post = requireNotNull(server.takeRequest(3, SECONDS))
                    assertEquals("POST", post.method)
                    val body = post.body.readUtf8()
                    assertTrue(b in body)
                    assertFalse(a in body)
                    assertEquals("APPLIED", db.briefOverflowDao().receipts(listOf(two)).single().state)
                    assertEquals("SKIPPED", generate(pipeline, scheduled).state)
                    assertNull(server.takeRequest(250, MILLISECONDS))
                    assertEquals(2, server.requestCount)
                } finally { hold.cancel() }
            }
        } finally { db.close() }
    }

    @Test fun alreadyWrittenBriefOfferIsNotAutomaticallyReplayedWhenReplyLosesAuthority() = lateBrief(false)
    @Test fun scheduledWrapperStillRetainsAnAlreadyWrittenOffer() = lateBrief(true)

    private fun lateBrief(scheduled: Boolean) = runBlocking<Unit> {
        val db = InfoAgentDatabase.build(context, "brief-offer-written-synthetic-$scheduled.db")
        try {
            val (one, two) = deferred(db)
            MockWebServer().use { server ->
                val replyGate = CountDownLatch(1)
                server.dispatcher = object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        if (!replyGate.await(8, SECONDS)) return MockResponse().setResponseCode(504)
                        return briefOutput()
                    }
                }
                server.start(InetAddress.getByName("127.0.0.1"), 0)
                try {
                    val pipeline = brief(db, OkHttpClient(), server, scheduled)
                    val running = async(Dispatchers.Default) { generate(pipeline, scheduled) }
                    val delivered = requireNotNull(server.takeRequest(5, SECONDS))
                    val sent = delivered.body.readUtf8()
                    assertEquals("POST", delivered.method)
                    assertTrue(a in sent && b in sent)
                    MessageRepository(db).markRecalled(one)
                    replyGate.countDown()
                    assertEquals("SKIPPED", withTimeout(10_000) { running.await() }.state)
                    assertTrue(db.briefSliceDao().listByDay(day).none { it.state == "OK" })
                    val rows = db.briefOverflowDao().receipts(listOf(one, two))
                    assertEquals(setOf("OFFERED"), rows.map { it.state }.toSet())
                    assertNotNull(rows.map { it.offer }.toSet().single())
                    assertEquals("SKIPPED", generate(pipeline, scheduled).state)
                    assertNull(server.takeRequest(250, MILLISECONDS))
                    assertEquals("possibly delivered B must not be replayed", 1, server.requestCount)
                } finally { replyGate.countDown() }
            }
        } finally { db.close() }
    }

    @Test fun alreadyReceivedAutoMemoBatchIsTerminalWithoutDerivedOutputOrPayingForNeighborAgain() = lateAuto(false)
    @Test fun scheduledAutoMemoWrapperStillRecordsAlreadyReceivedBatchAndNeverReplaysNeighbor() = lateAuto(true)

    private fun lateAuto(scheduled: Boolean) = runBlocking<Unit> {
        val db = InfoAgentDatabase.build(context, "auto-offer-written-synthetic-$scheduled.db")
        try {
            val one = seed(db, "合成甲", a, now - 3_000)
            val two = seed(db, "合成乙", b, now - 2_000)
            MockWebServer().use { server ->
                val replyGate = CountDownLatch(1)
                val nextId = java.util.concurrent.atomic.AtomicLong(0)
                val calls = java.util.concurrent.atomic.AtomicInteger()
                server.dispatcher = object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        if (calls.incrementAndGet() == 1) {
                            if (!replyGate.await(8, SECONDS)) return MockResponse().setResponseCode(504)
                            return memoOutput(two, "不应落库的已尝试邻项")
                        }
                        return memoOutput(nextId.get(), "发送合成新到报告")
                    }
                }
                server.start(InetAddress.getByName("127.0.0.1"), 0)
                try {
                    val pipeline = auto(db, OkHttpClient(), server, scheduled)
                    val running = async(Dispatchers.Default) { pipeline.run() }
                    val delivered = requireNotNull(server.takeRequest(5, SECONDS))
                    val firstBody = delivered.body.readUtf8()
                    assertEquals("POST", delivered.method)
                    assertTrue(a in firstBody && b in firstBody)
                    MessageRepository(db).markRecalled(one)
                    val three = seed(db, "合成丙", c, now - 1_000)
                    nextId.set(three)
                    replyGate.countDown()
                    val stopped = withTimeout(10_000) { running.await() }
                    assertEquals(AutoMemoPipeline.Outcome.Nothing, stopped)
                    assertEquals(ListenableWorker.Result.success(), AutoMemoWorker.resultFor(stopped, 0))
                    assertTrue(AutoMemoWorker.shouldContinue(stopped))
                    assertTrue(db.memoDao().list(day, "TEMP").isEmpty())
                    assertEquals(0L, db.agentDao().autoMemoProgress() ?: 0L)
                    val receipt = JSONObject(db.agentDao().jobsByState("WIRE_DISCARDED", 5).single().resultJson.orEmpty())
                    assertEquals(2, receipt.getJSONArray("attempted").length())
                    assertEquals(1, receipt.getInt("attempts"))
                    assertEquals("unknown", receipt.getString("usage"))
                    assertFalse(receipt.toString().contains(b))
                    val afterDiscard = requireNotNull(db.agentDao().budgetOf(day, BudgetGuard.USE_AUTO_MEMO))
                    assertEquals(1L, afterDiscard.count)
                    assertEquals(0L, afterDiscard.tokensIn)
                    val next = pipeline.run()
                    assertTrue("fresh C must still produce a valid memo: $next", next is AutoMemoPipeline.Outcome.Created)
                    assertEquals(1, (next as AutoMemoPipeline.Outcome.Created).count)
                    val second = requireNotNull(server.takeRequest(3, SECONDS))
                    val body = second.body.readUtf8()
                    assertEquals("POST", second.method)
                    assertTrue(c in body)
                    assertFalse(a in body || b in body)
                    assertEquals(listOf("发送合成新到报告"), db.memoDao().list(day, "TEMP").map { it.text })
                    assertEquals(2L, db.agentDao().budgetOf(day, BudgetGuard.USE_AUTO_MEMO)?.count)
                    assertEquals(17L, db.agentDao().budgetOf(day, BudgetGuard.USE_AUTO_MEMO)?.tokensIn)
                    assertEquals(AutoMemoPipeline.Outcome.Nothing, pipeline.run())
                    assertNull(server.takeRequest(250, MILLISECONDS))
                    assertEquals(2, server.requestCount)
                } finally { replyGate.countDown() }
            }
        } finally { db.close() }
    }
}
