package com.infoagent.remind

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import com.infoagent.agent.ApiConfig
import com.infoagent.agent.BriefingPipeline
import com.infoagent.agent.OpenAiCompatibleClient
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.StoredContentClear
import com.infoagent.data.db.StoredContentEpoch
import com.infoagent.data.repo.IncomingMessage
import com.infoagent.data.repo.MessageRepository
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

/** Real local planned job and guarded offline body. API34 manager verifies requests, never OEM promotion. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class ScheduledBriefQaCueRecoveryTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val manager get() = requireNotNull(app.getSystemService(NotificationManager::class.java))
    private val file = "recovered-scheduled-brief-${UUID.randomUUID()}.db"
    private lateinit var db: InfoAgentDatabase
    private val channel = "qa-recovered-brief"
    private val slot = Instant.parse("2026-12-18T02:00:00Z").toEpochMilli()
    private val settings = BriefDurablePlanStore.Snapshot(
        "recovered-fixture", ZoneId.of("Asia/Shanghai"), BriefingScheduler.SLOTS,
    )

    @Before fun setup() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        db = InfoAgentDatabase.build(app, file)
        manager.createNotificationChannel(NotificationChannel(channel, "QA fixture", NotificationManager.IMPORTANCE_LOW))
    }

    @After fun cleanup() {
        manager.cancelAll()
        db.close()
        app.deleteDatabase(file)
    }

    @Test fun realBodyStartsOnceWithRemainingTimeAndRoomClearRemovesOnlyOldOwnerWhileModelStaysOpen() =
        exercise(expireBeforePlatform = false)

    @Test fun platformPreflightThatFinishesAfterTheBodyDeadlineCannotPost() =
        exercise(expireBeforePlatform = true)

    private fun exercise(expireBeforePlatform: Boolean) = runBlocking<Unit> {
        val wall = { slot + 150L }
        val elapsed = AtomicLong(100L)
        val dispatches = mutableListOf<BriefingScheduler.Dispatch>()
        BriefingScheduler.dispatchDurable(db, { slot - 3_600_000L }, { settings }) { dispatches.add(it) }
        val plan = dispatches.single { it.window == "MORNING" }
        val raw = "请把合成测量报告发给我"
        MessageRepository(db).ingest(IncomingMessage("wechat", "fixture-brief", "合成联系人", "合成联系人",
            "IN", "text", raw, slot - 1_000))
        val entered = CompletableDeferred<Unit>()
        val releasedAtBody = CountDownLatch(1)
        val response = CountDownLatch(1)
        val platformGate = CompletableDeferred<Unit>()
        val readingPlatform = CompletableDeferred<Unit>()
        val requests = AtomicInteger()
        val replies = AtomicInteger()
        val posted = AtomicInteger()
        val watcher = SupervisorJob()
        val cueScope = CoroutineScope(watcher + Dispatchers.IO)
        val canned = JSONObject().put("choices", JSONArray().put(JSONObject().put("message",
            JSONObject().put("content", """{"window":"MORNING","wechat_points":[],"memo_status":{"done":0},
                "plan":{"timeline":[]},"risks":[]}""")))).toString()
        val transport = OpenAiCompatibleClient(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            entered.complete(Unit)
            check(releasedAtBody.await(15, TimeUnit.SECONDS))
            val sink = Buffer()
            requireNotNull(request.body).writeTo(sink)
            assertTrue(raw in sink.readUtf8())
            requests.incrementAndGet()
            check(response.await(15, TimeUnit.SECONDS))
            replies.incrementAndGet()
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200)
                .message("offline").body(canned.toResponseBody()).build()
        }.build(), transportRetry = false)

        val surface = object : BriefQaSurface {
            override suspend fun available(): Boolean {
                readingPlatform.complete(Unit)
                platformGate.await()
                return true
            }
            override fun post(tag: String, id: Int, remainingMs: Long) {
                posted.incrementAndGet()
                // Documented public request used only in this Android framework fixture.
                manager.notify(tag, id, Notification.Builder(app, channel)
                    .setSmallIcon(android.R.drawable.stat_notify_chat)
                    .setContentTitle("正在整理简报").setContentText("本次简报正在处理")
                    .setOngoing(true).setLocalOnly(true).setOnlyAlertOnce(true)
                    .setVisibility(Notification.VISIBILITY_PRIVATE).setTimeoutAfter(remainingMs)
                    .addExtras(android.os.Bundle().apply { putBoolean("android.requestPromotedOngoing", true) })
                    .build())
            }
            override fun remove(tag: String, id: Int) { manager.cancel(tag, id) }
        }
        val worker = async(Dispatchers.IO) {
            try {
                StoredContentEpoch.scoped(db) {
                    BriefingWorker.executeTicket(db, plan.id, plan.window, plan.ticket, "recovery-fixture",
                        wall, { settings }) { claim ->
                        assertNull(ScheduledBriefQaCue.create(db, claim, { settings }, cueScope, null,
                            { true }, wall, elapsed::get, catchUp = false, attempt = 0))
                        assertNull(ScheduledBriefQaCue.create(db, claim, { settings }, cueScope, surface,
                            { true }, wall, elapsed::get, catchUp = true, attempt = 0))
                        val cue = requireNotNull(ScheduledBriefQaCue.create(db, claim, { settings }, cueScope, surface,
                            { true }, wall, elapsed::get, catchUp = false, attempt = 0))
                        withScheduledBriefQaCue(cue) { onBody ->
                            BriefingPipeline(db,
                                GuardedScheduledBriefClient(transport) {
                                    BriefDurablePlanStore.isCurrent(db, claim) { settings }
                                },
                                { ApiConfig("https://no-network.invalid", apiKey = "synthetic-only", model = "fixture") },
                                wall, { "2026-12-18" },
                            ).generateSlice(plan.window, historicalUpperBoundTs = slot,
                                scheduledBizDate = "2026-12-18", onFirstModelBody = onBody)
                        }
                    }
                }
            } catch (_: StoredContentEpoch.Changed) {
                null
            } catch (_: ObsoleteBriefTicket) {
                null
            }
        }
        try {
            withTimeout(5_000L) { entered.await() }
            assertFalse(readingPlatform.isCompleted)
            assertTrue(manager.activeNotifications.isEmpty())
            releasedAtBody.countDown()
            withTimeout(4_000L) { readingPlatform.await() }
            until { requests.get() == 1 }
            elapsed.set(if (expireBeforePlatform) 10_101L else 400L)
            platformGate.complete(Unit)
            if (expireBeforePlatform) {
                withTimeout(3_000L) { watcher.children.toList().joinAll() }
                assertEquals(0, posted.get())
                assertTrue(manager.activeNotifications.isEmpty())
                assertFalse(worker.isCompleted)
                response.countDown()
                assertNotNull(withTimeout(4_000L) { worker.await() })
            } else {
                until { manager.activeNotifications.size == 1 }
                val first = manager.activeNotifications.single()
                assertEquals(9_700L, first.notification.timeoutAfter)
                assertTrue(first.notification.extras.getBoolean("android.requestPromotedOngoing"))
                assertFalse(first.notification.extras.toString().contains(raw))
                manager.notify("same-number-other-owner", first.id, Notification.Builder(app, channel)
                    .setSmallIcon(android.R.drawable.ic_menu_info_details).setContentTitle("Other synthetic card").build())
                val oldLease = requireNotNull(db.scheduleDao().scheduledRun(plan.id))
                StoredContentClear.run(db)
                assertEquals(oldLease.id, db.scheduleDao().insertScheduledRun(oldLease))
                until(3_000L) { manager.activeNotifications.singleOrNull()?.tag == "same-number-other-owner" }
                // This measured body clock still has 9.7s left; removal is owner invalidation, not timeout.
                assertEquals(400L, elapsed.get())
                assertEquals(1, posted.get())
                assertEquals(0, replies.get())
                assertFalse(worker.isCompleted)
                response.countDown()
                assertNull(withTimeout(4_000L) { worker.await() })
                assertEquals("same-number-other-owner", manager.activeNotifications.single().tag)
            }
            assertEquals(1, requests.get())
            assertEquals(1, replies.get())
        } finally {
            releasedAtBody.countDown()
            platformGate.complete(Unit)
            response.countDown()
            cueScope.cancel()
        }
    }

    private suspend fun until(limit: Long = 5_000L, ready: () -> Boolean) = withTimeout(limit) {
        while (!ready()) delay(15L)
    }
}
