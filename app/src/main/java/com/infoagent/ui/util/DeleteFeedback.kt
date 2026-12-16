package com.infoagent.ui.util

import kotlinx.coroutines.CancellationException

/** Report commit and subsequent cleanup separately. Never turn cancellation into a toast. */
internal suspend fun deleteWithFeedback(
    afterCommit: suspend () -> Unit = {},
    delete: suspend () -> Boolean,
): String {
    val deleted = try {
        delete()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        return "删除失败，原数据已保留"
    }
    if (!deleted) return "这条记录已不存在"
    return try {
        afterCommit()
        "已删除（回收站可恢复）"
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        "已删除，提醒未能同步"
    }
}
