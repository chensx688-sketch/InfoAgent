package com.infoagent.data.util

import com.infoagent.data.db.InfoAgentDatabase
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * 同类任务用同名租约互斥。不同类型的任务可以并行。
 */
object AgentLockGuard {

    /** 兼容旧调用：全局锁名 */
    const val NAME = "agent"

    /** P1-6：按任务类型分锁，记忆/自动整理不再被长简报阻塞 */
    const val BRIEF = "brief"
    const val MEMORY = "memory"
    const val AUTOMEMO = "automemo"

    private const val LEASE_MS = 10 * 60_000L

    /** 拿到锁执行 [block]，拿不到返回 null（调用方按「稍后重试」处理） */
    suspend fun <T> withLock(
        db: InfoAgentDatabase,
        owner: String,
        name: String = NAME,
        block: suspend () -> T,
    ): T? {
        val dao = db.scheduleDao()
        dao.ensureLockRow(name)
        val now = System.currentTimeMillis()
        // SQL 提交和收到结果之间也可能发生取消，不能让已获取的锁等到租约过期。
        val acquired = withContext(NonCancellable) {
            dao.acquireLock(name, owner, now, now + LEASE_MS)
        }
        if (acquired <= 0) return null
        return try {
            block()
        } finally {
            withContext(NonCancellable) { dao.releaseLock(name, owner) }
        }
    }
}
