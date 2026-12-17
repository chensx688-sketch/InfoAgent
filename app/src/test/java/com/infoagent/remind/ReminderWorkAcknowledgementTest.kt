package com.infoagent.remind

import com.google.common.util.concurrent.ListenableFuture
import java.util.concurrent.Callable
import java.util.concurrent.Executor
import java.util.concurrent.FutureTask
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ReminderWorkAcknowledgementTest {
    @Test fun confirmsCompletionButNotFailureOrTimeout() = runTest {
        assertTrue(awaitReminderWorkAcknowledgement(500) {})
        assertFalse(awaitReminderWorkAcknowledgement(500) { error("enqueue failed") })
        assertFalse(awaitReminderWorkAcknowledgement(500) { awaitCancellation() })
        assertEquals(500L, currentTime)
    }

    private class PendingWork : FutureTask<Unit>(Callable { Unit }), ListenableFuture<Unit> {
        private var listener: Pair<Runnable, Executor>? = null
        override fun addListener(listener: Runnable, executor: Executor) {
            if (isDone) executor.execute(listener) else this.listener = listener to executor
        }
        override fun done() {
            listener?.let { (callback, executor) -> executor.execute(callback) }
        }
    }

    @Test fun timedOutObservationDoesNotEraseIndependentlyAcceptedWork() = runTest {
        val operation = PendingWork()
        assertFalse(awaitReminderWorkAcknowledgement(500) { awaitOwnedWorkResult(operation) })
        assertFalse(operation.isCancelled)
        operation.run()
        assertTrue(operation.isDone)
        assertTrue(awaitReminderWorkAcknowledgement(500) { awaitOwnedWorkResult(operation) })
        assertEquals(500L, currentTime)
    }

    @Test fun enclosingCancellationIsNotReportedAsEnqueueRejection() = runTest {
        val entered = CompletableDeferred<Unit>()
        val observer = async {
            awaitReminderWorkAcknowledgement(500) { entered.complete(Unit); awaitCancellation() }
        }
        entered.await()
        observer.cancelAndJoin()
        assertTrue(observer.isCancelled)
        assertEquals(0L, currentTime)
    }
}
