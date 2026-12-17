package com.infoagent.data.db

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** Local-only; never exported. A restored or reused ID gets no previous approval. */
@Entity(
    tableName = "memory_memo_approval",
    foreignKeys = [ForeignKey(
        entity = MemoItemEntity::class, parentColumns = ["id"], childColumns = ["memo_id"],
        onDelete = ForeignKey.CASCADE,
    )],
)
data class MemoryMemoApproval(
    @PrimaryKey @ColumnInfo(name = "memo_id") val memoId: Long,
    @ColumnInfo(name = "generation") val generation: String,
    @ColumnInfo(name = "fingerprint") val fingerprint: String,
)

@Dao
interface MemoryMemoApprovalDao {
    @Query("SELECT fingerprint FROM memory_memo_approval WHERE memo_id = :id AND generation = :generation")
    suspend fun fingerprint(id: Long, generation: String): String?

    @Query("SELECT * FROM memory_memo_approval WHERE generation = :generation")
    fun observe(generation: String): Flow<List<MemoryMemoApproval>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(row: MemoryMemoApproval)

    @Query("DELETE FROM memory_memo_approval WHERE memo_id = :id")
    suspend fun clear(id: Long)

    @Query("DELETE FROM memory_memo_approval")
    suspend fun clearAll()

    @Query("SELECT m.* FROM memo_item m WHERE m.kind = 'TEMP' AND m.cycle_date = :date " +
        "AND m.ai_origin_proof = " + MemoAiOrigin.USER + " AND m.origin = 'MANUAL' " +
        "AND m.source_msg_id IS NULL AND coalesce(m.source_app, '') = '' " +
        "AND coalesce(m.source_conv, '') = '' AND m.calendar_event_id IS NULL AND trim(m.text) != '' " +
        "AND NOT EXISTS(SELECT 1 FROM memo_source s WHERE s.memo_id = m.id) " +
        "ORDER BY m.sort_order, m.id LIMIT 12")
    fun observeCandidates(date: String): Flow<List<MemoItemEntity>>
}
