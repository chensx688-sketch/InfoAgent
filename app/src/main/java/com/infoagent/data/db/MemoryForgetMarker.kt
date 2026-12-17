package com.infoagent.data.db

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

/** Device-local suppression only: two identifiers, never the forgotten fact or source text. */
@Entity(tableName = "memory_forget_marker", primaryKeys = ["kind", "local_id"])
data class MemoryForgetMarkerEntity(
    val kind: String,
    @ColumnInfo(name = "local_id") val localId: Long,
)

@Dao
interface MemoryForgetDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun rememberBlocks(markers: List<MemoryForgetMarkerEntity>)

    @Query("SELECT local_id FROM memory_forget_marker WHERE kind = :kind AND local_id IN (:ids)")
    suspend fun blockedIds(kind: String, ids: List<Long>): List<Long>

    @Query("SELECT EXISTS(SELECT 1 FROM memory_forget_marker WHERE kind='fact' AND local_id=:id)")
    suspend fun blocksFactId(id: Long): Boolean
}
