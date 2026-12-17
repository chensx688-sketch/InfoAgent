package com.infoagent.capture

/** Limits structured history replay, not proof of when an external sender wrote the text. */
internal object CaptureReplayWindow {
    fun afterClear(raw: RawNotification, cutoff: Long): RawNotification? {
        if (cutoff <= 0L) return raw
        // On a backwards wall clock, fail closed until platform post times pass the cutoff.
        if (raw.postTime <= cutoff) return null
        if (!raw.hasStructuredPayload && raw.messages.isEmpty()) return raw
        val fresh = raw.messages.filter { it.hasReportedTime && it.time > cutoff && it.time <= raw.postTime }
        // Do not allow the publisher preview (including folded/withdrawal fallback)
        // to restore messages just filtered from a structured payload.
        return if (fresh.isEmpty()) null else raw.copy(messages = fresh, text = null, bigText = null)
    }
}
