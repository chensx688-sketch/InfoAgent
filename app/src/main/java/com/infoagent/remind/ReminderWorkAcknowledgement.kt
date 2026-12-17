package com.infoagent.remind

import com.google.common.util.concurrent.ListenableFuture
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Observe only WorkManager's enqueue acknowledgement. Timeout does not cancel or prove rejection
 * of an operation it already owns; a late worker still must pass the persisted generation check.
 */
internal suspend fun awaitReminderWorkAcknowledgement(
    timeoutMillis: Long = 2_000,
    await: suspend () -> Unit,
): Boolean = withTimeoutOrNull(timeoutMillis) {
    try {
        await()
        true
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }
} ?: false

/** The timeout cancels the observer, not the WorkManager result future. */
internal suspend fun awaitOwnedWorkResult(result: ListenableFuture<*>) {
    suspendCancellableCoroutine<Unit> { observer ->
        result.addListener({
            if (observer.isActive) {
                try {
                    result.get() // Listener runs only after the future is terminal.
                    observer.resume(Unit)
                } catch (e: java.util.concurrent.CancellationException) {
                    observer.resumeWithException(IllegalStateException("WorkManager rejected this operation", e))
                } catch (e: Exception) {
                    observer.resumeWithException(e)
                }
            }
        }, { command -> command.run() })
    }
}
