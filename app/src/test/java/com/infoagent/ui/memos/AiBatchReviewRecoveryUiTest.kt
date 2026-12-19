package com.infoagent.ui.memos

import android.Manifest
import android.app.Application
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.room.withTransaction
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.infoagent.InfoAgentAppUi
import com.infoagent.agent.AgentClient
import com.infoagent.agent.ApiConfig
import com.infoagent.agent.AutoMemoPipeline
import com.infoagent.agent.ChatMessage
import com.infoagent.agent.ChatResult
import com.infoagent.agent.MemoNotifier
import com.infoagent.data.db.AutoMemoJobEntity
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.MemoItemEntity
import com.infoagent.data.db.MemoSourceEntity
import com.infoagent.data.export.RecycleController
import com.infoagent.data.repo.ExactAutoMemoReview
import com.infoagent.data.repo.IncomingMessage
import com.infoagent.data.repo.IngestResult
import com.infoagent.data.repo.MemoRepository
import com.infoagent.data.repo.MessageRepository
import com.infoagent.data.util.DayBoundary
import com.infoagent.remind.NotificationChannels
import com.infoagent.remind.RemindMemoNotifier
import com.infoagent.ui.theme.InfoAgentTheme
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp-xhdpi")
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class AiBatchReviewRecoveryUiTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val manager get() = requireNotNull(app.getSystemService(NotificationManager::class.java))
    private lateinit var db: InfoAgentDatabase
    private val calls = AtomicInteger()

    @Before fun setup() {
        InfoAgentDatabase.resetSingletonForTest()
        app.deleteDatabase("info_agent.db")
        db = InfoAgentDatabase.get(app)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        shadowOf(app.getSystemService(KeyguardManager::class.java)!!).setKeyguardLocked(false)
        NotificationChannels.ensure(app)
    }

    @After fun teardown() { InfoAgentDatabase.resetSingletonForTest() }

    private suspend fun seed(source: String, text: String): Long = (MessageRepository(db).ingest(
        IncomingMessage(source, "fixture-$source", "合成同名", "合成同名", "IN", "text", text,
            System.currentTimeMillis() - 20)) as IngestResult.Created).id

    private suspend fun runBatch(sourceId: Long, title: String, notifier: MemoNotifier = RemindMemoNotifier(app)):
        AutoMemoPipeline.Outcome = runTitles(sourceId, listOf(title), notifier)

    private suspend fun runTitles(
        sourceId: Long, titles: List<String>, notifier: MemoNotifier = RemindMemoNotifier(app),
    ): AutoMemoPipeline.Outcome {
        val client = object : AgentClient {
            override suspend fun complete(config: ApiConfig, messages: List<ChatMessage>, onDelta: ((String) -> Unit)?): ChatResult {
                calls.incrementAndGet()
                val items = JSONArray()
                titles.forEach { title -> items.put(JSONObject().put("title", title)
                    .put("source_msg_ids", JSONArray().put(sourceId))) }
                return ChatResult(JSONObject().put("items", items).toString(), 8L, 3L)
            }
            override fun cancel() = Unit
        }
        return AutoMemoPipeline(db, client,
            { ApiConfig("https://no-transport.invalid", apiKey = "synthetic-only", model = "fixture") },
            dateProvider = { DayBoundary.today() }, reviewNotifier = { notifier }).run()
    }

    @Test fun actualCommittedNotificationsKeepDistinctColdAndWarmBatchesOnSameActivityAndRelaunch() {
        val firstText = "请把合成测量报告发给我"
        val secondText = "请把合成合同发给我确认"
        val first = runBlocking { runBatch(seed("wechat", firstText), "本批测量报告") } as AutoMemoPipeline.Outcome.Created
        val cardA = manager.activeNotifications.single()
        val firstOpen = requireNotNull(cardA.notification.contentIntent)
        val firstIntent = shadowOf(firstOpen).savedIntent
        val second = runBlocking { runBatch(seed("qq", secondText), "另一批合同") } as AutoMemoPipeline.Outcome.Created
        val cardB = manager.activeNotifications.single()
        val secondOpen = requireNotNull(cardB.notification.contentIntent)
        val secondIntent = shadowOf(secondOpen).savedIntent
        assertEquals(cardA.id, cardB.id)
        assertEquals("for-you-ai-review", cardB.tag)
        assertNotEquals(firstOpen, secondOpen)
        assertEquals(firstIntent.data, shadowOf(firstOpen).savedIntent.data)
        assertEquals(AiBatchReviewActivity::class.java.name, firstIntent.component?.className)
        assertNull(secondIntent.extras)
        for (card in listOf(cardA.notification, cardB.notification)) {
            assertEquals("点开核对本次新增备忘", card.extras.getString(Notification.EXTRA_TEXT))
            assertEquals(NotificationChannels.AUTO_MEMO, card.channelId)
            assertFalse(card.extras.getBoolean("android.requestPromotedOngoing"))
            assertEquals(0, card.flags and Notification.FLAG_ONGOING_EVENT)
            for (secret in listOf(firstText, secondText, "合成同名", "本批测量报告", "另一批合同")) {
                assertFalse(card.extras.toString().contains(secret))
            }
        }
        assertNull(AiBatchReviewActivity.canonicalTicket(Uri.parse("${secondIntent.dataString}?other=1")))
        assertFalse(app.packageManager.getActivityInfo(requireNotNull(secondIntent.component), 0).exported)

        firstOpen.send()
        val cold = requireNotNull(shadowOf(app).nextStartedActivity)
        assertTrue(firstIntent.filterEquals(cold))
        val launchIntent = Intent(cold)
        ActivityScenario.launch<AiBatchReviewActivity>(launchIntent).use { scenario ->
            lateinit var original: AiBatchReviewActivity
            scenario.onActivity {
                original = it
                assertEquals(firstIntent.data, it.intent.data)
            }
            shown("本批测量报告")
            compose.onNodeWithText("另一批合同").assertDoesNotExist()
            compose.onNode(hasSetTextAction()).performTextReplacement("修改后的测量报告")
            compose.onNodeWithText("保存修改并确认").performClick()
            shown("本次没有仍需核对的新增备忘。")
            val saved = runBlocking { db.memoDao().byId(first.memoIds.single()) }
            assertEquals("修改后的测量报告", saved?.text)
            assertEquals(0L, saved?.done)

            secondOpen.send()
            val actual = requireNotNull(shadowOf(app).nextStartedActivity)
            assertTrue(secondIntent.filterEquals(actual))
            scenario.onActivity {
                assertSame(original, it)
                InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(it, actual)
                assertEquals(secondIntent.data, it.intent.data)
                // The ActivityScenario lifecycle matcher compares its launch Intent's data
                // against the current Activity. Carry forward the delivered ticket for the
                // simulated relaunch without modifying the original PendingIntent.
                launchIntent.data = it.intent.data
            }
            shown("另一批合同")
            compose.onNodeWithText("修改后的测量报告").assertDoesNotExist()
            scenario.onActivity { assertSame(original, it) }
            scenario.recreate()
            scenario.onActivity {
                assertNotSame(original, it)
                assertEquals(secondIntent.data, it.intent.data)
            }
            shown("另一批合同")
            compose.onNodeWithText("本批测量报告").assertDoesNotExist()
            compose.onNodeWithText("修改后的测量报告").assertDoesNotExist()
            assertEquals(0L, runBlocking { db.memoDao().byId(second.memoIds.single())?.done })
        }
        assertEquals(2, calls.get())
    }

    @Test fun sourceWithdrawnWhilePreparingNotificationCannotEscapeAndBatchIsNotRetried() = runBlocking<Unit> {
        val source = seed("wechat", "请把测量报告发给我")
        val real = RemindMemoNotifier(app)
        val stale = MemoNotifier { ticket ->
            real.prepareReviewCue(ticket).also { db.messageDao().updateRecalled(source, 1L) }
        }
        assertTrue(runBatch(source, "本批测量报告", stale) is AutoMemoPipeline.Outcome.Created)
        assertTrue(manager.activeNotifications.isEmpty())
        assertEquals(AutoMemoPipeline.Outcome.Nothing, runBatch(source, "本批测量报告", stale))
        assertEquals(1, calls.get())
    }

    @Test fun deleteThenRecycleExactSameMemoCannotReanimateItsOldReceipt() = runBlocking<Unit> {
        val memo = (runBatch(seed("wechat", "请把测量报告发给我"), "本批测量报告") as
            AutoMemoPipeline.Outcome.Created).memoIds.single()
        val intent = shadowOf(manager.activeNotifications.single().notification.contentIntent).savedIntent
        val ticket = requireNotNull(AiBatchReviewActivity.canonicalTicket(intent.data))
        val store = ExactAutoMemoReview(db)
        val before = db.withTransaction { store.rowsInTransaction(ticket).single() }
        assertTrue(MemoRepository(db).delete(memo))
        val recycle = db.memoryDao().recycleList(System.currentTimeMillis(), 8).single()
        assertTrue(RecycleController(db).restore(recycle.id))
        assertEquals(before, db.memoDao().byId(memo))
        assertTrue(db.withTransaction { store.rowsInTransaction(ticket).isEmpty() })
        assertFalse(store.acknowledge(ticket, before, "不能修改旧票", System.currentTimeMillis()))
    }

    @Test fun localAiFilterInboxSurvivesCardRemovalAndNotificationDenialThenFollowsExactReviewLifecycle() {
        val withdrawnSource = runBlocking {
            val source = seed("wechat", "请把第一份合成地图发给我")
            assertTrue(runBatch(source, "第一份合成地图") is AutoMemoPipeline.Outcome.Created)
            source
        }
        val originalCard = manager.activeNotifications.single()
        // System absence is simulated by removing the card through Android NotificationManager;
        // this is not a physical notification-shade swipe.
        manager.cancel(originalCard.tag, originalCard.id)
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val (toComplete, toDelete, toReview) = runBlocking {
            fun only(outcome: AutoMemoPipeline.Outcome) =
                (outcome as AutoMemoPipeline.Outcome.Created).memoIds.single()
            Triple(
                only(runBatch(seed("qq", "请把合成合同发给我"), "第二份合同")),
                only(runBatch(seed("wechat", "请把合成统计发给我"), "第三份统计")),
                only(runBatch(seed("qq", "请把合成图纸发给我"), "最新图纸")),
            )
        }
        assertTrue(manager.activeNotifications.isEmpty())
        lateinit var open: Intent
        ActivityScenario.launch(ComponentActivity::class.java).use { host ->
            host.onActivity {
                it.setContent { InfoAgentTheme { InfoAgentAppUi() } }
            }
            shown("全部备忘")
            compose.onNodeWithText("全部备忘").performClick()
            shown("仅 AI 整理")
            compose.onNodeWithText("仅 AI 整理").performClick()
            shown("待核对的 AI 批次")
            compose.onNodeWithText("待核对的 AI 批次").performClick()
            open = requireNotNull(shadowOf(app).nextStartedActivity)
            assertEquals(AiBatchReviewActivity::class.java.name, open.component?.className)
            assertNull(open.data)
            assertNull(open.extras)
        }
        ActivityScenario.launch<AiBatchReviewActivity>(open).use {
            fun batches(n: Int) = compose.waitUntil(12_000L) {
                compose.onAllNodes(hasText("核对这批")).fetchSemanticsNodes().size == n
            }
            batches(4)
            compose.onAllNodes(hasText("核对这批"))[0].performClick()
            shown("最新图纸")
            compose.onNodeWithText("返回").performClick()
            batches(4) // Back is not a confirmation.
            compose.onAllNodes(hasText("核对这批"))[0].performClick()
            shown("最新图纸")
            compose.onNodeWithText("确认已核对").performClick()
            shown("本次没有仍需核对的新增备忘。")
            compose.onNodeWithText("返回").performClick()
            batches(3)
            runBlocking {
                val memos = MemoRepository(db)
                assertEquals(0L, db.memoDao().byId(toReview)?.done)
                memos.toggleDone(toReview, true)
                memos.toggleDone(toReview, false) // Already confirmed is still consumed.
                memos.toggleDone(toComplete, true)
                assertTrue(memos.delete(toDelete))
                db.messageDao().updateRecalled(withdrawnSource, 1L)
            }
            shown("近期没有待核对的 AI 批次。")
        }
        ActivityScenario.launch<AiBatchReviewActivity>(open).use {
            shown("近期没有待核对的 AI 批次。")
        }
        assertTrue(manager.activeNotifications.isEmpty())
        assertEquals(4, calls.get())
    }

    @Test fun sustainedRealRoomInvalidationCannotStarveFirstReadOrForegroundUpdatesAndFinalSignal() = runBlocking<Unit> {
        val task = (runBatch(seed("wechat", "请把合成地图发给我"), "待核对地图") as
            AutoMemoPipeline.Outcome.Created).memoIds.single()
        val noisy = seed("qq", "这是独立的合成输入")
        val writes = AtomicInteger()
        val writer = launch(Dispatchers.IO) {
            while (isActive) {
                db.messageDao().updateRecalled(noisy, (writes.incrementAndGet() % 2).toLong())
                delay(20L)
            }
        }
        withTimeout(3_000L) { while (writes.get() < 6) delay(10L) }
        val events = Channel<Int>(Channel.UNLIMITED)
        val reading = launch {
            ExactAutoMemoReview(db).observeInbox().collect { events.send(it.batches.size) }
        }
        try {
            assertEquals(1, withTimeout(1_200L) { events.receive() })
            val atFirst = writes.get()
            assertTrue(writer.isActive)
            MemoRepository(db).toggleDone(task, true)
            assertEquals(0, withTimeout(2_000L) { events.receive() })
            assertTrue(writer.isActive)
            assertTrue(writes.get() > atFirst)
            MemoRepository(db).toggleDone(task, false) // An unconfirmed task is pending again.
            writer.cancelAndJoin()
            assertEquals(1, withTimeout(2_000L) { events.receive() })
        } finally {
            writer.cancelAndJoin()
            reading.cancelAndJoin()
            events.close()
        }
    }

    @Test fun realActivityStopUnsubscribesRoomAndResumeImmediatelyReadsCurrentBatch() {
        val memo = runBlocking {
            (runBatch(seed("wechat", "请把合成图纸发给我"), "待核对图纸") as
                AutoMemoPipeline.Outcome.Created).memoIds.single()
        }
        val starts = AtomicInteger()
        val stops = AtomicInteger()
        val renders = ConcurrentLinkedQueue<String>()
        fun witness() = "starts=${starts.get()} stops=${stops.get()} renders=${renders.toList()}"
        fun awaitWitness(phase: String, ready: () -> Boolean) {
            val before = witness()
            val firstReady = ready()
            try {
                compose.waitUntil(8_000L) {
                    // The independent lifecycle observer is scheduled on Android's paused
                    // main queue, not in Compose's test frame clock.
                    shadowOf(Looper.getMainLooper()).idle()
                    ready()
                }
            } catch (failure: ComposeTimeoutException) {
                throw AssertionError("$phase: before main queue: $before (ready=$firstReady); after: ${witness()}", failure)
            }
            println("AI review $phase: before main queue: $before (ready=$firstReady); after: ${witness()}")
        }
        AiBatchReviewActivity.openInbox(app)
        val open = requireNotNull(shadowOf(app).nextStartedActivity)
        ActivityScenario.launch<AiBatchReviewActivity>(open).use { host ->
            shown("核对这批") // The actual page already received its own first Room result.
            host.onActivity { activity ->
                assertEquals(Lifecycle.State.RESUMED, activity.lifecycle.currentState)
                val inbox = ExactAutoMemoReview(db).observeInbox()
                    .onStart { starts.incrementAndGet() }.onCompletion { stops.incrementAndGet() }
                activity.lifecycleScope.launch {
                    activity.lifecycle.collectAiReviewWhileStarted(inbox) { state ->
                        renders.add(when {
                            state == null -> "cleared"
                            state.isFailure -> "failure:${state.exceptionOrNull()?.javaClass?.simpleName}"
                            else -> "read:${state.getOrThrow().batches.size}"
                        })
                    }
                }
            }
            awaitWitness("first read") { renders.toList() == listOf("read:1") }
            assertEquals(1, starts.get())
            host.moveToState(Lifecycle.State.CREATED)
            host.onActivity { assertEquals(Lifecycle.State.CREATED, it.lifecycle.currentState) }
            awaitWitness("stopped") { stops.get() == 1 && renders.lastOrNull() == "cleared" }
            assertEquals(listOf("read:1", "cleared"), renders.toList())
            runBlocking {
                MemoRepository(db).toggleDone(memo, true)
                delay(650L) // long enough for a leaked paced observer to publish once
            }
            assertEquals(1, starts.get())
            assertEquals(1, stops.get())
            assertEquals(listOf("read:1", "cleared"), renders.toList())
            host.moveToState(Lifecycle.State.RESUMED)
            awaitWitness("resumed") { renders.toList() == listOf("read:1", "cleared", "read:0") }
            shown("近期没有待核对的 AI 批次。")
            compose.onNodeWithText("核对这批").assertDoesNotExist()
            assertEquals(2, starts.get())
        }
        awaitWitness("closed") { stops.get() == 2 && renders.lastOrNull() == "cleared" }
        assertEquals(listOf("read:1", "cleared", "read:0", "cleared"), renders.toList())
    }

    @Test fun queuedOldInboxAndEditActionsRevalidateTheExactTicketWithoutWaitingForRefresh() {
        val stale = runBlocking {
            (runBatch(seed("wechat", "请把旧合成图纸发给我"), "第一批旧图纸") as
                AutoMemoPipeline.Outcome.Created).memoIds.single()
        }
        AiBatchReviewActivity.openInbox(app)
        val open = requireNotNull(shadowOf(app).nextStartedActivity)
        assertEquals(AiBatchReviewActivity::class.java.name, open.component?.className)
        ActivityScenario.launch<AiBatchReviewActivity>(open).use {
            shown("核对这批")
            val oldOpen = captureClick("核对这批")
            val memos = MemoRepository(db)
            runBlocking { memos.toggleDone(stale, true) }
            // Deliver the captured real UI callback after the authoritative Room commit.
            // This models an already queued click on the briefly stale listing. No synthetic
            // deadline, sleep, data injection or weakening of exact read is needed.
            compose.runOnIdle { assertTrue(oldOpen.invoke()) }
            compose.onNodeWithText("第一批旧图纸").assertDoesNotExist()
            shown("本次没有仍需核对的新增备忘。")
            assertEquals(1L, runBlocking { db.memoDao().byId(stale)?.done })
            compose.onNodeWithText("返回").performClick()
            shown("近期没有待核对的 AI 批次。")

            val (source, fresh) = runBlocking {
                val id = seed("qq", "请把当前合成报告发给我")
                id to (runBatch(id, "第二批报告") as AutoMemoPipeline.Outcome.Created).memoIds.single()
            }
            shown("核对这批")
            compose.onNodeWithText("核对这批").performClick()
            shown("第二批报告")
            compose.onNode(hasSetTextAction()).performTextReplacement("不应落库的更正")
            val staleSave = captureClick("保存修改并确认")
            runBlocking { db.messageDao().updateRecalled(source, 1L) }
            compose.runOnIdle { assertTrue(staleSave.invoke()) }
            // Wait for the actual production handler's negative result, not just an
            // empty list. A lost callback cannot satisfy this case.
            shown("这条备忘已变化，本次没有保存。")
            val unchanged = runBlocking { db.memoDao().byId(fresh) }
            assertEquals("第二批报告", unchanged?.text)
            assertEquals(0L, unchanged?.done)
            compose.onNodeWithText("不应落库的更正").assertDoesNotExist()
            compose.onNodeWithText("返回").performClick()
            shown("近期没有待核对的 AI 批次。")
        }
        assertEquals(2, calls.get())
    }

    private fun captureClick(name: String): () -> Boolean = requireNotNull(
        compose.onNodeWithText(name).fetchSemanticsNode().config[SemanticsActions.OnClick].action,
    )

    @Test fun inboxCapsDisplayAndInspectsOnlyRecentThirtyTwoReceiptsWithoutDeletingOlderItems() = runBlocking<Unit> {
        val sourceId = seed("wechat", "请把合成图纸发给我")
        val store = ExactAutoMemoReview(db)
        val now = System.currentTimeMillis()
        val receipts = List(34) { index ->
            db.withTransaction {
                val at = now + index
                val memo = db.memoDao().insert(MemoItemEntity(kind = "TEMP", text = "合成条目 $index",
                    sortOrder = index.toLong(), cycleDate = DayBoundary.today(), origin = "AI",
                    createdAt = at, updatedAt = at))
                db.memoDao().insertSource(MemoSourceEntity(memo, sourceId))
                val job = db.agentDao().insertJob(AutoMemoJobEntity(batchHash = "fixture-inbox-window-$index",
                    state = "PENDING", createdAt = at, updatedAt = at))
                val summary = JSONObject().put("count", 1)
                val ticket = requireNotNull(store.prepare(job, summary, listOf(memo), 0L))
                db.agentDao().updateJob(job, "DONE", summary.toString(), at)
                memo to ticket
            }
        }
        val page = store.readInbox()
        assertEquals(receipts.takeLast(12).asReversed().map { it.second }, page.batches.map { it.ticket })
        assertTrue(page.hasMore)
        db.withTransaction { receipts.takeLast(32).forEach { db.memoDao().setDone(it.first, 1L, now + 1_000L) } }
        val emptyRecent = store.readInbox()
        assertTrue(emptyRecent.batches.isEmpty())
        assertTrue(emptyRecent.hasMore)
        assertEquals(receipts.first().first, db.withTransaction {
            store.rowsInTransaction(receipts.first().second).single().id
        })
    }

    @Test fun legitimateTwentyOneOutputItemsCommitAndAllRemainInExactReview() = largeResult(21, 21)
    @Test fun extremeOutputKeepsAllRealMemosWithAnExplicitReviewLimit() = largeResult(129, 128)

    private fun largeResult(outputCount: Int, exactCount: Int) = runBlocking<Unit> {
        val source = seed("wechat", "请把测量报告发给我")
        val result = runTitles(source, List(outputCount) { "合成材料条目 " + it.toString(36) }) as
            AutoMemoPipeline.Outcome.Created
        assertEquals(outputCount, result.memoIds.size)
        assertEquals(outputCount, db.memoDao().list(DayBoundary.today(), "TEMP").size)
        val intent = shadowOf(manager.activeNotifications.single().notification.contentIntent).savedIntent
        val ticket = requireNotNull(AiBatchReviewActivity.canonicalTicket(intent.data))
        val page = db.withTransaction { ExactAutoMemoReview(db).pageInTransaction(ticket) }
        assertEquals(exactCount, page.rows.size)
        assertEquals(exactCount < outputCount, page.hasUnlistedItems)
        assertEquals(1, calls.get())
    }

    private fun shown(text: String) {
        compose.waitUntil(12_000L) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(text).assertIsDisplayed()
    }
}
