package com.infoagent.data.db

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "manual_weekly_memo")
data class ManualWeeklyMemo(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val weekday: Int,
    @ColumnInfo(name = "start_after") val startAfter: String,
    @ColumnInfo(name = "last_emitted") val lastEmitted: String?,
    val enabled: Boolean,
)

@Dao
interface ManualWeeklyMemoDao {
    @Query("SELECT * FROM manual_weekly_memo WHERE enabled = 1 ORDER BY id")
    fun observeEnabled(): Flow<List<ManualWeeklyMemo>>
    @Query("SELECT * FROM manual_weekly_memo WHERE enabled = 1 AND weekday = :weekday AND start_after < :day AND (last_emitted IS NULL OR last_emitted < :day) ORDER BY id")
    suspend fun due(day: String, weekday: Int): List<ManualWeeklyMemo>
    @Query("UPDATE manual_weekly_memo SET last_emitted = :day WHERE id = :id AND enabled = 1 AND start_after < :day AND (last_emitted IS NULL OR last_emitted < :day)")
    suspend fun markEmitted(id: Long, day: String): Int
    @Query("UPDATE manual_weekly_memo SET enabled = 0 WHERE id = :id")
    suspend fun disable(id: Long): Int
    @Query("SELECT * FROM manual_weekly_memo WHERE id = :id AND enabled = 1")
    suspend fun enabledRule(id: Long): ManualWeeklyMemo?
    @Query("SELECT id FROM manual_weekly_memo WHERE enabled = 1 AND title = :title AND weekday = :weekday AND id != :exceptId LIMIT 1")
    suspend fun equivalent(title: String, weekday: Int, exceptId: Long): Long?
    @Query("UPDATE manual_weekly_memo SET title = :title, weekday = :weekday, start_after = :startAfter WHERE id = :id AND enabled = 1")
    suspend fun editRule(id: Long, title: String, weekday: Int, startAfter: String): Int
    @Insert suspend fun insert(row: ManualWeeklyMemo): Long
}
