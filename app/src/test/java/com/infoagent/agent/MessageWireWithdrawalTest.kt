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
import okio.Buffer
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
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class MessageWireWithdrawalTest {
    private enum class Path { SLICE, LEGACY_BRIEF, AUTO }
    private val context: Context get() = ApplicationProvider.getApplicationContext<Context>()
    private val day = "2026-12-17"
    private val now = DayBoundary.dayRange(day)[0] + 11 * 3_600_000L
    private val selected = "请今天14:30前把合成测量报告发给我"
    private val unrelated = "哈哈哈哈晚安"

    @Test fun selectedBriefSliceRecallAfterQueueNeverStartsPost() = queued(Path.SLICE, true)
    @Test fun selectedLegacyBriefRecallAfterQueueNeverStartsPost() = queued(Path.LEGACY_BRIEF, true)
    @Test fun selectedAutoMemoRecallAfterQueueNeverStartsPostAndDoesNotAdvanceCursor() = queued(Path.AUTO, true)
    @Test fun unselectedRecallDoesNotStopValidBriefSlice() = queued(Path.SLICE, false)
    @Test fun unselectedRecallDoesNotStopValidAutoMemo() = queued(Path.AUTO, false)
    @Test fun scheduledAutoPrepareZeroWriteDoesNotChargeAndNeighborRemainsEligible() = queued(Path.AUTO, true, scheduled = true, recoverNeighbor = true)
    @Test fun scheduledAutoPrepareRetriesNoneOnUnrelatedWithdrawalButAllowsItsValidPost() = queued(Path.AUTO, false, scheduled = true)
    @Test fun briefRechecksActualReadyBodyBeforeFirstByte() = bodyReady(Path.SLICE)
    @Test fun autoMemoRechecksActualReadyBodyBeforeFirstByte() = bodyReady(Path.AUTO)

    @Test fun sameIdAndTimeCannotSubstituteAnotherChannelButDuplicateDeliveryIsNotRevocation() = runBlocking<Unit> {
        val db = InfoAgentDatabase.build(context, "msg-wire-replaced-identity.db")
        try {
            val id = seed(db, "合成同名对话", selected, now - 1_000)
            val row = requireNotNull(db.messageDao().findById(id))
            val guard = MessageWireSources(db, listOf(row))
            db.messageDao().touchLastTs(row.dedupKey, now)
            guard.ensure()
            db.messageDao().deleteById(id)
            assertEquals(id, db.messageDao().insert(row.copy(appSource = "qq", conversationToken = "test/qq",
                dedupKey = "same-id-replacement-other-app")))
            assertTrue(runCatching { guard.ensure() }.exceptionOrNull() is MessageWireSources.Changed)
        } finally { db.close() }
    }

    private suspend fun seed(db: InfoAgentDatabase, peer: String, text: String, ts: Long): Long =
        (MessageRepository(db).ingest(IncomingMessage("wechat", peer, peer, "合成发送者", "IN", "text",
            text, ts, conversationToken = "test/$peer", reportedMessageTime = ts)) as IngestResult.Created).id

    private fun selectedPort(server: MockWebServer, path: String) =
        server.url(path).newBuilder().host("127.0.0.1").build()
    private fun config(server: MockWebServer) =
        ApiConfig(baseUrl = selectedPort(server, "/v1").toString(), apiKey = "synthetic-only", model = "fixture")

    private fun reply(path: Path): MockResponse {
        val payload = if (path == Path.AUTO) """{"items":[],"skip":true}"""
        else """{"window":"MANUAL","wechat_points":[],"memo_status":{"done":0},"plan":{"timeline":[]},"recommendations":[]}"""
        return MockResponse().setBody(JSONObject().put("choices", org.json.JSONArray().put(
            JSONObject().put("message", JSONObject().put("content", payload)),
        )).toString())
    }

    private suspend fun run(path: Path, db: InfoAgentDatabase, http: OkHttpClient, config: ApiConfig, scheduled: Boolean = false): Any {
        val transport = OpenAiCompatibleClient(http, transportRetry = path != Path.AUTO && !scheduled)
        val client = if (scheduled) GuardedScheduledBriefClient(transport) { true } else transport
        return when (path) {
            Path.SLICE -> BriefingPipeline(db, client, { config }, { now }, { day })
                .generateSlice("MANUAL", force = true)
            Path.LEGACY_BRIEF -> BriefingPipeline(db, client, { config }, { now }, { day })
                .generate("MANUAL", manual = true, force = true)
            Path.AUTO -> AutoMemoPipeline(db, client, { config }, { now }, { day }).run()
        }
    }

    private suspend fun assertStopped(path: Path, result: Any, db: InfoAgentDatabase) {
        when (path) {
            Path.SLICE -> {
                result as SliceRun
                assertEquals("SKIPPED", result.state)
                assertTrue(result.error.orEmpty(), result.error.orEmpty().contains("原消息已撤回"))
                assertNull(result.brief)
                assertEquals(0L, db.briefSliceDao().maxCoveredId(day) ?: 0)
            }
            Path.LEGACY_BRIEF -> {
                result as BriefRun
                assertNull(result.brief)
                assertTrue(result.error.orEmpty(), result.error.orEmpty().contains("原消息已撤回"))
            }
            Path.AUTO -> {
                assertEquals(AutoMemoPipeline.Outcome.Busy, result)
                assertEquals(0L, db.agentDao().autoMemoProgress() ?: 0)
                assertEquals(0L, db.agentDao().budgetOf(day, BudgetGuard.USE_AUTO_MEMO)?.count ?: 0L)
                val job = db.agentDao().jobsByState("PAUSED", 5).single()
                val diagnostic = JSONObject(job.resultJson.orEmpty())
                assertEquals("wire_source_changed", diagnostic.getString("reason"))
                assertEquals(0, diagnostic.getInt("attempts"))
            }
        }
    }

    private fun queued(
        path: Path, targetSelected: Boolean, scheduled: Boolean = false, recoverNeighbor: Boolean = false,
    ) = runBlocking<Unit> {
        val db = InfoAgentDatabase.build(context, "msg-wire-${path.name}-$targetSelected-$scheduled.db")
        try {
            val selectedId = seed(db, "待发会话", selected, now - 2_000)
            val surviving = "请今天15:30前把合成后继测量材料发给我"
            val unrelatedId = seed(db, "另一会话", if (recoverNeighbor) surviving else unrelated, now - 1_000)
            MockWebServer().use { server ->
                server.start(InetAddress.getByName("127.0.0.1"), 0)
                server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
                server.enqueue(reply(path))
                val http = OkHttpClient.Builder().build().apply { dispatcher.maxRequests = 1 }
                val held = http.newCall(Request.Builder().url(selectedPort(server, "/hold-only")).build())
                held.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) = Unit
                    override fun onResponse(call: Call, response: Response) = response.close()
                })
                try {
                    assertEquals("GET", server.takeRequest(5, SECONDS)?.method)
                    val pending = async { run(path, db, http, config(server), scheduled) }
                    withTimeout(8_000) { while (http.dispatcher.queuedCallsCount() != 1) delay(10) }
                    val revokedId = if (targetSelected) selectedId else unrelatedId
                    MessageRepository(db).markRecalled(revokedId)
                    assertEquals(1L, db.messageDao().findById(revokedId)?.recalled)
                    held.cancel()
                    val result = withTimeout(12_000) { pending.await() }
                    if (targetSelected) {
                        assertStopped(path, result, db)
                        assertNull("no late POST can leave the queue", server.takeRequest(300, java.util.concurrent.TimeUnit.MILLISECONDS))
                        assertEquals(1, server.requestCount)
                        if (recoverNeighbor) {
                            assertEquals(AutoMemoPipeline.Outcome.Nothing, run(path, db, http, config(server), scheduled))
                            val post = requireNotNull(server.takeRequest(3, SECONDS))
                            assertEquals("POST", post.method)
                            val body = post.body.readUtf8()
                            assertTrue(surviving in body)
                            assertFalse(selected in body)
                            assertEquals(1L, db.agentDao().budgetOf(day, BudgetGuard.USE_AUTO_MEMO)?.count)
                            assertEquals(2, server.requestCount)
                        }
                    } else {
                        if (path == Path.SLICE) assertEquals("OK", (result as SliceRun).state)
                        if (path == Path.AUTO) assertEquals(AutoMemoPipeline.Outcome.Nothing, result)
                        val post = requireNotNull(server.takeRequest(3, SECONDS))
                        assertEquals("POST", post.method)
                        val body = post.body.readUtf8()
                        assertTrue(selected in body)
                        assertFalse(unrelated in body)
                        assertEquals(2, server.requestCount)
                    }
                } finally { held.cancel() }
            }
        } finally {
            db.close()
        }
    }

    private fun bodyReady(path: Path) = runBlocking<Unit> {
        val db = InfoAgentDatabase.build(context, "msg-wire-body-${path.name}.db")
        try {
            val target = seed(db, "正文就绪", selected, now - 2_000)
            val admitted = CompletableDeferred<Unit>()
            val canWrite = CountDownLatch(1)
            val bytes = AtomicLong(-1)
            val observedGuard = CompletableDeferred<Throwable?>()
            MockWebServer().use { server ->
                server.start(InetAddress.getByName("127.0.0.1"), 0)
                val http = OkHttpClient.Builder().addInterceptor { chain ->
                    // The production guarded client adds its application check ahead of
                    // this interceptor. The chosen real RequestBody is ready, with no
                    // more application checks between this gate and writeTo.
                    val wireBody = requireNotNull(chain.request().body)
                    admitted.complete(Unit)
                    if (!canWrite.await(8, SECONDS)) throw IOException("合成正文闸超时")
                    val sink = Buffer()
                    val failure = runCatching { wireBody.writeTo(sink) }.exceptionOrNull()
                    bytes.set(sink.size)
                    observedGuard.complete(failure)
                    throw (failure as? IOException ?: IOException("synthetic boundary stopped"))
                }.build()
                try {
                    val pending = async { run(path, db, http, config(server)) }
                    withTimeout(8_000) { admitted.await() }
                    MessageRepository(db).markRecalled(target)
                    canWrite.countDown()
                    assertStopped(path, withTimeout(12_000) { pending.await() }, db)
                    assertTrue(withTimeout(3_000) { observedGuard.await() } is MessageWireSources.Changed)
                    assertEquals("not a single payload byte after recall", 0L, bytes.get())
                    assertEquals(0, server.requestCount)
                } finally { canWrite.countDown() }
            }
        } finally {
            db.close()
        }
    }
}
