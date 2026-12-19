package com.infoagent.ui.agent

import android.Manifest
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.test.core.app.ApplicationProvider
import com.infoagent.data.db.BriefSliceEntity
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.StoredContentClear
import com.infoagent.remind.BriefDurablePlanStore
import com.infoagent.remind.BriefingPrefs
import com.infoagent.remind.BriefingScheduler
import com.infoagent.remind.NotificationChannels
import com.infoagent.ui.nav.AppNavHost
import com.infoagent.ui.theme.InfoAgentTheme
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h1000dp-xhdpi")
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class ScheduledBriefLiveStatusUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app get() = ApplicationProvider.getApplicationContext<Application>()

    @Before fun resetFixture() {
        InfoAgentDatabase.resetSingletonForTest()
        app.deleteDatabase("info_agent.db")
        app.getSharedPreferences("brief_times", 0).edit().clear().commit()
    }

    @After fun closeFixture() {
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        InfoAgentDatabase.resetSingletonForTest()
        app.deleteDatabase("info_agent.db")
        app.getSharedPreferences("brief_times", 0).edit().clear().commit()
    }

    @Test fun openSettingsReflectsRoomClaimAndTerminalWithoutRefreshAndRechecksPermissionOnResume() {
        val manager = requireNotNull(app.getSystemService(NotificationManager::class.java))
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        shadowOf(manager).setNotificationsEnabled(true)
        manager.createNotificationChannel(
            NotificationChannel(NotificationChannels.BRIEFING, "合成简报通知", NotificationManager.IMPORTANCE_DEFAULT),
        )
        val (db, plan, expectedAt) = seedDueMorning()
        val snapshot = { BriefingScheduler.snapshot(app) }

        compose.setContent { InfoAgentTheme(darkTheme = false) { AppNavHost(startRoute = "settings") } }
        awaitText("定时简报")
        compose.onNodeWithText("定时简报").assertIsDisplayed().performClick()
        awaitText("有档期已到时，尚未记录领取")
        compose.onNodeWithText("查看详情").performClick()
        awaitText("简报通知：系统允许", substring = true)

        val claim = runBlocking {
            requireNotNull(BriefDurablePlanStore.claim(
                db, plan.id, plan.window, plan.ticket, "fixture-real-status", { expectedAt + 1L }, snapshot,
            ))
        }
        // Same destination, no refresh click or Activity resume after the Room claim.
        // Check the expanded slot record: another due slot may legitimately win the collapsed summary.
        awaitText("有启动记录，结果未确认", substring = true)
        runBlocking {
            assertTrue(BriefDurablePlanStore.updateClaim(
                db, claim, "NO_CONTENT", null, "这一段没有新消息", { expectedAt + 2L }, snapshot,
            ))
            assertEquals("NO_CONTENT", db.scheduleDao().scheduledRun(plan.id)?.state)
        }
        awaitText("正常跳过：没有相关内容", substring = true)

        compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        shadowOf(manager).setNotificationsEnabled(false)
        // No new database event: ON_RESUME must refresh the independent permission fact.
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        awaitText("简报通知：系统已关闭，仍可在应用内查看简报")
        compose.onNodeWithText("正常跳过：没有相关内容", substring = true).assertExists()
        assertTrue(manager.activeNotifications.isEmpty())
    }

    @Test fun stoppedActivityDoesNotReadRoomAndStartedClearsStaleSuccessAfterReadFailure() {
        val (db, plan, expectedAt) = seedDueMorning()
        val snapshot = { BriefingScheduler.snapshot(app) }
        val reads = AtomicInteger()
        val failRead = AtomicBoolean()
        val rendered = AtomicReference<BriefHealthUi?>()
        val scenario = compose.activityRule.scenario
        scenario.onActivity { activity ->
            activity.lifecycleScope.launch {
                activity.lifecycle.collectBriefHealthWhileStarted(app, database = {
                    reads.incrementAndGet()
                    check(!failRead.get()) { "controlled local read failure" }
                    db
                }, render = rendered::set)
            }
        }
        fun morning() = rendered.get()?.recent?.singleOrNull { it.windowLabel == "上午" }
        awaitFact { morning()?.phase == BriefHealthPhase.DueUnclaimed }
        val claim = runBlocking {
            requireNotNull(BriefDurablePlanStore.claim(
                db, plan.id, plan.window, plan.ticket, "fixture-stop-status", { expectedAt + 1L }, snapshot,
            ))
        }
        awaitFact { morning()?.phase == BriefHealthPhase.StartedUnconfirmed }
        scenario.moveToState(Lifecycle.State.CREATED)
        awaitFact { rendered.get() == null }
        val stoppedReads = reads.get()
        runBlocking {
            val date = Instant.ofEpochMilli(expectedAt).atZone(snapshot().zone).toLocalDate().toString()
            val slice = db.briefSliceDao().insert(BriefSliceEntity(
                bizDate = date, seq = 1, trigger = plan.window, fromTs = expectedAt - 1000L, toTs = expectedAt,
                payloadJson = "{}", state = "OK", createdAt = expectedAt + 2L, newCount = 1,
            ))
            assertTrue(BriefDurablePlanStore.updateClaim(
                db, claim, "FIRED", slice, null, { expectedAt + 3L }, snapshot,
            ))
            withContext(Dispatchers.IO) { db.invalidationTracker.refreshVersionsSync() }
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(stoppedReads, reads.get())
        assertNull(rendered.get())

        // Do not query Compose semantics in PAUSED/STARTED: witness the real collector directly.
        scenario.moveToState(Lifecycle.State.STARTED)
        awaitFact { morning()?.phase == BriefHealthPhase.Generated }
        assertTrue(reads.get() > stoppedReads)

        failRead.set(true)
        runBlocking { StoredContentClear.run(db) }
        awaitFact { rendered.get()?.loadFailed == true }
        assertEquals("暂时未能读取简报记录", rendered.get()?.summary())
        assertTrue(rendered.get()?.recent?.isEmpty() == true)
        failRead.set(false)
        scenario.moveToState(Lifecycle.State.RESUMED)
        awaitFact { rendered.get()?.loadFailed == false && morning()?.phase == BriefHealthPhase.NotRegistered }
        assertNull(rendered.get()?.next)
    }

    private data class PlanFixture(
        val db: InfoAgentDatabase, val plan: BriefingScheduler.Dispatch, val expectedAt: Long,
    )

    private fun seedDueMorning(): PlanFixture {
        // Actual Room planner with a record-only enqueue sink: no system job or model starts.
        assertNull(BriefingPrefs.saveTimes(app, "00:00", "12:00", "23:59"))
        val db = InfoAgentDatabase.get(app)
        val snapshot = { BriefingScheduler.snapshot(app) }
        val zone = snapshot().zone
        val expectedAt = Instant.ofEpochMilli(System.currentTimeMillis()).atZone(zone)
            .toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
        val plans = mutableListOf<BriefingScheduler.Dispatch>()
        runBlocking { BriefingScheduler.dispatchDurable(db, { expectedAt - 1L }, snapshot) { plans.add(it) } }
        return PlanFixture(db, plans.single { it.window == "MORNING" }, expectedAt)
    }

    private fun awaitFact(ready: () -> Boolean) = compose.waitUntil(15_000L) {
        shadowOf(Looper.getMainLooper()).idle()
        ready()
    }

    private fun awaitText(text: String, substring: Boolean = false) {
        compose.waitUntil(15_000L) {
            compose.onAllNodes(hasText(text, substring = substring)).fetchSemanticsNodes().isNotEmpty()
        }
    }
}
