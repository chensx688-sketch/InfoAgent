package com.infoagent.remind

import androidx.room.withTransaction
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.ScheduledRunEntity
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId

/** Room-only registry. It cannot enqueue WorkManager or invoke a model. */
internal object BriefDurablePlanStore {
    const val PLANNED = "PLANNED_BRIEF"
    private const val RETIRED = "RETIRED_BRIEF_PLAN"
    private const val EXPIRED = "EXPIRED_BRIEF_PLAN"
    const val RETRY = "PENDING_BRIEF_RETRY"
    private const val RUNNING = "RUNNING_BRIEF"
    private const val RECOVERY_MS = 24 * 60 * 60 * 1000L
    private val windows = setOf("MORNING", "AFTERNOON", "EVENING")

    data class Snapshot(val revision: String, val zone: ZoneId, val slots: List<BriefingScheduler.Slot>, val enabled: Boolean = true)
    data class Claim(
        val row: ScheduledRunEntity, val snapshot: Snapshot,
        internal val attemptToken: String, internal val retryToken: String,
    )

    /** Health is a read-only projection of Room evidence, not a guarantee of OS execution. */
    enum class HealthPhase {
        PAUSED, NOT_REGISTERED, PLANNED, DUE_UNCLAIMED, RUNNING_UNCONFIRMED, RETRY,
        GENERATED, GENERATED_LATE, NO_CONTENT, RECENT_BRIEF, MODEL_CONFIG, BUDGET, FAILED, AMBIGUOUS, MISSED_WINDOW,
    }

    data class SlotHealth(
        val slot: BriefingScheduler.Slot, val expectedAt: Long?, val completedAt: Long?, val phase: HealthPhase,
    )

    data class Health(val nextPlanAt: Long?, val slots: List<SlotHealth>, val lastMissed: SlotHealth? = null)

    suspend fun health(db: InfoAgentDatabase, snapshot: Snapshot, now: Long): Health = db.withTransaction {
        val dao = db.scheduleDao()
        val prefix = planPrefix(snapshot)
        val ownerPrefix = "claimed:${prefix.removePrefix("plan:")}"
        val date = Instant.ofEpochMilli(now).atZone(snapshot.zone).toLocalDate()
        val next = if (!snapshot.enabled) null else dao.durableBriefPlans().firstOrNull { row ->
            row.expectedAt > now && row.reason?.startsWith(prefix) == true &&
                dao.exactBriefSlotRows(requireNotNull(row.kind), row.expectedAt).singleOrNull()?.id == row.id
        }
        val lastMissed = dao.latestExpiredBriefPlan(prefix, date.atStartOfDay(snapshot.zone).toInstant().toEpochMilli())
            ?.let { row ->
                snapshot.slots.firstOrNull { row.kind == "BRIEF_${it.window}" }?.let {
                    SlotHealth(it, row.expectedAt, null, HealthPhase.MISSED_WINDOW)
                }
            }
        Health(next?.expectedAt, snapshot.slots.map { slot ->
            val at = date.atTime(slot.hour, slot.minute).atZone(snapshot.zone).toInstant().toEpochMilli()
            val matches = dao.exactBriefSlotRows("BRIEF_${slot.window}", at)
            val row = matches.singleOrNull()
            val phase = when {
                matches.size > 1 -> HealthPhase.AMBIGUOUS
                !snapshot.enabled && (row == null || row.state in setOf(PLANNED, RETIRED, RETRY)) -> HealthPhase.PAUSED
                row == null -> HealthPhase.NOT_REGISTERED
                row.state == PLANNED && row.reason?.startsWith(prefix) == true ->
                    if (at > now) HealthPhase.PLANNED else HealthPhase.DUE_UNCLAIMED
                row.state == RUNNING && row.reason?.startsWith(ownerPrefix) == true ->
                    HealthPhase.RUNNING_UNCONFIRMED
                row.state == RETRY && row.reason?.startsWith(ownerPrefix) == true -> HealthPhase.RETRY
                row.state == "FIRED" -> HealthPhase.GENERATED
                row.state == "DEGRADED" -> HealthPhase.GENERATED_LATE
                row.state == "NO_CONTENT" || (row.state == "MISSED" && isNoBriefContentReason(row.reason)) ->
                    HealthPhase.NO_CONTENT
                row.state == "SKIPPED_RECENT" || (row.state == "MISSED" && isBriefCooldownReason(row.reason)) ->
                    HealthPhase.RECENT_BRIEF
                row.state == "MISSED" && row.reason?.let {
                    "配置 API" in it || "API Key" in it || "凭证" in it
                } == true -> HealthPhase.MODEL_CONFIG
                row.state == "MISSED" && row.reason?.let {
                    "额度" in it || "预算" in it
                } == true -> HealthPhase.BUDGET
                row.state == "MISSED" -> HealthPhase.FAILED
                row.state == EXPIRED && row.reason?.startsWith(prefix) == true -> HealthPhase.MISSED_WINDOW
                row.state == RETIRED || row.state == EXPIRED || row.state == PLANNED -> HealthPhase.NOT_REGISTERED
                else -> HealthPhase.AMBIGUOUS
            }
            SlotHealth(slot, row?.expectedAt, row?.firedAt, phase)
        }, lastMissed)
    }

    /**
     * Read config and time after entering Room. Register only future slots and return current-generation
     * unclaimed plans (including recoverable due rows). Legacy/owned rows are not offered as recovery.
     */
    suspend fun reconcile(
        db: InfoAgentDatabase,
        nowProvider: () -> Long,
        snapshotProvider: () -> Snapshot,
    ): List<ScheduledRunEntity> = db.withTransaction {
        val now = nowProvider()
        val snapshot = snapshotProvider().let { it.copy(slots = it.slots.toList()) }
        val tokenPrefix = planPrefix(snapshot)
        val dao = db.scheduleDao()
        val existing = dao.durableBriefPlans()
        existing.forEach { row ->
            val reason = row.reason ?: return@forEach // ambiguous legacy row is not adopted
            val nextState = when {
                !isRecent(row.expectedAt, now) -> EXPIRED
                !snapshot.enabled || !reason.startsWith(tokenPrefix) -> RETIRED
                else -> return@forEach
            }
            dao.transitionBriefPlan(row.id, PLANNED, reason, nextState, reason, null, null, now)
        }
        if (!snapshot.enabled) return@withTransaction emptyList()
        val localNow = Instant.ofEpochMilli(now).atZone(snapshot.zone)
        for (slot in snapshot.slots) {
            val future = BriefingScheduler.nextTrigger(localNow, slot.hour, slot.minute).toInstant().toEpochMilli()
            val kind = "BRIEF_${slot.window}"
            val same = dao.exactBriefSlotRows(kind, future)
            if (same.isEmpty()) {
                dao.insertScheduledRun(ScheduledRunEntity(
                    kind = kind, expectedAt = future, state = PLANNED, reason = newTicket(tokenPrefix), updatedAt = now,
                ))
            } else if (same.size == 1) {
                // A proven never-claimed row may be reused for this same absolute future slot.
                val row = same.single()
                if (row.state == RETIRED && row.reason?.startsWith("plan:") == true) {
                    dao.transitionBriefPlan(row.id, RETIRED, row.reason, PLANNED, newTicket(tokenPrefix), null, null, now)
                }
            }
            // Terminal, owned, unknown or duplicated legacy slots are never replaced.
        }
        dao.durableBriefPlans().filter {
            it.reason?.startsWith(tokenPrefix) == true && it.kind?.removePrefix("BRIEF_") in snapshot.slots.map { slot -> slot.window } &&
                isRecent(it.expectedAt, now)
        }.filter { row ->
            dao.exactBriefSlotRows(requireNotNull(row.kind), row.expectedAt).singleOrNull()?.id == row.id
        }
    }

    internal enum class EarlyPlan { ROTATED, NOW_DUE, NOT_CURRENT }

    /**
     * Reticket only an exact, never-claimed future row. Its new nonce gives WorkManager
     * a fresh original one-time request without transferring an early wake's attempt count.
     */
    suspend fun rearmEarly(
        db: InfoAgentDatabase, id: Long, window: String, planTicket: String,
        nowProvider: () -> Long, snapshotProvider: () -> Snapshot,
    ): EarlyPlan = db.withTransaction {
        val snapshot = snapshotProvider()
        if (!snapshot.enabled || window !in windows || snapshot.slots.none { it.window == window }) return@withTransaction EarlyPlan.NOT_CURRENT
        val dao = db.scheduleDao()
        val row = dao.scheduledRun(id) ?: return@withTransaction EarlyPlan.NOT_CURRENT
        val kind = "BRIEF_$window"
        val prefix = planPrefix(snapshot)
        if (row.kind != kind || row.state != PLANNED || row.reason != planTicket || !planTicket.startsWith(prefix) ||
            dao.exactBriefSlotRows(kind, row.expectedAt).singleOrNull()?.id != id
        ) return@withTransaction EarlyPlan.NOT_CURRENT
        val nonce = planTicket.removePrefix(prefix)
        if (runCatching { java.util.UUID.fromString(nonce).toString() }.getOrNull() != nonce)
            return@withTransaction EarlyPlan.NOT_CURRENT
        val now = nowProvider()
        if (row.expectedAt <= now) return@withTransaction EarlyPlan.NOW_DUE
        val replaced = dao.transitionBriefPlan(id, PLANNED, planTicket, PLANNED, newTicket(prefix), null, null, now)
        if (replaced == 1) EarlyPlan.ROTATED else EarlyPlan.NOT_CURRENT
    }

    /** A later ticket waits for another already-due same-day slot that nobody has run yet. */
    class EarlierPlanPending : Exception()

    /** A future, stale-generation, ambiguous, wrong-window, or differently owned slot is a no-op. */
    suspend fun claim(
        db: InfoAgentDatabase,
        id: Long,
        window: String,
        planTicket: String,
        ownWorkMarker: String,
        nowProvider: () -> Long,
        snapshotProvider: () -> Snapshot,
        deferForEarlier: Boolean = false,
    ): Claim? = db.withTransaction {
        val now = nowProvider()
        val snapshot = snapshotProvider().let { it.copy(slots = it.slots.toList()) }
        if (!snapshot.enabled || window !in windows || snapshot.slots.none { it.window == window }) return@withTransaction null
        val dao = db.scheduleDao()
        val row = dao.scheduledRun(id) ?: return@withTransaction null
        val kind = "BRIEF_$window"
        if (row.kind != kind || row.expectedAt > now || !isRecent(row.expectedAt, now)) return@withTransaction null
        if (dao.exactBriefSlotRows(kind, row.expectedAt).singleOrNull()?.id != row.id) return@withTransaction null
        val prefix = planPrefix(snapshot)
        if (!planTicket.startsWith(prefix)) return@withTransaction null
        val nonce = planTicket.removePrefix(prefix)
        if (runCatching { java.util.UUID.fromString(nonce).toString() }.getOrNull() != nonce) return@withTransaction null
        val owner = ownerToken(planTicket, ownWorkMarker)
        val previous = when {
            row.state == PLANNED && row.reason == planTicket -> planTicket
            row.state == RETRY && row.reason == owner -> owner
            else -> return@withTransaction null // Includes uncertain RUNNING under the same UUID.
        }
        if (deferForEarlier && row.state == PLANNED) {
            val dayStart = Instant.ofEpochMilli(row.expectedAt).atZone(snapshot.zone).toLocalDate()
                .atStartOfDay(snapshot.zone).toInstant().toEpochMilli()
            for (earlier in dao.durableBriefPlans()) {
                if (earlier.expectedAt >= maxOf(dayStart, now - RECOVERY_MS) &&
                    earlier.expectedAt < row.expectedAt && earlier.reason?.startsWith(prefix) == true &&
                    dao.exactBriefSlotRows(requireNotNull(earlier.kind), earlier.expectedAt).singleOrNull()?.id == earlier.id
                ) throw EarlierPlanPending()
            }
        }
        val attempt = "$owner:${java.util.UUID.randomUUID()}"
        val changed = dao.transitionBriefPlan(row.id, row.state, previous, RUNNING, attempt, null, row.runId, now)
        if (changed == 1) dao.scheduledRun(row.id)?.let { Claim(it, snapshot, attempt, owner) } else null
    }

    /** Check live configuration and persisted ownership immediately before external processing. */
    suspend fun isCurrent(
        db: InfoAgentDatabase,
        claim: Claim,
        snapshotProvider: () -> Snapshot,
    ): Boolean = db.withTransaction {
        val current = snapshotProvider()
        if (!current.enabled || planPrefix(current) != planPrefix(claim.snapshot)) return@withTransaction false
        val row = db.scheduleDao().scheduledRun(claim.row.id) ?: return@withTransaction false
        row.state == RUNNING && row.reason == claim.attemptToken
    }

    /** Only active ownership may explicitly schedule retry or write terminal outcome. */
    suspend fun updateClaim(
        db: InfoAgentDatabase, claim: Claim,
        state: String, sliceId: Long?, terminalReason: String?,
        nowProvider: () -> Long, snapshotProvider: () -> Snapshot,
    ): Boolean = db.withTransaction {
        require(state in setOf(RETRY, "FIRED", "DEGRADED", "MISSED", "NO_CONTENT", "SKIPPED_RECENT"))
        val now = nowProvider()
        val current = snapshotProvider()
        if (!current.enabled || planPrefix(current) != planPrefix(claim.snapshot)) return@withTransaction false
        val row = db.scheduleDao().scheduledRun(claim.row.id) ?: return@withTransaction false
        if (row.kind != claim.row.kind || row.expectedAt != claim.row.expectedAt) return@withTransaction false
        db.scheduleDao().transitionBriefPlan(row.id, RUNNING, claim.attemptToken, state,
            if (state == RETRY) claim.retryToken else terminalReason,
            if (state == RETRY) null else now, sliceId ?: row.runId, now) == 1
    }

    private fun isRecent(expectedAt: Long, now: Long) = expectedAt >= now - RECOVERY_MS

    private fun ownerToken(plan: String, marker: String): String {
        require(marker.matches(Regex("[A-Za-z0-9._-]{1,120}")))
        return "claimed:${plan.removePrefix("plan:")}:$marker"
    }

    private fun newTicket(prefix: String): String = prefix + java.util.UUID.randomUUID()

    private fun planPrefix(snapshot: Snapshot): String {
        require(snapshot.revision.matches(Regex("[A-Za-z0-9._-]{1,120}")))
        require(snapshot.slots.map { it.window }.distinct().size == snapshot.slots.size)
        require(snapshot.slots.all { it.window in windows && it.hour in 0..23 && it.minute in 0..59 })
        val keys = snapshot.slots.sortedBy { it.window }.joinToString("|") { "${it.window}:${it.hour}:${it.minute}" }
        val bytes = "${snapshot.revision}|${snapshot.zone.id}|$keys".toByteArray(Charsets.UTF_8)
        return "plan:" + MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) } + ":"
    }
}
