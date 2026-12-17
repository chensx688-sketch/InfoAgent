package com.infoagent.data.db

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query

/** Local-only operational state for material that exceeded a real brief's prompt limits. */
@Entity(
    tableName = "brief_overflow",
    foreignKeys = [ForeignKey(
        entity = WechatMessageEntity::class, parentColumns = ["id"], childColumns = ["message_id"],
        onDelete = ForeignKey.CASCADE,
    )],
    indices = [Index(value = ["state", "queued_at", "message_id"])],
)
data class BriefOverflow(
    @PrimaryKey @ColumnInfo(name = "message_id") val messageId: Long,
    val fingerprint: String,
    @ColumnInfo(name = "queued_at") val queuedAt: Long,
    val state: String,
    val offer: String? = null,
)

@Dao
interface BriefOverflowDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun append(rows: List<BriefOverflow>)

    @Query("""
        SELECT o.* FROM brief_overflow o
        JOIN wechat_message m ON m.id = o.message_id
        WHERE o.state = 'QUEUED' AND o.queued_at >= :retainSince AND m.ts <= :upper
        ORDER BY o.queued_at, o.message_id LIMIT :limit
    """)
    suspend fun eligible(retainSince: Long, upper: Long, limit: Int): List<BriefOverflow>

    @Query("SELECT * FROM brief_overflow WHERE message_id IN (:ids)")
    suspend fun receipts(ids: List<Long>): List<BriefOverflow>

    @Query("""
        UPDATE brief_overflow SET state='OFFERED', offer=:offer
        WHERE state='QUEUED' AND message_id IN (:ids)
    """)
    suspend fun claim(ids: List<Long>, offer: String): Int

    @Query("UPDATE brief_overflow SET state = 'APPLIED', offer = NULL WHERE state = 'OFFERED' AND offer = :offer")
    suspend fun finish(offer: String)

    @Query("SELECT * FROM brief_overflow WHERE state='OFFERED' AND offer=:offer")
    suspend fun offered(offer: String): List<BriefOverflow>

    @Query("""
        UPDATE brief_overflow SET state='QUEUED', offer=NULL
        WHERE state='OFFERED' AND offer=:offer AND message_id IN (:ids)
    """)
    suspend fun requeueUnsent(offer: String, ids: List<Long>)

    @Query("UPDATE brief_overflow SET state='WITHHELD', offer=NULL WHERE state='OFFERED' AND offer=:offer")
    suspend fun withholdRemainingOffer(offer: String)

    @Query("UPDATE brief_overflow SET state='WITHHELD' WHERE state='QUEUED' AND message_id IN (:ids)")
    suspend fun withhold(ids: List<Long>)

    @Query("DELETE FROM brief_overflow WHERE queued_at < :retainSince")
    suspend fun prune(retainSince: Long)
}
