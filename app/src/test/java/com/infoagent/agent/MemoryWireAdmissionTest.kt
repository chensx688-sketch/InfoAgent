package com.infoagent.agent

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.MemoryFactEntity
import com.infoagent.data.db.MemoryMemoApproval
import com.infoagent.data.repo.MemoryForgetStore
import com.infoagent.data.repo.MemoRepository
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
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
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
class MemoryWireAdmissionTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private enum class Case { ONE, ALL, MIDNIGHT, UNRELATED, FORGET }
    private val today = "2026-11-04"
    private val tomorrow = "2026-11-05"
    private val sample = "合成手写内容仅可在当前日期发送"

    @Test fun revokingExactMemoWhileQueuedCancelsBeforePost() = queued(Case.ONE)
    @Test fun closingNightlyPermissionWhileQueuedCancelsBeforePost() = queued(Case.ALL)
    @Test fun stayingQueuedUntilMidnightCannotStartPost() = queued(Case.MIDNIGHT)
    @Test fun staleUnrelatedApprovalDoesNotCancelAValidCurrentPost() = queued(Case.UNRELATED)
    @Test fun permanentlyForgettingSourceDuringQueueMakesZeroPostsAndKeepsOtherMemosEligible() = queued(Case.FORGET)

    private suspend fun derivedFact(db: InfoAgentDatabase, sourceId: Long): Long =
        db.memoryDao().insertFact(MemoryFactEntity(category = "PREFERENCE", subject = "合成记忆",
            factText = "等待永久删除的合成事实", confidence = 71L, evidenceCount = 1L, sourceRefs = "memo:$sourceId",
            status = "ACTIVE", createdAt = 1L, updatedAt = 1L, validFrom = 1L))

    private fun pipeline(db: InfoAgentDatabase, consent: MemoryExtractionConsent, generation: String,
        date: AtomicReference<String>, network: OkHttpClient, server: MockWebServer) =
        MemoryPipeline(context, db, OpenAiCompatibleClient(network),
            { ApiConfig(server.url("/v1").newBuilder().host("127.0.0.1").build().toString(), apiKey = "synthetic-only", model = "fixture") },
            dateProvider = date::get,
            extractionAllowed = { consent.current() == generation },
            memoApproved = { consent.permits(generation, it) },
            commitWithConsent = { write -> consent.withStableApproval(write) },
            wireConsent = consent,
        )

    private fun queued(case: Case) = runBlocking<Unit> {
        val db = InfoAgentDatabase.build(context, "nightly-queue-${case.name}.db")
        val date = AtomicReference(today)
        val consent = MemoryExtractionConsent(context, db, date::get)
        try {
            assertTrue(consent.setEnabled(true))
            val generation = requireNotNull(consent.current())
            val repo = MemoRepository(db)
            val memo = requireNotNull(db.memoDao().byId(repo.add("TEMP", sample, cycleDate = today)))
            val unrelated = requireNotNull(db.memoDao().byId(repo.add("TEMP", "另外一条昨天备忘", cycleDate = "2026-11-03")))
            assertTrue(consent.setApproved(generation, memo, true))
            val surviving = if (case == Case.FORGET) {
                requireNotNull(db.memoDao().byId(repo.add("TEMP", "另一条合格手写合成备忘", cycleDate = today))).also {
                    assertTrue(consent.setApproved(generation, it, true))
                }
            } else null
            val factId = if (case == Case.FORGET) derivedFact(db, memo.id) else null
            if (case == Case.UNRELATED) {
                db.memoryMemoApprovalDao().insert(MemoryMemoApproval(unrelated.id, generation, consent.fingerprint(unrelated)))
            }
            MockWebServer().use { server ->
                server.start(InetAddress.getByName("127.0.0.1"), 0)
                server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
                server.enqueue(MockResponse().setBody(
                    """{"choices":[{"message":{"content":"{\"facts\":[]}"}}]}""",
                ))
                val http = OkHttpClient.Builder().build().apply { dispatcher.maxRequests = 1 }
                val occupied = http.newCall(Request.Builder().url(server.url("/only-test-slot").newBuilder().host("127.0.0.1").build()).build())
                occupied.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) = Unit
                    override fun onResponse(call: Call, response: Response) = response.close()
                })
                try {
                    assertEquals("GET", server.takeRequest(5, SECONDS)?.method)
                    val running = async { pipeline(db, consent, generation, date, http, server).run() }
                    withTimeout(5_000) { while (http.dispatcher.queuedCallsCount() != 1) delay(10) }
                    when (case) {
                        Case.ONE -> assertTrue(consent.setApproved(generation, memo, false))
                        Case.ALL -> assertTrue(consent.setEnabled(false))
                        Case.MIDNIGHT -> date.set(tomorrow)
                        Case.UNRELATED -> assertTrue(consent.setApproved(generation, unrelated, false))
                        Case.FORGET -> {
                            assertTrue(MemoryForgetStore(db).forget(requireNotNull(factId)))
                            assertNull(db.memoryDao().factById(factId))
                            // The normal per-memo approval remains present; the source tombstone does the blocking.
                            assertTrue(consent.permits(generation, memo))
                        }
                    }
                    occupied.cancel()
                    val outcome = withTimeout(10_000) { running.await() }
                    if (case == Case.UNRELATED) {
                        assertEquals(MemoryPipeline.Outcome.Nothing, outcome)
                        val post = requireNotNull(server.takeRequest(3, SECONDS))
                        assertEquals("POST", post.method)
                        val body = post.body.readUtf8()
                        assertTrue(sample in body)
                        assertTrue(unrelated.text !in body)
                        assertNull(db.memoryMemoApprovalDao().fingerprint(unrelated.id, generation))
                        assertEquals(2, server.requestCount)
                    } else {
                        assertTrue(outcome is MemoryPipeline.Outcome.Skipped)
                        assertNull(server.takeRequest(1, SECONDS))
                        assertEquals("only the fixture's slot-holding GET is allowed", 1, server.requestCount)
                        if (case == Case.FORGET) {
                            val retained = requireNotNull(surviving)
                            assertTrue(consent.permits(generation, retained))
                            assertEquals(memo, db.memoDao().byId(memo.id))
                            assertEquals(MemoryPipeline.Outcome.Nothing,
                                pipeline(db, consent, generation, date, http, server).run())
                            val fresh = requireNotNull(server.takeRequest(3, SECONDS))
                            assertEquals("POST", fresh.method)
                            val body = fresh.body.readUtf8()
                            assertTrue(retained.text in body)
                            assertTrue(sample !in body)
                            assertEquals(2, server.requestCount)
                        }
                    }
                    assertTrue(db.memoryDao().allFacts().isEmpty())
                } finally { occupied.cancel() }
            }
        } finally {
            consent.setEnabled(false)
            db.close()
        }
    }

    @Test fun realRequestBodyRechecksAuthorizationEvenAfterDispatcherAdmission() = bodyGate(false)
    @Test fun realRequestBodyRechecksForgetMarkerEvenAfterDispatcherAdmission() = bodyGate(true)

    private fun bodyGate(forget: Boolean) = runBlocking<Unit> {
        val db = InfoAgentDatabase.build(context, "nightly-write-body-guard-$forget.db")
        val date = AtomicReference(today)
        val consent = MemoryExtractionConsent(context, db, date::get)
        try {
            assertTrue(consent.setEnabled(true))
            val generation = requireNotNull(consent.current())
            val memo = requireNotNull(db.memoDao().byId(MemoRepository(db).add("TEMP", sample, cycleDate = today)))
            assertTrue(consent.setApproved(generation, memo, true))
            val factId = if (forget) derivedFact(db, memo.id) else null
            MockWebServer().use { server ->
                server.start(InetAddress.getByName("127.0.0.1"), 0)
                val checkedBody = AtomicBoolean()
                val bytes = AtomicLong(-1)
                val http = OkHttpClient.Builder().addInterceptor { chain ->
                    val local = Buffer()
                    val body = requireNotNull(chain.request().body)
                    // No socket or remote provider: try the production writer in memory after invalidation.
                    assertTrue(body.isOneShot())
                    checkedBody.set(true)
                    if (forget) {
                        runBlocking { check(MemoryForgetStore(db).forget(requireNotNull(factId))) }
                    } else date.set(tomorrow)
                    try { body.writeTo(local) } finally { bytes.set(local.size) }
                    throw IOException("guard did not reject the body")
                }.build()
                val result = pipeline(db, consent, generation, date, http, server).run()
                assertTrue(result is MemoryPipeline.Outcome.Skipped)
                assertTrue(checkedBody.get())
                assertEquals(0L, bytes.get())
                assertEquals(0, server.requestCount)
            }
        } finally {
            consent.setEnabled(false)
            db.close()
        }
    }
}
