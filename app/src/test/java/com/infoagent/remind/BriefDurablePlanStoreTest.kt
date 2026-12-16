package com.infoagent.remind

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.ScheduledRunEntity
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class BriefDurablePlanStoreTest {
    private val store = BriefDurablePlanStore
    private val zone = ZoneId.of("Asia/Shanghai")
    private val start = ZonedDateTime.parse("2026-11-04T16:00:00+08:00").toInstant().toEpochMilli()
    private val original = BriefDurablePlanStore.Snapshot("generation-1", zone, BriefingScheduler.SLOTS)
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test fun plansAreFutureAtFirstInstallDurableAndNeverRecoverUnprovenLegacy() = runBlocking {
        val name = "durable-brief-slots.db"
        var db = InfoAgentDatabase.build(context, name)
        try {
            val legacy = db.scheduleDao().insertScheduledRun(ScheduledRunEntity(
                kind = "BRIEF_MORNING", expectedAt = start - 60_000L,
                state = "PENDING", reason = "work:unknown", updatedAt = start,
            ))
            val processedAt = ZonedDateTime.parse("2026-11-04T22:00:00+08:00").toInstant().toEpochMilli()
            val done = db.scheduleDao().insertScheduledRun(ScheduledRunEntity(
                kind = "BRIEF_EVENING", expectedAt = processedAt, state = "FIRED", updatedAt = start,
            ))
            val scheduled = store.reconcile(db, { start }, { original })
            assertEquals(2, scheduled.size)
            assertTrue(scheduled.all { it.expectedAt > start })
            assertNull(store.claim(db, legacy, "MORNING", requireNotNull(scheduled.first().reason), "new-worker", { start }, { original }))
            assertEquals(done, db.scheduleDao().exactBriefSlotRows("BRIEF_EVENING", processedAt).single().id)
            db.close()
            db = InfoAgentDatabase.build(context, name)
            assertEquals(scheduled.map { it.id }, store.reconcile(db, { start }, { original }).map { it.id })
            val first = scheduled.first()
            assertTrue(store.reconcile(db, { first.expectedAt + 1 }, { original }).any { it.id == first.id })
            assertTrue(store.reconcile(db, { first.expectedAt + 86_400_001 }, { original }).none { it.id == first.id })
            assertEquals("PENDING", db.scheduleDao().scheduledRun(legacy)?.state)
        } finally {
            db.close()
        }
    }

    @Test fun exactConcurrentClaimAllowsOneOwnerAndOnlyExplicitRetryCanResume() = runBlocking {
        val db = InfoAgentDatabase.build(context, "durable-brief-claim.db")
        try {
            val row = store.reconcile(db, { start }, { original }).first()
            val window = requireNotNull(row.kind).removePrefix("BRIEF_")
            val now = { row.expectedAt + 1000 }
            val claims = listOf("worker-a", "worker-b").map { owner ->
                async(Dispatchers.Default) {
                    owner to store.claim(db, row.id, window, requireNotNull(row.reason), owner, now, { original })
                }
            }.awaitAll()
            val (winner, granted) = claims.single { it.second != null }
            val claim = requireNotNull(granted)
            val loser = claims.single { it.second == null }.first
            assertTrue(store.isCurrent(db, claim, { original }))
            assertNull(store.claim(db, row.id, window, requireNotNull(row.reason), winner, now, { original }))
            assertTrue(store.updateClaim(db, claim, store.RETRY, 17, null, now, { original }))
            assertFalse(store.isCurrent(db, claim, { original }))
            assertNull(store.claim(db, row.id, window, requireNotNull(row.reason), loser, now, { original }))
            val retry = requireNotNull(store.claim(db, row.id, window, requireNotNull(row.reason), winner, now, { original }))
            assertEquals(17L, retry.row.runId)
            assertFalse(store.isCurrent(db, claim, { original }))
            assertFalse(store.updateClaim(db, claim, "MISSED", null, null, now, { original }))
            assertTrue(store.updateClaim(db, retry, "FIRED", 19, null, now, { original }))
            assertNull(store.claim(db, row.id, window, requireNotNull(row.reason), winner, now, { original }))
        } finally {
            db.close()
        }
    }

    @Test fun configAndZoneChangesInvalidateOldPlansAndClaimChecks() = runBlocking {
        val db = InfoAgentDatabase.build(context, "durable-brief-generation.db")
        try {
            val rows = store.reconcile(db, { start }, { original })
            val due = rows.first()
            val changed = original.copy(revision = "generation-2", zone = ZoneId.of("Asia/Tokyo"))
            val end = { due.expectedAt + 1000 }
            val window = requireNotNull(due.kind).removePrefix("BRIEF_")
            val claim = requireNotNull(store.claim(db, due.id, window, requireNotNull(due.reason), "owner", end, { original }))
            assertFalse(store.isCurrent(db, claim, { changed }))
            assertFalse(store.updateClaim(db, claim, store.RETRY, 9, null, end, { changed }))
            val active = store.reconcile(db, end, { changed })
            assertTrue(active.none { p -> rows.any { it.id == p.id } })
            assertEquals("RUNNING_BRIEF", db.scheduleDao().scheduledRun(due.id)?.state)
            val other = rows.last()
            assertNull(store.claim(db, other.id, requireNotNull(other.kind).removePrefix("BRIEF_"), requireNotNull(other.reason), "owner", end, { changed }))
        } finally {
            db.close()
        }
    }
    @Test fun sameAbsoluteRowNeedsNewTicketAndExpiredPlanDoesNotReviveAfterRollback() = runBlocking {
        val db = InfoAgentDatabase.build(context, "durable-brief-ticket.db")
        try {
            val initial = store.reconcile(db, { start }, { original }).first()
            val oldTicket = requireNotNull(initial.reason)
            val window = requireNotNull(initial.kind).removePrefix("BRIEF_")
            val changed = original.copy(revision = "generation-B", slots = original.slots.map {
                if (it.window == window) it.copy(hour = (it.hour + 1) % 24) else it
            })
            store.reconcile(db, { start + 1 }, { changed })
            val renewed = store.reconcile(db, { start + 2 }, { original }).first { it.id == initial.id }
            val newTicket = requireNotNull(renewed.reason)
            assertTrue(oldTicket != newTicket)
            val due = { renewed.expectedAt }
            assertNull(store.claim(db, initial.id, window, oldTicket, "stale-work", due, { original }))
            val correct = requireNotNull(store.claim(db, renewed.id, window, newTicket, "right-work", due, { original }))
            assertTrue(store.updateClaim(db, correct, store.RETRY, 23, null, due, { original }))
            assertNull(store.claim(db, initial.id, window, oldTicket, "right-work", due, { original }))
            assertEquals(23L, store.claim(db, renewed.id, window, newTicket, "right-work", due, { original })?.row?.runId)

            val later = store.reconcile(db, { start + 3 }, { original }).first()
            store.reconcile(db, { later.expectedAt + 86_400_001 }, { original })
            assertEquals("EXPIRED_BRIEF_PLAN", db.scheduleDao().scheduledRun(later.id)?.state)
            assertTrue(store.reconcile(db, { start + 3 }, { original }).none { it.id == later.id })
        } finally {
            db.close()
        }
    }

    @Test fun healthDistinguishesPendingUnclaimedEmptyAndFailedWithoutMutatingPlans() = runBlocking {
        val db = InfoAgentDatabase.build(context, "durable-brief-health.db")
        try {
            assertEquals(listOf(storeHealth("NOT_REGISTERED"), storeHealth("NOT_REGISTERED"), storeHealth("NOT_REGISTERED")),
                store.health(db, original, start).slots.map { it.phase })
            val slot = store.reconcile(db, { start }, { original }).first()
            val expected = slot.expectedAt
            assertEquals(expected, store.health(db, original, start).nextPlanAt)
            suspend fun evening(now: Long) = store.health(db, original, now).slots.single { it.slot.window == "EVENING" }
            assertEquals(storeHealth("PLANNED"), evening(start).phase)
            val dueNow = expected + 1000
            assertEquals(storeHealth("DUE_UNCLAIMED"), evening(dueNow).phase)
            val claim = requireNotNull(store.claim(db, slot.id, "EVENING", requireNotNull(slot.reason), "health-worker", { dueNow }, { original }))
            assertEquals(storeHealth("RUNNING_UNCONFIRMED"), evening(dueNow).phase)
            assertTrue(store.updateClaim(db, claim, "NO_CONTENT", null, "没有新消息，保留待办供今日页查看", { dueNow }, { original }))
            assertEquals(storeHealth("NO_CONTENT"), evening(dueNow).phase)
            assertEquals(dueNow, evening(dueNow).completedAt)
            val morningAt = ZonedDateTime.parse("2026-11-04T10:00:00+08:00").toInstant().toEpochMilli()
            db.scheduleDao().insertScheduledRun(ScheduledRunEntity(
                kind = "BRIEF_MORNING", expectedAt = morningAt, state = "MISSED",
                reason = "今日调用额度已用完", updatedAt = dueNow, firedAt = dueNow,
            ))
            assertEquals(storeHealth("BUDGET"), store.health(db, original, dueNow).slots.first().phase)
            assertEquals("NO_CONTENT", db.scheduleDao().scheduledRun(slot.id)?.state)
        } finally {
            db.close()
        }
    }

    private fun storeHealth(value: String) = BriefDurablePlanStore.HealthPhase.valueOf(value)

    @Test fun onlyExplicitSuccessfulEmptyIsNotAScheduleFailure() {
        assertEquals("NO_CONTENT", briefTerminalWithoutOutput("SKIPPED", "没有新消息，保留待办供今日页查看"))
        assertEquals("NO_CONTENT", briefTerminalWithoutOutput("SKIPPED", "本段收到 4 条，没有筛出需要处理或关注的消息"))
        assertEquals("NO_CONTENT", briefTerminalWithoutOutput("SKIPPED", "这一段没有新消息可整理"))
        assertEquals("NO_CONTENT", briefTerminalWithoutOutput("SKIPPED", "没有筛出需要处理或关注的新消息"))
        assertEquals("SKIPPED_RECENT", briefTerminalWithoutOutput("SKIPPED", "间隔不足 5 分钟，已跳过"))
        assertEquals("MISSED", briefTerminalWithoutOutput("SKIPPED", "还没有配置 API（设置里填写接口地址与 Key）"))
        assertEquals("MISSED", briefTerminalWithoutOutput("FAILED", "没有新消息，保留待办供今日页查看"))
    }

    @Test fun previousDayExpiredCurrentTicketIsMissedWithoutReplacingTodayOrLeakingOldConfig() = runBlocking {
        val db = InfoAgentDatabase.build(context, "durable-brief-missed-window.db")
        try {
            val evening = store.reconcile(db, { start }, { original }).first()
            val timeAfterWindow = evening.expectedAt + 86_400_001L
            store.reconcile(db, { timeAfterWindow }, { original })
            val health = store.health(db, original, timeAfterWindow)
            assertEquals("EXPIRED_BRIEF_PLAN", db.scheduleDao().scheduledRun(evening.id)?.state)
            assertEquals(BriefDurablePlanStore.HealthPhase.MISSED_WINDOW, health.lastMissed?.phase)
            assertEquals(evening.expectedAt, health.lastMissed?.expectedAt)
            assertNull(health.lastMissed?.completedAt)
            assertFalse(health.slots.any { it.expectedAt == evening.expectedAt })
            assertNull(store.health(db, original.copy(revision = "changed"), timeAfterWindow).lastMissed)
            assertNull(store.health(db, original.copy(zone = ZoneId.of("UTC")), timeAfterWindow).lastMissed)
        } finally {
            db.close()
        }
    }
}
