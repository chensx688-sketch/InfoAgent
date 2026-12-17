package com.infoagent.data.db

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.withTransaction
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext

@Entity(tableName = "stored_content_epoch")
data class StoredContentGeneration(
    @PrimaryKey val id: Int,
    val generation: Long,
    @ColumnInfo(name = "capture_cutoff", defaultValue = "0") val captureCutoff: Long = 0L,
    @ColumnInfo(name = "backup_revision", defaultValue = "0") val backupRevision: Long = 0L,
)

@Dao
interface StoredContentGenerationDao {
    @Query("SELECT generation FROM stored_content_epoch WHERE id = 1")
    suspend fun generation(): Long?

    @Query("SELECT * FROM stored_content_epoch WHERE id = 1")
    suspend fun state(): StoredContentGeneration?
}

/** Local-only, durable write fence. A clear and a stale commit cannot both win. */
internal object StoredContentEpoch {
    class Changed : CancellationException("stored content was cleared")

    private class Ticket(val db: InfoAgentDatabase, val generation: Long) :
        AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<Ticket>
    }

    suspend fun current(db: InfoAgentDatabase): Long = db.storedContentGenerationDao().generation() ?: 0L

    suspend fun ensure(db: InfoAgentDatabase, generation: Long) {
        if (current(db) != generation) throw Changed()
    }

    suspend fun ensure(db: InfoAgentDatabase) = ensure(db, requireTicket(db).generation)

    suspend fun ensureIfScoped() {
        currentCoroutineContext()[Ticket]?.let { ensure(it.db, it.generation) }
    }

    suspend fun <T> scoped(db: InfoAgentDatabase, run: suspend () -> T): T {
        val existing = currentCoroutineContext()[Ticket]
        if (existing != null) {
            check(existing.db === db)
            ensure(db, existing.generation)
            return run().also { ensure(db, existing.generation) }
        }
        return withContext(Ticket(db, current(db))) {
            run().also { ensure(db) }
        }
    }

    /** Validate and write in the same Room transaction, including across process restarts. */
    suspend fun <T> write(db: InfoAgentDatabase, commit: suspend () -> T): T = db.withTransaction {
        ensure(db)
        commit()
    }

    private suspend fun requireTicket(db: InfoAgentDatabase): Ticket {
        val ticket = checkNotNull(currentCoroutineContext()[Ticket]) { "missing content write ticket" }
        check(ticket.db === db)
        return ticket
    }
}
