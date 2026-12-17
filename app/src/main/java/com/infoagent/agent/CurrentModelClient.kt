package com.infoagent.agent

import com.infoagent.data.db.AiConversationPrivacy
import kotlinx.coroutines.CancellationException

internal class ObsoleteModelRequest : CancellationException("model work is no longer current")

/** Gate every model entry, including enrichment and truncation retry. Network failures can be ambiguous. */
internal class CurrentModelClient(
    private val delegate: AgentClient,
    private val current: suspend () -> Boolean,
) : AgentClient {
    // A real delivery observation follows our actual delegate and the same coroutine
    // context. A fake or otherwise opaque delegate cannot claim this capability.
    internal fun forwardsObservedBody(): Boolean = WireBodyDelivery.observesRealBody(delegate)

    @Volatile var ambiguousOutcome = false
        private set

    override suspend fun complete(config: ApiConfig, messages: List<ChatMessage>, onDelta: ((String) -> Unit)?): ChatResult {
        if (!current()) throw ObsoleteModelRequest()
        return try {
            val result = delegate.complete(config, messages, onDelta)
            if (!current()) throw ObsoleteModelRequest()
            result
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // This instance also serves the scheduled AutoMemo prepass. A source veto
            // with a proved non-submission must not make a later Brief result ambiguous.
            val isAuthorityVeto = e is MessageWireSources.Changed || e is AiConversationPrivacy.Revoked ||
                e is AutoMemoDispatchRevoked
            val provedNoUnsettledVeto = isAuthorityVeto && ModelWireGuard.confirmsNoUnsettledSubmission()
            if (!provedNoUnsettledVeto && (e !is ApiHttpException || e.code !in setOf(400, 401, 403, 404, 406, 415, 422, 429))) {
                ambiguousOutcome = true
            }
            throw e
        }
    }

    override fun cancel() = delegate.cancel()
}
