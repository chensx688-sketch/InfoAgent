package com.infoagent.agent

/** Prepare presentation separately from the final transaction and never expose source text. */
fun interface PreparedMemoReviewCue {
    fun send(validCount: Int)
}

fun interface MemoNotifier {
    suspend fun prepareReviewCue(ticket: String): PreparedMemoReviewCue?
}

object MemoNotifierHolder {
    @Volatile
    var current: MemoNotifier? = null
}
