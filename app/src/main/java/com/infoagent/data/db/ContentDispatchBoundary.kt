package com.infoagent.data.db
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Orders local dispatch, queued listener receipts and a clear in the application process. */
internal object ContentDispatchBoundary {
    private val mutex = Mutex()
    @Volatile private var token = Any()
    fun receipt(): Any = token
    suspend fun <T> accept(receipt: Any, run: suspend () -> T): T? =
        mutex.withLock { if (receipt === token) run() else null }
    suspend fun <T> dispatch(run: suspend () -> T): T = mutex.withLock { run() }
    /** Call outside Room transactions; clear must return normally after commit. */
    suspend fun <T> reset(clear: suspend () -> T): T = mutex.withLock {
        withContext(NonCancellable) { clear().also { token = Any() } }
    }
}
