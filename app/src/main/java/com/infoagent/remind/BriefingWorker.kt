package com.infoagent.remind

import android.content.Context
import androidx.core.app.NotificationManagerCompat
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.infoagent.agent.AgentClient
import com.infoagent.agent.ApiConfig
import com.infoagent.agent.ApiHttpException
import com.infoagent.agent.AutoMemoPipeline
import com.infoagent.agent.BriefingPipeline
import com.infoagent.agent.ChatMessage
import com.infoagent.agent.ChatResult
import com.infoagent.agent.OpenAiCompatibleClient
import com.infoagent.agent.Prompts
import com.infoagent.data.db.ContentDispatchBoundary
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.StoredContentEpoch
import com.infoagent.data.settings.SettingsRepository
import com.infoagent.data.util.AgentLockGuard
import com.infoagent.island.NotificationFactory
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.CancellationException

/** Exact scheduled brief requests run only after the durable Room claim. */
class BriefingWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    companion object {
        const val DEGRADED_THRESHOLD_MS = 15 * 60_000L
        internal const val SCHEDULED_ID = "scheduled_id"
        internal const val PLAN_TICKET = "plan_ticket"
        internal const val MAX_ATTEMPTS = 3
        internal const val RECOVERY_AGE_MS = 24 * 60 * 60_000L

        internal fun shouldRetry(state: String, permanent: Boolean, attempt: Int, ambiguous: Boolean = false): Boolean =
            state == "FAILED" && !permanent && !ambiguous && attempt + 1 < MAX_ATTEMPTS

        /** Shared by the real worker and deterministic Room/fake-model entry tests. */
        internal suspend fun <T> executeTicket(
            db: InfoAgentDatabase, scheduledId: Long, window: String, ticket: String, workId: String,
            now: () -> Long, snapshot: () -> BriefDurablePlanStore.Snapshot,
            run: suspend (BriefDurablePlanStore.Claim) -> T,
        ): T? {
            val claim = BriefDurablePlanStore.claim(db, scheduledId, window, ticket, workId, now, snapshot,
                deferForEarlier = true) ?: return null
            if (!BriefDurablePlanStore.isCurrent(db, claim, snapshot)) return null
            return run(claim)
        }

        internal fun autoPrepare(catchUp: Boolean, attempt: Int, expectedAt: Long, now: Long): Boolean =
            !catchUp && attempt == 0 && now - expectedAt in 0L..DEGRADED_THRESHOLD_MS
    }

    override suspend fun doWork(): Result {
        val window = inputData.getString("window") ?: return Result.success()
        val catchUp = inputData.getBoolean("catchup", false)
        val exactId = inputData.getLong(SCHEDULED_ID, 0L).takeIf { it > 0 }
        val ticket = inputData.getString(PLAN_TICKET)
        if (exactId == null) {
            // Existing periodic work is a registry wake, never a historical ticket.
            if (catchUp || BriefingScheduler.SLOTS.none { it.window == window }) return Result.success()
            return if (BriefingScheduler.wakeAndWait(applicationContext)) Result.success() else Result.retry()
        }
        // Legacy recovery requests do not carry a ticket. Never infer their original slot.
        if (ticket == null) return Result.success()
        val db = InfoAgentDatabase.get(applicationContext)
        val clock = System::currentTimeMillis
        val snapshot = { BriefingScheduler.snapshot(applicationContext) }
        val row = db.scheduleDao().scheduledRun(exactId) ?: return Result.success()
        val now = clock()
        if (now - row.expectedAt > RECOVERY_AGE_MS) return Result.success()
        // A wall-clock adjustment can cause Android to start a ticket before its scheduled time.
        if (row.expectedAt > now) {
            if (row.state != BriefDurablePlanStore.PLANNED) {
                // An owned retry must keep its original WorkManager identity.
                return if (runAttemptCount + 1 < MAX_ATTEMPTS) Result.retry() else Result.success()
            }
            when (BriefDurablePlanStore.rearmEarly(db, exactId, window, ticket, clock, snapshot)) {
                BriefDurablePlanStore.EarlyPlan.ROTATED -> {
                    // Persist-before-enqueue: if the OS handoff fails, a later wake will find
                    // the new canonical ticket; this old ticket can never run the model.
                    BriefingScheduler.wakeAndWait(applicationContext)
                    return Result.success()
                }
                BriefDurablePlanStore.EarlyPlan.NOT_CURRENT -> return Result.success()
                BriefDurablePlanStore.EarlyPlan.NOW_DUE -> Unit
            }
        }

        // Maintain following slots even when this request turns out stale or another worker wins.
        BriefingScheduler.wakeAndWait(applicationContext)
        val owner = "brief-" + java.util.UUID.randomUUID()
        return AgentLockGuard.withLock(db, owner, AgentLockGuard.BRIEF) {
            try {
                StoredContentEpoch.scoped(db) {
                    executeTicket(db, exactId, window, ticket, id.toString(), clock, snapshot) { claim ->
                        runSlot(db, window, claim, catchUp, clock, snapshot)
                    } ?: Result.success()
                }
            } catch (_: StoredContentEpoch.Changed) {
                Result.success()
            } catch (_: ObsoleteBriefTicket) {
                // Another settings/zone snapshot has superseded this attempt before the model call.
                Result.success()
            } catch (_: BriefDurablePlanStore.EarlierPlanPending) {
                Result.retry()
            }
        } ?: Result.retry()
    }

    private suspend fun runSlot(
        db: InfoAgentDatabase, window: String, claim: BriefDurablePlanStore.Claim, catchUp: Boolean,
        clock: () -> Long, snapshot: () -> BriefDurablePlanStore.Snapshot,
    ): Result {
        val record = claim.row
        val zone = claim.snapshot.zone
        val expectedAt = record.expectedAt
        val bizDate = Instant.ofEpochMilli(expectedAt).atZone(zone).toLocalDate().toString()
        suspend fun finish(state: String, slice: Long?, reason: String?): Boolean =
            StoredContentEpoch.write(db) {
                BriefDurablePlanStore.updateClaim(db, claim, state, slice, reason, clock, snapshot)
            }

        val existingRetry = record.runId?.let { db.briefSliceDao().byId(it) }
        val retryOf = existingRetry?.takeIf {
            it.state == "FAILED" && it.bizDate == bizDate && it.trigger == window && it.toTs <= expectedAt
        }?.id
        if (record.runId != null && retryOf == null) {
            finish("MISSED", null, "原简报片段不匹配，未自动重发")
            return Result.success()
        }
        NotificationChannels.ensure(applicationContext)
        val settings = SettingsRepository(applicationContext)
        val current: suspend () -> Boolean = { BriefDurablePlanStore.isCurrent(db, claim, snapshot) }
        val transport = OpenAiCompatibleClient.forScheduledRequests {
            if (!current()) throw ObsoleteBriefTicket()
        }
        val client = GuardedScheduledBriefClient(transport, current)
        val slots = claim.snapshot.slots.associateBy { it.window }
        fun endMin(window: String) = slots.getValue(window).let { it.hour * 60 + it.minute }
        val pipeline = BriefingPipeline(
            db = db, client = client, configProvider = { settings.config(com.infoagent.data.settings.ModelTask.BRIEF) },
            // Content day/cutoff is planned; actual budget remains on the application's real current day.
            boundsProvider = {
                BriefingPipeline.WindowBounds(
                    morningEnd = endMin("MORNING"), afternoonEnd = endMin("AFTERNOON"), eveningEnd = endMin("EVENING"),
                )
            },
        )
        if (autoPrepare(catchUp, runAttemptCount, expectedAt, clock())) {
            try {
                AutoMemoPipeline(db, client, { settings.config(com.infoagent.data.settings.ModelTask.ORGANIZE) },
                    isPaused = { com.infoagent.agent.AutoMemoPause.isPaused(applicationContext) }).run()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Existing behavior: arranging reminders cannot block a scheduled brief.
            }
        }
        if (!BriefDurablePlanStore.isCurrent(db, claim, snapshot)) return Result.success()
        val run = pipeline.generateSlice(
            window, retryOf = retryOf, scheduledBizDate = bizDate, historicalUpperBoundTs = expectedAt,
        )

        val brief = run.brief
        if (run.state == "OK" && brief != null) {
            val late = (clock() - expectedAt) > DEGRADED_THRESHOLD_MS
            if (!finish(if (late) "DEGRADED" else "FIRED", run.sliceId, null)) return Result.success()
            // Persist completion before any notification effect. Do not re-request after an unknown crash.
            try {
                ContentDispatchBoundary.dispatch {
                    StoredContentEpoch.ensure(db)
                    val stored = db.briefSliceDao().byId(run.sliceId)
                    if (stored?.state != "OK" || stored.bizDate != bizDate || stored.trigger != window) {
                        return@dispatch
                    }
                    if (NotificationManagerCompat.from(applicationContext).areNotificationsEnabled()) {
                        val headline = Prompts.briefHeadline(brief)
                        val factory = NotificationFactory(applicationContext, db)
                        val (notificationId, builder) = factory.buildBriefing(
                            sliceId = run.sliceId, bizDate = bizDate,
                            headline = if (late) "补发·原定 " + clockText(expectedAt, zone) + "｜" + headline else headline,
                            body = Prompts.briefToPlainText(brief), stale = false,
                        )
                        NotificationManagerCompat.from(applicationContext).notify(notificationId, builder.build())
                    }
                }
            } catch (e: SecurityException) {
                android.util.Log.w("BriefingWorker", "Notification permission changed", e)
            }
            return Result.success()
        }

        if (run.sliceId > 0 && shouldRetry(run.state, run.permanent, runAttemptCount, client.ambiguousOutcome)) {
            if (finish(BriefDurablePlanStore.RETRY, run.sliceId, null)) return Result.retry()
        }
        finish(briefTerminalWithoutOutput(run.state, run.error), run.sliceId.takeIf { it > 0 }, run.error)
        return Result.success()
    }

    private fun clockText(ts: Long, zone: ZoneId): String =
        ZonedDateTime.ofInstant(Instant.ofEpochMilli(ts), zone).toLocalTime().toString().take(5)
}

/** Empty, successfully evaluated inputs are not a scheduling failure. */
internal fun briefTerminalWithoutOutput(state: String, reason: String?): String =
    when {
        state != "SKIPPED" -> "MISSED"
        isNoBriefContentReason(reason) -> "NO_CONTENT"
        isBriefCooldownReason(reason) -> "SKIPPED_RECENT"
        else -> "MISSED"
    }

internal fun isBriefCooldownReason(reason: String?): Boolean = reason == "间隔不足 5 分钟，已跳过"

internal fun isNoBriefContentReason(reason: String?): Boolean =
    reason?.startsWith("没有新消息，保留待办供今日页查看") == true ||
        reason == "没有筛出需要处理或关注的新消息" ||
        reason == "这一段没有新消息" || reason == "这一段没有新消息可整理" ||
        reason?.startsWith("这一段没有新消息，") == true ||
        reason?.startsWith("这一段没有新消息（") == true ||
        reason?.matches(Regex("""本段检查了 \d+ 条消息，没有符合整理条件的内容(?:；.*)?""")) == true ||
        reason?.matches(Regex("""本段收到 \d+ 条，没有筛出需要处理或关注的消息""")) == true

internal class ObsoleteBriefTicket : CancellationException("scheduled brief no longer current")

/** Gate every model entry, including enrichment and truncation retry. Network failures can be ambiguous. */
internal class GuardedScheduledBriefClient(
    private val delegate: AgentClient,
    private val current: suspend () -> Boolean,
) : AgentClient {
    @Volatile var ambiguousOutcome = false
        private set

    override suspend fun complete(config: ApiConfig, messages: List<ChatMessage>, onDelta: ((String) -> Unit)?): ChatResult {
        if (!current()) throw ObsoleteBriefTicket()
        return try {
            val result = delegate.complete(config, messages, onDelta)
            if (!current()) throw ObsoleteBriefTicket()
            result
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e !is ApiHttpException || e.code !in setOf(400, 401, 403, 404, 406, 415, 422, 429)) {
                ambiguousOutcome = true
            }
            throw e
        }
    }

    override fun cancel() = delegate.cancel()
}
