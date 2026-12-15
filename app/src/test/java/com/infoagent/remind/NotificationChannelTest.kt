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
        // 先初始化单例，避免 lazy build 与写入协程并发（Robolectric 原生 SQLite 下会报连接指针失效）
        InfoAgentDatabase.get(context)
        // Robolectric 默认「没给精确闹钟权限」，显式授予，验证的是精确路径而不是降级路径
        org.robolectric.shadows.ShadowAlarmManager.setCanScheduleExactAlarms(true)
        assertTrue("权限判定应跟随系统", ReminderScheduler.hasExactAlarmPermission(context))

        val fireAt = System.currentTimeMillis() + 120_000L
        val reminderId = ReminderScheduler.schedule(context, memoId = 7L, title = "吃早饭", fireAt = fireAt)
        assertNotNull("应当真的排出一条提醒", reminderId)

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