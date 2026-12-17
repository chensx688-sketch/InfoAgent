package com.infoagent.data.db

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class ContentDispatchBoundaryTest {
    @Test fun resetWaitsForDispatchThenDropsQueuedOldCallback() = runBlocking {
        val old = ContentDispatchBoundary.receipt()
        val continueDispatch = CompletableDeferred<Unit>()
        val dispatch = async(start = CoroutineStart.UNDISPATCHED) {
            ContentDispatchBoundary.dispatch { continueDispatch.await() }
        }
        val clear = async(start = CoroutineStart.UNDISPATCHED) { ContentDispatchBoundary.reset { 42 } }
        val oldCallback = async(start = CoroutineStart.UNDISPATCHED) {
            ContentDispatchBoundary.accept(old) { error("Old callback reached a DB or prefs write") }
        }
        assertFalse(clear.isCompleted)
        continueDispatch.complete(Unit)
        dispatch.await()
        assertEquals(42, clear.await())
        assertNull(oldCallback.await())
        assertEquals(5, ContentDispatchBoundary.accept(ContentDispatchBoundary.receipt()) { 5 })
    }
}
