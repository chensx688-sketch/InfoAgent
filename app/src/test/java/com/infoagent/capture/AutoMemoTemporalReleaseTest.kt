package com.infoagent.capture

import android.app.Application
import android.app.Notification
import android.app.Person
import android.os.UserHandle
import android.service.notification.StatusBarNotification
import androidx.test.core.app.ApplicationProvider
import com.infoagent.agent.AgentClient
import com.infoagent.agent.AutoMemoPipeline
import com.infoagent.agent.ChatMessage
import com.infoagent.agent.ChatResult
import com.infoagent.core.ApiConfig
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.WechatMessageEntity
import com.infoagent.data.repo.AgendaItem
import com.infoagent.data.repo.TodayAgenda
import com.infoagent.data.util.DayBoundary
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.TimeZone
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

/** Synthetic Android notifications → real capture callback and SQLite/Room → fake model → Today. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class AutoMemoTemporalReleaseTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private val day = "2026-12-16"
    private val now = at("2026-12-16T19:00:00")
    private lateinit var app: Application
    private lateinit var database: InfoAgentDatabase
    private lateinit var originalZone: TimeZone
    private lateinit var controller: ServiceController<NotifyCaptureService>
    private var serial = 0

    @Before fun open() {
        originalZone = TimeZone.getDefault()
        // Only the isolated JVM is affected; no device settings are changed.
        TimeZone.setDefault(TimeZone.getTimeZone(zone))
        InfoAgentDatabase.resetSingletonForTest()
        app = ApplicationProvider.getApplicationContext<Application>()
        database = InfoAgentDatabase.get(app)
        controller = Robolectric.buildService(NotifyCaptureService::class.java).create()
    }

    @After fun close() {
        try {
            if (::controller.isInitialized) controller.destroy()
            InfoAgentDatabase.resetSingletonForTest()
        } finally {
            if (::originalZone.isInitialized) TimeZone.setDefault(originalZone)
        }
    }

    private fun at(time: String): Long = LocalDateTime.parse(time).atZone(zone).toInstant().toEpochMilli()

    private suspend fun arrive(body: String, receivedAt: String, conversation: String): Pair<StatusBarNotification, WechatMessageEntity> {
        val timestamp = at(receivedAt)
        val sender = Person.Builder().setName(conversation).setKey("fixture-sender-${++serial}").build()
        val recipient = Person.Builder().setName("本机合成用户").build()
        val note = Notification.Builder(app, "synthetic-time-qa")
            .setSmallIcon(android.R.drawable.ic_dialog_email)
            .setStyle(Notification.MessagingStyle(recipient).setConversationTitle(conversation)
                .setGroupConversation(false).addMessage(body, timestamp, sender))
            .build()
        val posted = StatusBarNotification(NotificationParser.WECHAT, NotificationParser.WECHAT,
            serial, "temporal-fixture-$serial", 10000, 1, 0, note, UserHandle.getUserHandleForUid(10000), timestamp)
        post(posted, "新增 1")
        val row = database.messageDao().messagesAfterId(0, 50).single { it.peerName == conversation }
        assertEquals(timestamp, row.ts)
        assertEquals("notification", row.source)
        assertEquals(body, row.content)
        return posted to row
    }

    private fun post(notification: StatusBarNotification, expected: String) {
        val state = NotifyCaptureService.state(app)
        state.edit().remove(NotifyCaptureService.KEY_LAST_OUTCOME).commit()
        controller.get().onNotificationPosted(notification)
        val limit = System.nanoTime() + 8_000_000_000L
        while (state.getString(NotifyCaptureService.KEY_LAST_OUTCOME, null) == null && System.nanoTime() < limit) {
            Thread.sleep(15)
        }
        val actual = state.getString(NotifyCaptureService.KEY_LAST_OUTCOME, null)
        assertTrue("Expected $expected, got $actual", actual?.contains(expected) == true)
    }

    private class FakeModel(vararg items: JSONObject) : AgentClient {
        val requests = mutableListOf<List<ChatMessage>>()
        private val reply = JSONObject().put("items", JSONArray(items.toList())).toString()
        override suspend fun complete(config: ApiConfig, messages: List<ChatMessage>,
            onDelta: ((String) -> Unit)?): ChatResult {
            requests += messages
            return ChatResult(reply, 32, 16)
        }
        override fun cancel() = Unit
    }

    private fun fakeItem(title: String, sourceId: Long, due: String?) = JSONObject()
        .put("title", title).put("source_msg_ids", JSONArray(listOf(sourceId)))
        .put("due", due ?: JSONObject.NULL)

    private fun automation(fake: FakeModel) = AutoMemoPipeline(database, fake,
        { ApiConfig("https://unused.invalid", apiKey = "synthetic", model = "fake") }, { now }, { day })

    private suspend fun todayTasks(): List<AgendaItem.Task> = TodayAgenda.rank(emptyList(),
        database.memoDao().agenda(day, DayBoundary.dayRange(day)[1]).first(), now).filterIsInstance<AgendaItem.Task>()

    private fun assertNoReminder() {
        database.openHelper.readableDatabase.query("SELECT count(*) FROM reminder").use {
            assertTrue(it.moveToFirst())
            assertEquals(0L, it.getLong(0))
        }
    }

    private suspend fun rejectBoth(body: String, eligibleVariant: String, title: String, modelTime: String) {
        val (_, rejected) = arrive(body, "2026-12-16T10:00:00", "需排除的合成会话")
        val (_, eligible) = arrive(eligibleVariant, "2026-12-16T10:01:00", "本来是明确请托的合成会话")
        assertTrue("This variation must reach the timing guard, not merely fail the owner filter",
            NotificationRelevance.evaluate(eligible, group = false).autoMemoEligible)
        val (_, good) = arrive("请把实验记录发给我", "2026-12-16T18:00:00", "触发假模型的会话")
        val fake = FakeModel(fakeItem("$title（指定时间）", rejected.id, modelTime),
            fakeItem(title, rejected.id, null), fakeItem("$title（请托指定）", eligible.id, modelTime),
            fakeItem("$title（请托无时间）", eligible.id, null))
        assertEquals(AutoMemoPipeline.Outcome.Nothing, automation(fake).run())
        val prompt = fake.requests.single().last().content
        assertTrue("[#${good.id}]" in prompt)
        assertFalse("[#${rejected.id}]" in prompt)
        assertFalse(body in prompt)
        assertFalse("[#${eligible.id}]" in prompt)
        assertTrue(database.memoDao().listKind("TEMP").isEmpty())
        assertTrue(todayTasks().isEmpty())
        val actual = listOf(rejected, eligible, good)
        val receipt = TodayAgenda.classify(actual, actual.mapNotNull { database.messageDao().conversation(it.peerId) })
        assertTrue(TodayAgenda.rank(receipt, emptyList(), now).none { it is AgendaItem.Note && it.receipt.message.id == rejected.id })
        assertNoReminder()
    }

    @Test fun expiredExactSameDayCannotBeRevivedByEitherExactDueOrNull() = runBlocking {
        rejectBoth("今天下午三点前交材料", "请你把材料在今天下午三点前交给我", "提交材料", "2026-12-16T15:00:00+08:00")
    }

    @Test fun approximateTonightCannotBeRevivedByEitherGuessedDueOrNull() = runBlocking {
        rejectBoth("今晚八点左右寄合同", "请今晚八点左右把合同发给我", "寄合同", "2026-12-16T20:00:00+08:00")
    }

    @Test fun sameDayUntimedLandsOnceWithExactSourceAndNoReminderAfterReplayAndReopen() = runBlocking {
        val (note, captured) = arrive("请把合同发给我", "2026-12-16T18:30:00", "催合同的合成会话")
        // Reject the invented time first; accept only the genuine no-deadline response.
        val fake = FakeModel(fakeItem("发送合同", captured.id, "2026-12-16T20:00:00+08:00"),
            fakeItem("发送合同", captured.id, null))
        val first = automation(fake).run() as AutoMemoPipeline.Outcome.Created
        assertEquals(1, first.count)
        val memoId = first.memoIds.single()
        post(note, "重复 1")
        assertEquals(AutoMemoPipeline.Outcome.Nothing, automation(fake).run())
        InfoAgentDatabase.resetSingletonForTest()
        database = InfoAgentDatabase.get(app)
        assertEquals(AutoMemoPipeline.Outcome.Nothing, automation(fake).run())
        assertEquals(1, fake.requests.size)
        assertEquals(1L, database.messageDao().countAll())
        val memo = database.memoDao().listKind("TEMP").single()
        assertEquals(memoId, memo.id)
        assertEquals("AI", memo.origin)
        assertNull(memo.assignedTime)
        assertEquals(captured.id, memo.sourceMsgId)
        assertEquals(captured.id, database.memoDao().sourcesOfMemo(memoId).single().msgId)
        assertEquals("请把合同发给我", database.messageDao().byIds(listOf(captured.id)).single().content)
        assertEquals(memoId, todayTasks().single().memo.id)
        assertNoReminder()
    }

    @Test fun exactTomorrowJustBeforeMidnightUsesTheSourceDateAndRejectsRollover() = runBlocking {
        val (_, captured) = arrive("明天晚上八点前回我确认", "2026-12-15T23:58:00", "临近零点收到的合成会话")
        val (_, tooOld) = arrive("明天晚上八点前回我确认", "2026-12-15T18:59:00", "已超过一天的合成会话")
        val (_, beyondToday) = arrive("后天晚上八点前回我确认", "2026-12-15T23:50:00", "期限不是当天的合成会话")
        // Wrong date first: title dedup cannot disguise acceptance of the incorrect date.
        val fake = FakeModel(
            fakeItem("回复确认", captured.id, "2026-12-17T20:00:00+08:00"),
            fakeItem("确认但没有截止", captured.id, null),
            fakeItem("确认更早通知", tooOld.id, "2026-12-16T20:00:00+08:00"),
            fakeItem("确认后天通知", beyondToday.id, "2026-12-17T20:00:00+08:00"),
            fakeItem("回复确认", captured.id, "2026-12-16T20:00:00+08:00"),
        )
        val result = automation(fake).run()
        assertTrue("Expected legitimate cross-midnight memo, got $result", result is AutoMemoPipeline.Outcome.Created)
        val prompt = fake.requests.single()
        assertTrue("2026-12-16T19:00+08:00" in prompt.first().content)
        assertTrue("[#${captured.id}] 通知记录 2026-12-15T23:58+08:00" in prompt.last().content)
        assertFalse("[#${tooOld.id}]" in prompt.last().content)
        assertFalse("[#${beyondToday.id}]" in prompt.last().content)
        val memo = database.memoDao().listKind("TEMP").single()
        assertEquals("回复确认", memo.text)
        assertEquals(at("2026-12-16T20:00:00"), memo.assignedTime)
        assertEquals(captured.id, database.memoDao().sourcesOfMemo(memo.id).single().msgId)
        assertEquals(memo.id, todayTasks().single().memo.id)
        assertFalse(memo.id in database.memoDao().missingReminders(now))
        assertNoReminder()
    }
}
