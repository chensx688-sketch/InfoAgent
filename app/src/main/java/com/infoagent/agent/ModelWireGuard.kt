package com.infoagent.agent

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

/** A request-specific authorization check inherited by each real provider attempt. */
internal class ModelWireGuard(private val check: suspend () -> Unit) :
    AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ModelWireGuard> {
        suspend fun ensureIfScoped() {
            coroutineContext[Key]?.check?.invoke()
        }
    }
}
