package com.infoagent.remind

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.infoagent.data.db.InfoAgentDatabase
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 提醒渠道的守门测试（回归代价最高的一处）。
 *
 * 两条硬要求：
 * 1. **提醒必须 HIGH**：1.6.3 为了让简报不吵人把简报降到 DEFAULT，如果提醒跟着降，
 *    早上那把提醒就只会安静躺在通知栏里，锁屏看不到横幅 = 功能失效；
 * 2. **简报降级必须换 id**：importance 创建后改不了，同 id 重建设置不生效（1.6.3 就栽在这），
 *    所以简报现在用 v2 id，老 id 必须被清掉。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@org.robolectric.annotation.SQLiteMode(org.robolectric.annotation.SQLiteMode.Mode.NATIVE)
class NotificationChannelTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext<Context>()

    @org.junit.Before
    fun resetDb() {
        // 静态单例在 Robolectric 用例之间会指向已关闭的连接，先清掉
        InfoAgentDatabase.resetSingletonForTest()
    }

    @Test
    fun `简报用默认级别，关键时间提醒必须是高优先级`() {
        NotificationChannels.ensure(context)
        val nm = context.getSystemService(NotificationManager::class.java)

        val briefing = nm.getNotificationChannel(NotificationChannels.BRIEFING)
        val reminder = nm.getNotificationChannel(NotificationChannels.KEY_TIME)

        assertNotNull("简报渠道没建出来", briefing)
        assertNotNull("提醒渠道没建出来", reminder)
        assertEquals(
            "简报应该是 IMPORTANCE_DEFAULT（不弹横幅，安静进通知栏）",
            NotificationManager.IMPORTANCE_DEFAULT,
            briefing!!.importance,
        )
        assertEquals(
            "关键时间提醒必须是 IMPORTANCE_HIGH，否则锁屏下不弹横幅",
            NotificationManager.IMPORTANCE_HIGH,
            reminder!!.importance,
        )
        assertNotEquals("简报和提醒不能共用一条渠道", NotificationChannels.BRIEFING, NotificationChannels.KEY_TIME)
    }

    @Test
    fun capturedMessageBecomesOneSourcedTodayTaskWithAnUndoableReminder() = runBlocking {
        val db = InfoAgentDatabase.get(context)
        val messages = db.messageDao()
        val memos = db.memoDao()
        val schedules = db.scheduleDao()
        val inbox = com.infoagent.data.repo.MessageRepository(db)
        val tasks = com.infoagent.data.repo.MemoRepository(db)
        val now = System.currentTimeMillis()
        val day = com.infoagent.data.util.DayBoundary.dayOf(now)
        val range = com.infoagent.data.util.DayBoundary.dayRange(day)
        val content = "今天要交测量报告"
        val raw = com.infoagent.capture.RawNotification(
            com.infoagent.capture.NotificationParser.WECHAT,
            "实训同学", content, null, "test-tag", "msg", now,
        )
        val parsed = (com.infoagent.capture.NotificationParser.parse(raw) as com.infoagent.capture.ParseOutcome.Messages)
            .messages.single()
        val id = (inbox.ingest(parsed) as com.infoagent.data.repo.IngestResult.Created).id
        assertEquals(com.infoagent.data.repo.IngestResult.Duplicate(id), inbox.ingest(parsed))

        val rows = messages.messagesBetween(range[0], range[1])
        assertEquals(listOf(id), rows.map { it.id })
        val receipts = com.infoagent.data.repo.TodayAgenda.classify(rows, listOfNotNull(messages.conversation(parsed.peerId)))
        assertEquals(com.infoagent.capture.Attention.Kind.IMPORTANT, receipts.single().kind)
        val note = com.infoagent.data.repo.TodayAgenda.rank(receipts, emptyList(), now).single()
            as com.infoagent.data.repo.AgendaItem.Note
        val origin = com.infoagent.data.repo.RefFocusBuilder.load(messages, listOf(note.receipt.message.id))
        val focused = origin.rows.single { it.focused }.msg
        assertEquals(id, focused.id)
        assertEquals(content, focused.content)
        assertEquals("wechat", focused.appSource)

        val memoId = requireNotNull(tasks.addFromMessage(focused.id, day))
        assertEquals(memoId, tasks.addFromMessage(focused.id, day))
        val memo = requireNotNull(memos.byId(memoId))
        val agendaTask = com.infoagent.data.repo.TodayAgenda.rank(receipts, listOf(memo), now).single()
            as com.infoagent.data.repo.AgendaItem.Task
        assertEquals(id, agendaTask.memo.sourceMsgId)
        assertEquals(id, tasks.sourceFocus(memo).rows.single { it.focused }.msg.id)

        // Manual conversion intentionally sets no time; the user edits the memo to add one.
        assertNull(schedules.reminderOfMemo(memoId))
        val due = now + 600_000L
        tasks.updateText(memoId, content, due)
        ReminderScheduler.sync(context, memoId)
        val originalReminder = requireNotNull(schedules.reminderOfMemo(memoId))
        assertEquals(due, originalReminder.fireAt)
        tasks.toggleDone(memoId, true)
        ReminderScheduler.sync(context, memoId)
        assertNull(schedules.reminderOfMemo(memoId))
        assertTrue(com.infoagent.data.repo.TodayAgenda.rank(receipts, listOf(requireNotNull(memos.byId(memoId))), now).isEmpty())
        tasks.toggleDone(memoId, false)
        ReminderScheduler.sync(context, memoId)
        val restored = requireNotNull(schedules.reminderOfMemo(memoId))
        assertNotEquals(originalReminder.id, restored.id)
        assertEquals(due, restored.fireAt)
    }

    @Test
    fun permissionRevokedAtNotifyReleasesOnlyTheClaimAndAllowsAnExplicitRetry() = runBlocking {
        val app = context.applicationContext as android.app.Application
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        NotificationChannels.ensure(app)
        assertEquals(ReminderChannel.PERMITTED, keyTimeChannel(app))
        val dao = InfoAgentDatabase.get(app).scheduleDao()
        val id = dao.insertReminder(com.infoagent.data.db.ReminderEntity(
            kind = "MEMO", title = "合成权限竞态", fireAt = System.currentTimeMillis() - 1_000,
        ))
        var rejected = 0
        deliverReminder(app, id) { _, _ ->
            rejected++
            throw SecurityException("simulated permission change at notify")
        }
        assertEquals(1, rejected)
        val next = requireNotNull(dao.reminder(id))
        assertEquals("合成权限竞态", next.title)
        assertEquals(0L, next.fired)
        assertNull(next.firedAt)
        var accepted = 0
        deliverReminder(app, id) { _, _ -> accepted++ }
        deliverReminder(app, id) { _, _ -> accepted++ }
        assertEquals(1, accepted)
        assertEquals(1L, dao.reminder(id)?.fired)
    }

    @Test
    fun earlyReminderClaimIsExactAndDuplicateSafe() = runBlocking {
        val db = InfoAgentDatabase.get(context)
        val repo = com.infoagent.data.repo.MemoRepository(db)
        val deadline = System.currentTimeMillis() + 3_600_000L
        val memo = repo.add("TEMP", "合成提前提醒", deadline, reminderLeadMinutes = 15)
        val id = requireNotNull(ReminderScheduler.sync(context, memo))
        val early = deadline - 900_000L
        assertEquals(early, db.scheduleDao().reminder(id)?.fireAt)
        assertEquals(deadline, db.memoDao().byId(memo)?.assignedTime)
        assertEquals(0, db.scheduleDao().claimReminder(id, early - 1))
        assertEquals(1, db.scheduleDao().claimReminder(id, early))
        assertTrue(db.scheduleDao().stillOwnsReminderClaim(id, early))
        repo.updateText(memo, "改标题", deadline, 15)
        assertEquals(id, ReminderScheduler.sync(context, memo))
        assertEquals(0, db.scheduleDao().claimReminder(id, early + 1))
        repo.updateText(memo, "关闭提醒而保留截止", deadline, -1)
        assertFalse(db.scheduleDao().stillOwnsReminderClaim(id, early))
        assertEquals(0, db.scheduleDao().claimReminder(id, deadline))
        ReminderScheduler.sync(context, memo)
        assertNull(db.scheduleDao().reminderOfMemo(memo))
        assertEquals(deadline, db.memoDao().byId(memo)?.assignedTime)
    }

    @Test
    fun oldAlarmAndWorkCannotClaimReusedReminderAfterClearAndReopen() = runBlocking<Unit> {
        val app = context.applicationContext as android.app.Application
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        NotificationChannels.ensure(app)
        val old = InfoAgentDatabase.get(app)
        val by = System.currentTimeMillis() - 1_000L
        val id = old.scheduleDao().insertReminder(com.infoagent.data.db.ReminderEntity(
            kind = "MEMO", title = "合成旧提醒", fireAt = by,
        ))
        com.infoagent.data.db.StoredContentClear.run(old)
        InfoAgentDatabase.resetSingletonForTest()
        val reopened = InfoAgentDatabase.get(app)
        assertEquals(1L, com.infoagent.data.db.StoredContentEpoch.current(reopened))
        reopened.scheduleDao().insertReminder(com.infoagent.data.db.ReminderEntity(
            id = id, kind = "MEMO", title = "合成新提醒", fireAt = by,
        ))
        var accepted = 0
        val sink: (Int, android.app.Notification) -> Unit = { _, _ -> accepted++ }
        deliverReminderForGeneration(app, id, null, sink)
        deliverReminderForGeneration(app, id, 0L, sink)
        assertEquals(0, accepted)
        assertEquals(0L, reopened.scheduleDao().reminder(id)?.fired)
        deliverReminderForGeneration(app, id, 1L, sink)
        deliverReminderForGeneration(app, id, 1L, sink)
        assertEquals(1, accepted)
    }

    @Test
    fun reminderTracksMemoLifecycle() = runBlocking {
        val db = InfoAgentDatabase.get(context)
        val repo = com.infoagent.data.repo.MemoRepository(db)
        val due = System.currentTimeMillis() + 600_000L
        val memo = repo.add("TEMP", "交报告", due)
        ReminderScheduler.sync(context, memo)
        val first = db.scheduleDao().reminderOfMemo(memo)!!
        assertEquals(0, db.scheduleDao().claimReminder(first.id, due - 1))
        repo.toggleDone(memo, true)
        assertEquals(0, db.scheduleDao().claimReminder(first.id, due))
        ReminderScheduler.sync(context, memo)
        assertNull(db.scheduleDao().reminderOfMemo(memo))
        repo.toggleDone(memo, false)
        ReminderScheduler.sync(context, memo)
        val second = db.scheduleDao().reminderOfMemo(memo)!!
        assertNotEquals(first.id, second.id)
        repo.updateText(memo, "交图纸", due + 1000)
        assertEquals(0, db.scheduleDao().claimReminder(second.id, due))
        ReminderScheduler.sync(context, memo)
        val third = db.scheduleDao().reminderOfMemo(memo)!!
        assertEquals("交图纸", third.title)
        assertEquals(1, db.scheduleDao().claimReminder(third.id, due + 1000))
        assertEquals(0, db.scheduleDao().claimReminder(third.id, due + 1000))
        repo.delete(memo)
        ReminderScheduler.sync(context, memo)
        assertNull(db.scheduleDao().reminderOfMemo(memo))
    }

    @Test
    fun `老的高优先级简报渠道会被清理掉`() {
        val nm = context.getSystemService(NotificationManager::class.java)
        // 模拟老版本装过：briefing_push 已经是 HIGH（1.6.1 之前）
        nm.createNotificationChannel(
            NotificationChannel(
                NotificationChannels.BRIEFING_LEGACY,
                "简报推送",
                NotificationManager.IMPORTANCE_HIGH,
            ),
        )
        NotificationChannels.ensure(context)
        assertNull(
            "老的 briefing_push 应被删除，否则设置里会出现两条「简报推送」",
            nm.getNotificationChannel(NotificationChannels.BRIEFING_LEGACY),
        )
        assertNotNull(nm.getNotificationChannel(NotificationChannels.BRIEFING))
    }

    @Test
    fun `关键时间提醒仍然走精确闹钟`() = runBlocking {
        // Arrange a real persisted memo; production no longer trusts an ID/time only passed by a caller.
        val db = InfoAgentDatabase.get(context)
        // Robolectric 默认「没给精确闹钟权限」，显式授予，验证的是精确路径而不是降级路径
        org.robolectric.shadows.ShadowAlarmManager.setCanScheduleExactAlarms(true)
        assertTrue("权限判定应跟随系统", ReminderScheduler.hasExactAlarmPermission(context))

        val fireAt = System.currentTimeMillis() + 120_000L
        val memoId = com.infoagent.data.repo.MemoRepository(db).add("TEMP", "吃早饭", fireAt)
        assertNull(ReminderScheduler.schedule(context, memoId = Long.MAX_VALUE, title = "无效", fireAt = fireAt))
        val reminderId = ReminderScheduler.schedule(context, memoId, "被忽略的旧标题", fireAt + 60_000)
        assertNotNull("真实备忘应当真的排出一条提醒", reminderId)
        assertEquals(fireAt, db.scheduleDao().reminder(requireNotNull(reminderId))?.fireAt)

        if (Build.VERSION.SDK_INT >= 31) {
            val am = context.getSystemService(AlarmManager::class.java)
            val alarms = shadowOf(am).scheduledAlarms
            assertTrue("到点提醒必须真的排进 AlarmManager", alarms.isNotEmpty())
            assertTrue(
                "提醒应用 RTC_WAKEUP 触发（睡着也要响）",
                alarms.all { it.type == AlarmManager.RTC_WAKEUP },
            )
            assertTrue("触发时间不能漂移", alarms.any { it.triggerAtTime == fireAt })
            assertTrue(
                "必须走 setExactAndAllowWhileIdle（allowWhileIdle=true），否则深度待机下会晚到几分钟",
                alarms.any { it.allowWhileIdle },
            )
        }
    }
}