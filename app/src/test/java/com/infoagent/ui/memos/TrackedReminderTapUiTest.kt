package com.infoagent.ui.memos

import android.Manifest
import android.app.*
import android.content.Intent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.infoagent.MainActivity
import com.infoagent.data.db.*
import com.infoagent.data.export.ExportService
import com.infoagent.data.export.ImportService
import com.infoagent.data.export.RecycleController
import com.infoagent.data.repo.MemoRepository
import com.infoagent.data.settings.SettingsRepository
import com.infoagent.data.util.DayBoundary
import com.infoagent.remind.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp-xhdpi")
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class TrackedReminderTapUiTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val manager get() = requireNotNull(app.getSystemService(NotificationManager::class.java))
    private lateinit var db: InfoAgentDatabase
    @Before fun before() {
        InfoAgentDatabase.resetSingletonForTest()
        app.deleteDatabase("info_agent.db")
        db = InfoAgentDatabase.get(app)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        shadowOf(manager).setNotificationsEnabled(true)
        shadowOf(app.getSystemService(KeyguardManager::class.java)!!).setKeyguardLocked(false)
        NotificationChannels.ensure(app)
    }
    @After fun after() { InfoAgentDatabase.resetSingletonForTest() }

    private data class Fixture(val memo: Long, val reminder: Long, val notification: Notification) {
        val tap get() = requireNotNull(notification.contentIntent)
        val intent get() = shadowOf(tap).savedIntent
        val ticket get() = requireNotNull(TrackedTap.from(intent))
    }
    // Exercise the same alarm handler/claim/delivery/factory as the system. The separate due-time test
    // exercises the real AlarmManager PendingIntent + BroadcastReceiver before it reaches this handler.
    private fun delivered(title: String, kind: String = "TEMP", tracked: Boolean = true): Fixture = runBlocking {
        val fire = System.currentTimeMillis() - 600L
        val lead = if (tracked) 0 else 15
        val memo = MemoRepository(db).add(kind, title, fire + lead * 60_000L, reminderLeadMinutes = lead)
        val id = db.scheduleDao().insertReminder(
            ReminderEntity(kind = if (tracked) "MEMO_TRACKED" else "MEMO", memoId = memo, title = title, fireAt = fire),
        )
        deliverReminderForGeneration(app, id, StoredContentEpoch.current(db))
        val number = requireNotNull(db.scheduleDao().notificationId("reminder:$id"))
        val tag = if (tracked) ReminderAttention.SYSTEM_TAG else null
        Fixture(memo, id, manager.activeNotifications.single { it.tag == tag && it.id.toLong() == number }.notification)
    }
    private fun actual(f: Fixture): Intent {
        f.tap.send()
        val intent = requireNotNull(shadowOf(app).nextStartedActivity)
        assertTrue(f.intent.filterEquals(intent))
        return intent
    }
    private fun shown(text: String) {
        compose.waitUntil(12_000L) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(text).assertIsDisplayed()
    }
    private suspend fun resolves(f: Fixture): MemoAttentionRow? = f.ticket.let {
        db.scheduleDao().trackedTap(it.id,it.token,it.epoch,it.revision)
    }

    @Test fun coldWarmAndRecreatedTapsOnlyCompleteOnExplicitActionAndOnlyTheirOwnReminder() {
        val a = delivered("合成待办甲")
        val b = delivered("合成待办乙")
        assertNotEquals(a.tap, b.tap)
        assertFalse(app.packageManager.getActivityInfo(requireNotNull(a.intent.component),0).exported)
        assertNull(a.intent.extras)
        assertFalse(a.intent.toString().contains("合成待办甲"))
        assertFalse(a.notification.extras.toString().contains("合成待办甲"))
        assertFalse(a.notification.extras.getBoolean("android.requestPromotedOngoing"))
        assertEquals(0, a.notification.flags and Notification.FLAG_ONGOING_EVENT)
        val aData = requireNotNull(a.intent.data)
        val bData = requireNotNull(b.intent.data)
        val (aNotice, bNotice) = runBlocking {
            requireNotNull(db.scheduleDao().notificationId("reminder:${a.reminder}")).toInt() to
                requireNotNull(db.scheduleDao().notificationId("reminder:${b.reminder}")).toInt()
        }
        assertNotEquals(aNotice, bNotice)
        assertEquals(setOf(aNotice, bNotice),
            manager.activeNotifications.filter { it.tag == ReminderAttention.SYSTEM_TAG }.map { it.id }.toSet())
        // Room and the Android PendingIntent remain real; this independent copy is only
        // the ActivityScenario lifecycle-matching record, never the system card's Intent.
        val launch = Intent(actual(a))
        ActivityScenario.launch<TrackedReminderActivity>(launch).use { scenario ->
            shown("合成待办甲")
            compose.onNodeWithText("合成待办乙").assertDoesNotExist()
            assertEquals(0L, runBlocking { db.memoDao().byId(a.memo)?.done })
            val next = actual(b)
            scenario.onActivity {
                InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(it, Intent(next))
                launch.data = bData // update only the independent lifecycle-matching record
            }
            shown("合成待办乙")
            compose.onNodeWithText("合成待办甲").assertDoesNotExist()
            scenario.recreate()
            shown("合成待办乙")
            compose.onNodeWithText("标为完成").performClick()
            shown("已完成这条待办。")
            assertEquals(0L, runBlocking { db.memoDao().byId(a.memo)?.done })
            assertEquals(1L, runBlocking { db.memoDao().byId(b.memo)?.done })
            assertEquals(aData, a.intent.data)
            assertEquals(bData, b.intent.data)
            val remaining = manager.activeNotifications.filter { it.tag == ReminderAttention.SYSTEM_TAG }
            assertEquals(listOf(aNotice), remaining.map { it.id })
            assertEquals(aData, shadowOf(remaining.single().notification.contentIntent).savedIntent.data)
            assertTrue(remaining.none { it.id == bNotice || it.notification.contentIntent == b.tap })
        }
    }

    @Test fun actualDeleteAndRecycleRestoreDoNotReviveExistingTapOrChangeAnotherTask() {
        val a = delivered("回收前的合成待办")
        val b = delivered("保留下来的待办")
        val repo = MemoRepository(db)
        val launch = actual(a)
        ActivityScenario.launch<TrackedReminderActivity>(launch).use {
            shown("回收前的合成待办")
            runBlocking {
                // Mirrors the app: commit delete, with no platform cleanup callback yet.
                assertTrue(repo.delete(a.memo))
                assertNull(db.scheduleDao().reminder(a.reminder)?.tapToken)
                assertNull(db.memoDao().byId(a.memo))
                val trash = db.memoryDao().recycleList(System.currentTimeMillis(), 10).single()
                assertFalse(trash.payload.contains(a.ticket.token))
                val restored = RecycleController(db).restoreAndSync(trash.id) { ReminderScheduler.sync(app, it) }
                assertEquals(a.memo, (restored as RecycleController.RestoreResult.Restored).memoId)
                assertNotNull(db.memoDao().byId(a.memo)) // same real user task is restored
                assertNull(resolves(a)) // but the original delivered card is not restored
                assertEquals(b.memo, resolves(b)?.memoId)
            }
            shown("这条提醒已失效。")
            compose.onNodeWithText("回收前的合成待办").assertDoesNotExist()
        }
        ActivityScenario.launch<TrackedReminderActivity>(actual(a)).use { shown("这条提醒已失效。") }
    }

    @Test fun rollingDailyAndRemovingArchivedTempRevokeOnlyTheirTickets() = runBlocking<Unit> {
        val daily = delivered("合成每日备忘", kind = "DAILY")
        val temp = delivered("合成已完成临时备忘")
        val open = delivered("合成仍待完成备忘")
        val repo = MemoRepository(db)
        repo.toggleDone(temp.memo, true)
        assertEquals(2, repo.archiveBefore(DayBoundary.shift(DayBoundary.today(), 31)))
        assertNotNull(db.memoDao().byId(daily.memo))
        assertNull(db.memoDao().byId(temp.memo))
        assertNull(db.scheduleDao().reminder(daily.reminder)?.tapToken)
        assertNull(db.scheduleDao().reminder(temp.reminder)?.tapToken)
        assertNull(resolves(daily))
        assertNull(resolves(temp))
        assertEquals(open.memo, resolves(open)?.memoId)
    }

    @Test fun oldOrdinaryCardStillOpensItsRealMemoAndTrackedNeverFitsThatQuery() {
        val ordinary = delivered("老版提前提醒正常查看", tracked = false)
        val tracked = delivered("新到点提醒使用私有入口")
        runBlocking {
            SettingsRepository(app).markOnboarded()
            assertEquals(ordinary.memo, db.memoDao().observeMemoForReminder(ordinary.reminder).first().single().id)
            assertTrue(db.memoDao().observeMemoForReminder(tracked.reminder).first().isEmpty())
        }
        ActivityScenario.launch<MainActivity>(actual(ordinary)).use {
            shown("老版提前提醒正常查看")
            compose.onNodeWithText("新到点提醒使用私有入口").assertDoesNotExist()
        }
    }

    @Test fun editAtSameDeadlineAndSameClockTickInvalidatesTheDeliveredText() = runBlocking<Unit> {
        val a = delivered("原来的合成标题")
        val b = delivered("不相干待办")
        val memoDao = db.memoDao()
        val current = requireNotNull(memoDao.byId(a.memo))
        val opened = requireNotNull(resolves(a))
        // The app editor write with a supplied clock: the actual deadline is unchanged, and
        // the UI's clock can return the same millisecond to two writes.
        assertEquals(1, memoDao.editExactMemo(a.memo, current.updatedAt, "新标题", current.assignedTime,
            current.updatedAt, current.reminderLeadMinutes))
        assertNull(resolves(a))
        assertFalse(ReminderScheduler.completeAttention(app, opened, a.ticket.token))
        assertEquals("新标题", memoDao.byId(a.memo)?.text)
        assertEquals(current.assignedTime, memoDao.byId(a.memo)?.assignedTime)
        assertEquals(b.memo, resolves(b)?.memoId)
    }

    @Test fun permanentDeleteThenRebuiltSameNumberDoesNotAttachTheOldCard() = runBlocking<Unit> {
        val a = delivered("旧合成待办")
        val repo = MemoRepository(db)
        val memos = db.memoDao()
        val reminders = db.scheduleDao()
        val before = requireNotNull(memos.byId(a.memo))
        val oldEvent = requireNotNull(reminders.reminder(a.reminder))
        val oldTicket = requireNotNull(resolves(a))
        assertTrue(repo.delete(a.memo))
        db.memoryDao().clearRecycle() // existing Settings → clear recycle bin action
        assertTrue(db.memoryDao().recycleList(System.currentTimeMillis(), 10).isEmpty())
        assertNull(memos.byId(a.memo))
        // Rebuild test records with the same database IDs, time and title as the old ones.
        // This is controlled database data simulating identity reuse; no copied authority.
        reminders.deleteReminder(a.reminder)
        memos.insert(before)
        reminders.insertReminder(oldEvent.copy(fired = 0L, firedAt = null, tapToken = null))
        deliverReminderForGeneration(app, a.reminder, StoredContentEpoch.current(db))
        val newest = manager.activeNotifications.single { it.tag == ReminderAttention.SYSTEM_TAG }
        val newTicket = requireNotNull(TrackedTap.from(shadowOf(newest.notification.contentIntent).savedIntent))
        assertNotEquals(a.ticket.token, newTicket.token)
        assertEquals(a.memo, reminders.trackedTap(newTicket.id,newTicket.token,newTicket.epoch,newTicket.revision)?.memoId)
        assertNull(resolves(a))
        assertFalse(ReminderScheduler.completeAttention(app, oldTicket, a.ticket.token))
        assertEquals(0L,memos.byId(a.memo)?.done)
    }

    @Test fun deleteThenRecycleRestoreBetweenClaimAndIssueRetiresTheOldCallback() = runBlocking<Unit> {
        val neighbor = delivered("另一条仍有效的提醒")
        val repo = MemoRepository(db)
        val dao = db.scheduleDao()
        val fire = System.currentTimeMillis() - 500L
        val memoId = repo.add("TEMP","正在送达的合成提醒",fire,reminderLeadMinutes = 0)
        val id = dao.insertReminder(ReminderEntity(kind="MEMO_TRACKED",memoId=memoId,fireAt=fire))
        val claimAt = System.currentTimeMillis()
        // Real sender first claims; then the actual user's delete/restore commits before
        // that sender would issue a tap. Keep platform cleanup out until after the interleave.
        assertEquals(1,dao.claimReminder(id,claimAt))
        assertTrue(repo.delete(memoId))
        val row = db.memoryDao().recycleList(System.currentTimeMillis(),10).single()
        val restored = RecycleController(db).restoreResult(row.id)
        assertEquals(memoId,(restored as RecycleController.RestoreResult.Restored).memoId)
        assertEquals(RETIRED_TRACKED_REMINDER,dao.reminder(id)?.fired)
        assertNull(dao.reminder(id)?.firedAt)
        assertNull(TrackedTap.issue(db,id,claimAt))
        assertFalse(dao.stillOwnsReminderClaim(id,claimAt))
        deliverReminderForGeneration(app,id,StoredContentEpoch.current(db))
        assertEquals(listOf(neighbor.tap),manager.activeNotifications.filter { it.tag == ReminderAttention.SYSTEM_TAG }
            .map { it.notification.contentIntent })
        assertEquals(neighbor.memo, resolves(neighbor)?.memoId)
        assertEquals(0L,db.memoDao().byId(memoId)?.done)
    }

    @Test fun futureRestoredReminderIsASeparateOccurrence() = runBlocking<Unit> {
        val repo = MemoRepository(db)
        val due = System.currentTimeMillis() + 600_000L
        val memoId = repo.add("TEMP","尚未到点的合成提醒",due,reminderLeadMinutes = 0)
        val oldId = requireNotNull(ReminderScheduler.sync(app,memoId))
        assertTrue(repo.delete(memoId))
        val trash = db.memoryDao().recycleList(System.currentTimeMillis(),10).single()
        assertEquals(RETIRED_TRACKED_REMINDER,db.scheduleDao().reminder(oldId)?.fired)
        val result = RecycleController(db).restoreAndSync(trash.id) { ReminderScheduler.sync(app,it) }
        assertEquals(memoId,(result as RecycleController.RestoreResult.Restored).memoId)
        val fresh = requireNotNull(db.scheduleDao().reminderOfMemo(memoId))
        assertNotEquals(oldId,fresh.id)
        assertEquals(due,fresh.fireAt)
        assertEquals(0L,fresh.fired)
        assertNull(db.scheduleDao().reminder(oldId))
        assertTrue(manager.activeNotifications.none { it.tag == ReminderAttention.SYSTEM_TAG })
    }

    @Test fun realOrdinaryCardCompletionShowsSuccessThenReturnInsteadOfMissingMemo() {
        val ordinary = delivered("普通提醒待办", tracked = false)
        runBlocking { SettingsRepository(app).markOnboarded() }
        ActivityScenario.launch<MainActivity>(actual(ordinary)).use {
            shown("普通提醒待办")
            compose.onNodeWithText("标为完成").performClick()
            shown("待办已完成")
            shown("查看全部备忘")
            compose.onNodeWithText("找不到这条待办").assertDoesNotExist()
            assertEquals(1L, runBlocking { db.memoDao().byId(ordinary.memo)?.done })
            assertNull(runBlocking { db.scheduleDao().reminder(ordinary.reminder) })
        }
    }

    @Test fun realOrdinaryCardEditingTimeShowsSavedInsteadOfMissingMemo() {
        val ordinary = delivered("只修改时间的普通提醒", tracked = false)
        runBlocking { SettingsRepository(app).markOnboarded() }
        ActivityScenario.launch<MainActivity>(actual(ordinary)).use {
            shown("只修改时间的普通提醒")
            compose.onNodeWithText("编辑待办").performClick()
            shown("提醒：提前 15 分钟")
            compose.onNodeWithText("清除").performClick() // clear only the existing deadline
            compose.onNodeWithText("提醒：提前 15 分钟").performClick()
            compose.onNodeWithText("不提醒").performClick()
            compose.onNodeWithText("保存", substring = false).performClick()
            shown("待办已保存")
            shown("查看全部备忘")
            compose.onNodeWithText("找不到这条待办").assertDoesNotExist()
            val saved = requireNotNull(runBlocking { db.memoDao().byId(ordinary.memo) })
            assertEquals("只修改时间的普通提醒",saved.text)
            assertNull(saved.assignedTime)
            assertEquals(0L,saved.done)
            assertNull(runBlocking { db.scheduleDao().reminder(ordinary.reminder) })
        }
    }

    @Test fun clearAndActualBackupRestoreNeverGrantOldTapAndNoTitleIsShownOnWarmFailure() {
        val a = delivered("清空前合成标题")
        val bytes = java.io.ByteArrayOutputStream()
        val backup = runBlocking { ExportService(db).exportTo(bytes); bytes.toString("UTF-8") }
        assertFalse(backup.contains("tap_token"))
        assertFalse(backup.contains(a.ticket.token))
        val launch = actual(a)
        ActivityScenario.launch<TrackedReminderActivity>(launch).use {
            shown("清空前合成标题")
            runBlocking {
                StoredContentClear.run(db)
                ImportService(db).restore(backup)
                assertNull(resolves(a))
            }
            shown("这条提醒已失效。")
            compose.onNodeWithText("清空前合成标题").assertDoesNotExist()
        }
        ActivityScenario.launch<TrackedReminderActivity>(actual(a)).use { shown("这条提醒已失效。") }
    }

    @Test fun blockedChannelDoesNotIssueOrPostOnRegrant() = runBlocking<Unit> {
        delivered("仅本机测试")
        shadowOf(manager).setNotificationsEnabled(false)
        val now = System.currentTimeMillis() - 300
        val id = MemoRepository(db).add("TEMP","权限关闭期间",now,reminderLeadMinutes = 0)
        val r = db.scheduleDao().insertReminder(ReminderEntity(kind="MEMO_TRACKED",memoId=id,fireAt=now))
        deliverReminderForGeneration(app,r,StoredContentEpoch.current(db))
        assertNull(db.scheduleDao().reminder(r)?.tapToken)
        shadowOf(manager).setNotificationsEnabled(true)
        assertEquals(0L,db.scheduleDao().reminder(r)?.fired)
        assertEquals(1,manager.activeNotifications.count { it.tag == ReminderAttention.SYSTEM_TAG })
    }
}
