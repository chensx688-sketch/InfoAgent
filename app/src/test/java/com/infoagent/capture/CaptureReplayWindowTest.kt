package com.infoagent.capture

import org.junit.Assert.*
import org.junit.Test

class CaptureReplayWindowTest {
    private val cutoff = 10_000L
    private val raw = RawNotification(
        NotificationParser.WECHAT, "合成联系人", "前置预览不应复活", null, postTime = 12_000L,
    )
    private fun row(text: String, at: Long, reported: Boolean = true) =
        RawMessage("测试人", text, at, hasReportedTime = reported)

    @Test fun mixedRowsOnlyKeepStrictlyPostCutoffReportedTimestamps() {
        val mixed = raw.copy(messages = listOf(
            row("旧", 9_000L), row("恰好同毫秒", cutoff), row("未知", raw.postTime, false),
            row("未来", raw.postTime + 1L), row("新", 11_000L),
        ))
        val result = checkNotNull(CaptureReplayWindow.afterClear(mixed, cutoff))
        assertEquals(listOf("新"), result.messages.map { it.text })
        assertNull(result.text)
        assertSame(mixed, CaptureReplayWindow.afterClear(mixed, 0L))
    }

    @Test fun noEligibleStructuredRowCannotFallBackToPlainPreview() {
        assertNull(CaptureReplayWindow.afterClear(raw.copy(hasStructuredPayload = true), cutoff))
        assertNull(CaptureReplayWindow.afterClear(raw.copy(messages = listOf(row("未知", raw.postTime, false))), cutoff))
        assertNull(CaptureReplayWindow.afterClear(raw.copy(messages = listOf(row("旧", cutoff))), cutoff))
    }

    @Test fun platformPostTimeRetainsPlainAndFailsClosedOnClockRollback() {
        assertSame(raw, CaptureReplayWindow.afterClear(raw, cutoff))
        assertNull(CaptureReplayWindow.afterClear(raw.copy(postTime = cutoff), cutoff))
        assertNull(CaptureReplayWindow.afterClear(raw.copy(
            postTime = cutoff - 1L, messages = listOf(row("被回拨后重放", 11_000L)),
        ), cutoff))
    }
}
