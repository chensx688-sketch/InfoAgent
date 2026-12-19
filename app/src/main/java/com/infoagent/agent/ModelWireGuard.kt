package com.infoagent.agent

import com.infoagent.data.db.AiConversationPrivacy.WirePermit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

/** A request-specific authorization check inherited by each real provider attempt. */
internal class ModelWireGuard(
    private val check: suspend () -> Unit,
    private val checkAtWire: () -> Unit = {},
    private val delivery: WireBodyDelivery? = null,
    private val submit: (suspend (WirePermit, () -> Unit) -> Unit)? = null,
) :
    AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ModelWireGuard> {
        suspend fun ensureIfScoped() {
            coroutineContext[Key]?.check?.invoke()
        }

        suspend fun permit(): WirePermit? {
            val scope = coroutineContext[Key] ?: return null
            if (scope.submit == null) return null
            val attempt = scope.delivery?.newAttempt()
            return WirePermit(
                checkAtWire = scope.checkAtWire,
                bodyStarting = { attempt?.begin() },
                compatibilityRejected = { attempt?.rejectCompatibility() },
            )
        }

        // Missing or opaque observation is never evidence of an unsent result.
        suspend fun confirmsNoUnsettledSubmission(): Boolean =
            coroutineContext[Key]?.delivery?.mayHaveStarted() == false

        suspend fun enqueue(permit: WirePermit?, go: () -> Unit) {
            val gate = coroutineContext[Key]?.submit
            if (gate == null || permit == null) go() else gate(permit, go)
        }
    }
}

/** A later compatibility rejection can settle only the specific observed attempt. */
internal class WireBodyDelivery(private val firstBody: (() -> Unit)? = null) {
    private val opaque = AtomicBoolean()
    private val unsettled = AtomicInteger()
    private val firstObserved = AtomicBoolean()

    fun entering(client: AgentClient) {
        if (!observesRealBody(client)) opaque.set(true)
    }

    fun mayHaveStarted(): Boolean = opaque.get() || unsettled.get() > 0

    internal fun newAttempt() = Attempt()

    internal inner class Attempt {
        private var started = false
        private var rejected = false

        @Synchronized
        fun begin() {
            if (!started && !rejected) {
                started = true
                unsettled.incrementAndGet()
                if (firstBody != null && firstObserved.compareAndSet(false, true)) {
                    try {
                        firstBody.invoke()
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Optional presentation must not prevent the actual transmission.
                    }
                }
            }
        }

        @Synchronized
        fun rejectCompatibility() {
            if (!rejected) {
                rejected = true
                if (started) unsettled.decrementAndGet()
            }
        }
    }

    companion object {
        /** Only these final implementations can convey the real transport capability. */
        internal fun observesRealBody(client: AgentClient): Boolean = when (client) {
            is OpenAiCompatibleClient -> true
            is CurrentModelClient -> client.forwardsObservedBody()
            else -> false
        }
    }
}
