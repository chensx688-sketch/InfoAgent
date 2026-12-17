package com.infoagent.data.db

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "reply_disposition", foreignKeys = [ForeignKey(
    entity = WechatMessageEntity::class, parentColumns = ["id"], childColumns = ["message_id"],
    onDelete = ForeignKey.CASCADE,
)])
data class ReplyDisposition(
    @PrimaryKey @ColumnInfo(name = "message_id") val messageId: Long,
    @ColumnInfo(name = "dedup_key") val dedupKey: String,
    @ColumnInfo(name = "app_source") val appSource: String,
    val status: String,
    @ColumnInfo(name = "operation_token") val operationToken: String,
    @ColumnInfo(name = "resume_at") val resumeAt: Long?,
) {
    fun hides(row: WechatMessageEntity, now: Long): Boolean =
        messageId == row.id && dedupKey == row.dedupKey && appSource == row.appSource &&
            (status in setOf("REPLIED", "NO_REPLY") || (status == "LATER" && (resumeAt ?: 0L) > now))
}

@Dao
interface ReplyDispositionDao {
    @Query("SELECT state.* FROM reply_disposition state JOIN wechat_message msg ON state.message_id = msg.id WHERE msg.ts >= :from AND msg.ts < :to")
    fun observeWindow(from: Long, to: Long): Flow<List<ReplyDisposition>>

    @Upsert suspend fun write(row: ReplyDisposition)

    @Query("DELETE FROM reply_disposition WHERE message_id = :id AND dedup_key = :dedup AND app_source = :app AND operation_token = :token")
    suspend fun undo(id: Long, dedup: String, app: String, token: String): Int
}
