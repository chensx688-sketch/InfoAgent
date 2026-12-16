package com.infoagent.ui.util

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Test

class DeleteFeedbackTest {
    @Test fun failedCommitOrMissingRowDoesNotReportDeletion() = runBlocking {
        var cleanup = false
        val after: suspend () -> Unit = { cleanup = true }
        assertEquals("删除失败，原数据已保留", deleteWithFeedback(after) { error("database") })
        assertEquals("这条记录已不存在", deleteWithFeedback(after) { false })
        assertFalse(cleanup)
    }

    @Test fun postCommitFailureDoesNotClaimOriginalWasRetained() = runBlocking {
        assertEquals("已删除，提醒未能同步", deleteWithFeedback({ error("alarm") }) { true })
        assertEquals("已删除（回收站可恢复）", deleteWithFeedback { true })
    }

    @Test fun cancellationPropagatesFromBothSteps() = runBlocking {
        val cancel = CancellationException("cancel")
        assertSame(cancel, runCatching { deleteWithFeedback { throw cancel } }.exceptionOrNull())
        assertSame(cancel, runCatching { deleteWithFeedback({ throw cancel }) { true } }.exceptionOrNull())
    }
}
