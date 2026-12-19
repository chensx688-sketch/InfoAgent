package com.infoagent.capture

import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.infoagent.remind.awaitOwnedWorkResult
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Only verified system callbacks mark a service connected. Compare instance identity even after a disconnect. */
internal class CaptureBinding {
    data class Snapshot(val owner: Long? = null, val loss: Long = 0L)
    private var newest = 0L
    private var retiredThrough = 0L
    private var acceptedOwnerRetired = false
    private val current = MutableStateFlow(Snapshot())
    val snapshots = current.asStateFlow()
    val value get() = snapshots.value

    @Synchronized
    fun connected(owner: Long, allowed: Boolean): Boolean {
        if (!allowed || owner < newest ||
            (owner == newest && acceptedOwnerRetired) || (owner > newest && owner <= retiredThrough)) return false
        if (owner != newest) acceptedOwnerRetired = false
        newest = owner
        current.value = current.value.copy(owner = owner)
        return true
    }

    @Synchronized
    fun disconnected(owner: Long): Boolean {
        val old = current.value
        if (old.owner != owner) return false
        current.value = Snapshot(loss = old.loss + 1L)
        return true
    }

    @Synchronized
    fun destroyed(owner: Long): Boolean {
        retiredThrough = maxOf(retiredThrough, owner)
        if (owner == newest) acceptedOwnerRetired = true
        return disconnected(owner)
    }

    @Synchronized
    fun permissionLost() {
        if (current.value.owner != null) current.value = current.value.copy(owner = null)
    }
}

/** Platform authorization is separate from local approval to ask Android to reconnect. */
object CaptureRecovery {
    internal const val PREFS = "capture_recovery_v2"
    internal const val RETRY_TOKEN = "recovery_episode"
    internal const val RETRY_DELAY_MS = 30_000L
    internal const val WAKE_WORK = "capture_recovery_wake_v2"
    private const val OLD_PERIODIC = "capture_watchdog_periodic"
    private const val OLD_ONESHOT = "capture_watchdog_once"
    private const val ENABLED = "auto"
    private const val GRANTED = "last_granted"
    private const val TOKEN = "owner"
    private const val STAGE = "stage"
    private const val EDGE = "local_loss"
    private const val START_ELAPSED = "episode_start_elapsed"
    private const val START_WALL = "episode_start_wall"
    private const val PROCESS = "process"
    private const val CONSENT = "consent_v"
    private const val MANUAL_COOLDOWN_MS = 15_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val serial = Any()
    private val process = UUID.randomUUID().toString()
    private val instances = AtomicLong()
    private val binding = CaptureBinding()
    internal val connection = binding.snapshots
    internal val isConnected get() = binding.value.owner != null
    private var lastRequestAt: Long? = null
    private var inFlight = false
    private var lastObservedRevocation = 0L

    internal fun nextOwner(): Long = instances.incrementAndGet()
    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun enabled(context: Context): Boolean = prefs(context).getBoolean(ENABLED, true)

    /** Enable/disable is one local mutation; queued work cannot use a previous choice after a fast off/on. */
    suspend fun setEnabled(context: Context, enabled: Boolean): Boolean = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val old = synchronized(serial) {
            val p = prefs(app)
            if (p.contains(ENABLED) && p.getBoolean(ENABLED, true) == enabled) return@withContext true
            val old = p.getString(TOKEN, null)
            val saved = p.edit().putBoolean(ENABLED, enabled)
                .putLong(CONSENT, p.getLong(CONSENT, 0L) + 1L)
                .remove(TOKEN).remove(STAGE).commit()
            if (!saved) return@withContext false
            lastRequestAt = null
            old
        }
        retire(app, old)
        if (enabled) wake(app)
        true
    }

    fun wake(context: Context, visible: Boolean = false) {
        val app = context.applicationContext
        scope.launch { inspect(app, visible) }
    }

    /** BroadcastReceiver can await durable WorkManager ownership, without waiting for platform Binder. */
    internal suspend fun handOff(context: Context) {
        val wm = WorkManager.getInstance(context)
        val request = OneTimeWorkRequestBuilder<CaptureWatchdogWorker>().addTag(WAKE_WORK).build()
        awaitOwnedWorkResult(wm.enqueueUniqueWork(WAKE_WORK, ExistingWorkPolicy.KEEP, request).result)
    }

    fun retireLegacy(context: Context) {
        val app = context.applicationContext
        scope.launch {
            runCatching {
                val wm = WorkManager.getInstance(app)
                wm.cancelUniqueWork(OLD_PERIODIC)
                wm.cancelUniqueWork(OLD_ONESHOT)
                app.getSharedPreferences("capture_keepalive", Context.MODE_PRIVATE).edit().remove("running").apply()
            }
        }
    }

    internal fun onConnected(context: Context, owner: Long): Boolean {
        val revocation = synchronized(serial) { lastObservedRevocation }
        if (!NotificationAccess.isGranted(context)) return false
        val old = synchronized(serial) {
            if (lastObservedRevocation != revocation || !binding.connected(owner, true)) return false
            val p = prefs(context)
            val old = p.getString(TOKEN, null)
            // In-memory invalidation before the callback can yield or a new loss can be admitted.
            p.edit().remove(TOKEN).remove(STAGE).putBoolean(GRANTED, true).apply()
            old
        }
        retire(context, old)
        return true
    }

    internal fun onDisconnected(context: Context, owner: Long): Boolean {
        if (!synchronized(serial) { binding.disconnected(owner) }) return false
        // The loss identity changes synchronously. Any foreground inspector uses the same edge.
        wake(context)
        return true
    }

    internal fun onDestroyed(context: Context, owner: Long): Boolean {
        if (!synchronized(serial) { binding.destroyed(owner) }) return false
        wake(context)
        return true
    }

    private fun retire(context: Context, token: String?) {
        if (token == null) return
        scope.launch { runCatching { WorkManager.getInstance(context).cancelUniqueWork(retryName(token)) } }
    }

    private data class Observed(val owner: String?, val consent: Long, val binding: CaptureBinding.Snapshot,
        val grant: Boolean)
    private fun observation(context: Context): Observed = synchronized(serial) {
        val p = prefs(context)
        Observed(p.getString(TOKEN, null), p.getLong(CONSENT, 0L), binding.value, p.getBoolean(GRANTED, false))
    }

    private fun noteDenied(context: Context, before: Observed) {
        val old = synchronized(serial) {
            if (observation(context) != before) return
            if (before.grant || before.owner != null || before.binding.owner != null) {
                lastObservedRevocation++
                lastRequestAt = null
            }
            binding.permissionLost()
            prefs(context).edit().remove(TOKEN).remove(STAGE).putBoolean(GRANTED, false).apply()
            before.owner
        }
        retire(context, old)
    }

    private data class Planned(
        val ticket: String, val edge: CaptureBinding.Snapshot, val delayMs: Long? = null, val send: Boolean = true,
    )

    /** Claims at most one immediate and one delayed request. No Binder call under this monitor. */
    @Suppress("UNUSED_PARAMETER")
    internal suspend fun inspect(
        context: Context, visible: Boolean = false, delayed: String? = null,
        registerRetry: suspend (Context, String, Long) -> Unit = ::registerOwnedRetry,
        request: (Context) -> Unit = ::platformRebind,
    ) {
        val app = context.applicationContext
        val before = observation(app)
        if (!NotificationAccess.isGranted(app)) {
            noteDenied(app, before)
            return
        }
        if (binding.value.owner != null) return
        val plan = plan(app, delayed) ?: return
        plan.delayMs?.let { delayMs ->
            try {
                withTimeoutOrNull(1_500L) { registerRetry(app, plan.ticket, delayMs) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Foreground or event-driven recovery can re-register this exact delayed
                // ticket, but can never replay its already claimed immediate attempt.
            }
        }
        if (!plan.send) return
        val beforeSend = observation(app)
        if (!NotificationAccess.isGranted(app)) {
            noteDenied(app, beforeSend)
            return
        }
        // This is the start boundary. A later opt-out cannot retract a Binder call already submitted.
        val send = synchronized(serial) {
            val p = prefs(app)
            if (!p.getBoolean(ENABLED, true) || p.getString(TOKEN, null) != plan.ticket ||
                binding.value != plan.edge) false
            else reserveRequest()
        }
        if (send) sendReserved(app, request)
    }

    private suspend fun registerOwnedRetry(context: Context, token: String, delayMs: Long) {
        val request = OneTimeWorkRequestBuilder<CaptureWatchdogWorker>()
            .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
            .setInputData(workDataOf(RETRY_TOKEN to token))
            .build()
        awaitOwnedWorkResult(WorkManager.getInstance(context).enqueueUniqueWork(
            retryName(token), ExistingWorkPolicy.KEEP, request,
        ).result)
    }

    private fun plan(context: Context, delayed: String?): Planned? {
        var retired: String? = null
        val result = synchronized(serial) {
            val p = prefs(context)
            val snapshot = binding.value
            if (snapshot.owner != null || !p.getBoolean(ENABLED, true)) return@synchronized null
            val old = p.getString(TOKEN, null)
            val wasGranted = p.getBoolean(GRANTED, false)
            val oldProc = p.getString(PROCESS, null)
            val stage = p.getInt(STAGE, 0)
            val newEdge = snapshot.loss != 0L &&
                (oldProc != process || p.getLong(EDGE, -1L) != snapshot.loss)
            if (delayed != null) {
                if (delayed != old || !wasGranted || stage != 1 || newEdge) return@synchronized null
                if (oldProc == process && SystemClock.elapsedRealtime() - p.getLong(START_ELAPSED, 0L) < RETRY_DELAY_MS)
                    return@synchronized null
                if (!p.edit().putInt(STAGE, 2).commit()) return@synchronized null
                return@synchronized Planned(delayed, snapshot)
            }
            if (old != null && wasGranted && !newEdge) {
                if (stage != 1) return@synchronized null
                val elapsed = if (oldProc == process) {
                    SystemClock.elapsedRealtime() - p.getLong(START_ELAPSED, 0L)
                } else System.currentTimeMillis() - p.getLong(START_WALL, System.currentTimeMillis())
                return@synchronized Planned(old, snapshot, (RETRY_DELAY_MS - elapsed.coerceAtLeast(0L)).coerceAtLeast(0L), send = false)
            }
            val next = UUID.randomUUID().toString()
            if (!p.edit().putString(TOKEN, next).putInt(STAGE, 1).putBoolean(GRANTED, true)
                    .putString(PROCESS, process).putLong(EDGE, snapshot.loss)
                    .putLong(START_ELAPSED, SystemClock.elapsedRealtime())
                    .putLong(START_WALL, System.currentTimeMillis()).commit()) return@synchronized null
            retired = old
            Planned(next, snapshot, RETRY_DELAY_MS)
        }
        retire(context, retired)
        return result
    }

    /** A caller can ask once even with auto-reconnect off. It does not implicitly opt in. */
    fun requestManually(context: Context) {
        val app = context.applicationContext
        scope.launch {
            val before = observation(app)
            if (!NotificationAccess.isGranted(app)) {
                noteDenied(app, before)
                return@launch
            }
            if (synchronized(serial) { binding.value.owner == null && reserveRequest() }) sendReserved(app, ::platformRebind)
        }
    }

    private fun reserveRequest(): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (inFlight || lastRequestAt?.let { now - it in 0L until MANUAL_COOLDOWN_MS } == true) return false
        lastRequestAt = now
        inFlight = true
        return true
    }

    private fun sendReserved(context: Context, request: (Context) -> Unit) {
        try { request(context) } finally { synchronized(serial) { inFlight = false } }
    }

    private fun platformRebind(context: Context) {
        runCatching {
            NotificationListenerService.requestRebind(ComponentName(context, NotifyCaptureService::class.java))
        }
    }

    internal fun retryName(token: String) = "capture_recovery_retry_v2:$token"
}
