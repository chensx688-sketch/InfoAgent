package com.infoagent.remind

import androidx.room.InvalidationTracker
import androidx.room.withTransaction
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.StoredContentEpoch
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** A capability supplied only by an explicitly opted-in, isolated QA host; formal release has no host. */
internal interface BriefQaSurface {
    /** Long-lived policy/preflight may suspend away from worker and Room locks. */
    suspend fun available(): Boolean

    /** Called with the current owner and actual remaining display window, never a fabricated duration. */
    fun post(tag: String, id: Int, remainingMs: Long)

    fun remove(tag: String, id: Int)
}

/**
 * A QA observer of genuinely started scheduled model work, not a retry, normal reminder,
 * completion announcement or proof that an OEM displayed a chip. It cannot stop or await a worker.
 */
internal class ScheduledBriefQaCue private constructor(
    private val scope: CoroutineScope,
    private val lease: BriefQaClaimWatch,
    private val surface: BriefQaSurface,
    private val optedIn: () -> Boolean,
    private val wallEligible: () -> Boolean,
    private val elapsed: () -> Long,
) {
    companion object {
        const val DISPLAY_MS = 10_000L
        private const val ID = 71

        /** Formal worker installs no surface. Reject stale/catch-up/retry before any observer or service use. */
        suspend fun create(
            db: InfoAgentDatabase,
            claim: BriefDurablePlanStore.Claim,
            snapshot: () -> BriefDurablePlanStore.Snapshot,
            scope: CoroutineScope,
            surface: BriefQaSurface?,
            optedIn: () -> Boolean,
            wall: () -> Long,
            elapsed: () -> Long,
            catchUp: Boolean,
            attempt: Int,
        ): ScheduledBriefQaCue? {
            fun onTime() = wall() - claim.row.expectedAt in 0L..60_000L
            if (surface == null || !optedIn() || !onTime() || catchUp || attempt != 0 || claim.row.runId != null)
                return null
            return try {
                val lease = BriefQaClaimWatch.from(db, claim, snapshot)
                if (!lease.current()) null else ScheduledBriefQaCue(scope, lease, surface, optedIn, ::onTime, elapsed)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null // Failure to prepare presentation must not change a real brief.
            }
        }
    }

    private val exactTag = "for-you-brief-live-qa-" + UUID.randomUUID()
    private val bodySeen = AtomicBoolean(false)
    private val stopped = MutableStateFlow(false)

    @OptIn(ExperimentalCoroutinesApi::class)
    fun onBody() {
        if (stopped.value || !bodySeen.compareAndSet(false, true)) return
        val started = elapsed()
        fun remaining(): Long = DISPLAY_MS - (elapsed() - started).coerceAtLeast(0L)
        scope.launch {
            var didAttemptPost = false
            try {
                if (stopped.value || !optedIn() || !wallEligible() || !surface.available() ||
                    !lease.current() || stopped.value || !optedIn() || !wallEligible()) return@launch
                val left = remaining()
                if (left <= 0L) return@launch
                didAttemptPost = true
                surface.post(exactTag, ID, left)
                val remainingAfterPost = remaining()
                if (remainingAfterPost > 0L) withTimeoutOrNull(remainingAfterPost) {
                    merge(stopped.filter { it }.map { Unit }, lease.changes).first {
                        stopped.value || !optedIn() || !lease.current()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Room observer / system presentation failure does not belong to the real task.
            } finally {
                // A system post can race a close or outlive an owner. Cleanup is idempotent
                // and cannot remove a different owner's tag even when the numeric ID matches.
                if (didAttemptPost) runCatching { surface.remove(exactTag, ID) }
            }
        }
    }

    /** Applies to a system/user dismissal or worker finally; no model-job reference exists here. */
    fun close() {
        if (stopped.compareAndSet(false, true) && bodySeen.get()) {
            scope.launch { runCatching { surface.remove(exactTag, ID) } }
        }
    }
}

internal suspend fun <T> withScheduledBriefQaCue(
    cue: ScheduledBriefQaCue?, run: suspend ((() -> Unit)?) -> T,
): T = try {
    run(cue?.let { it::onBody })
} finally {
    cue?.close()
}

@OptIn(ExperimentalCoroutinesApi::class)
private class BriefQaClaimWatch(
    val changes: Flow<Unit>,
    val current: suspend () -> Boolean,
) {
    companion object {
        suspend fun from(
            db: InfoAgentDatabase,
            claim: BriefDurablePlanStore.Claim,
            snapshot: () -> BriefDurablePlanStore.Snapshot,
        ): BriefQaClaimWatch {
            val generation = StoredContentEpoch.current(db)
            val changes = callbackFlow {
                val observer = object : InvalidationTracker.Observer("scheduled_run", "stored_content_epoch") {
                    override fun onInvalidated(tables: Set<String>) { trySend(Unit) }
                }
                db.invalidationTracker.addObserver(observer)
                trySend(Unit) // catches invalidation between submission and observer registration
                awaitClose { db.invalidationTracker.removeObserver(observer) }
            }
            return BriefQaClaimWatch(changes) {
                db.withTransaction {
                    if (StoredContentEpoch.current(db) != generation ||
                        !BriefDurablePlanStore.isCurrent(db, claim, snapshot)) return@withTransaction false
                    db.scheduleDao().scheduledRun(claim.row.id)?.let {
                        it.kind == claim.row.kind && it.expectedAt == claim.row.expectedAt
                    } == true
                }
            }
        }
    }
}
