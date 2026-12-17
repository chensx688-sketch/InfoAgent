package com.infoagent.data.db

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import java.security.MessageDigest
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "brief_followup_saved", primaryKeys = ["slice_id", "turn_id"], foreignKeys = [
    ForeignKey(entity = BriefSliceEntity::class, parentColumns = ["id"], childColumns = ["slice_id"],
        onDelete = ForeignKey.CASCADE),
])
data class SavedBriefFollowup(
    @ColumnInfo(name = "slice_id") val sliceId: Long,
    @ColumnInfo(name = "turn_id") val turnId: String,
    val revision: String,
    val question: String,
    val answer: String,
    @ColumnInfo(name = "saved_at") val savedAt: Long,
)

@Dao
interface BriefFollowupHistoryDao {
    @Query("SELECT * FROM brief_followup_saved WHERE slice_id = :sliceId AND revision = :revision ORDER BY saved_at DESC, turn_id DESC LIMIT 12")
    fun observe(sliceId: Long, revision: String): Flow<List<SavedBriefFollowup>>

    @Query("SELECT COUNT(*) FROM brief_followup_saved WHERE slice_id = :sliceId")
    suspend fun count(sliceId: Long): Int

    @Query("SELECT EXISTS(SELECT 1 FROM brief_followup_saved WHERE slice_id = :sliceId AND turn_id = :turnId)")
    suspend fun contains(sliceId: Long, turnId: String): Boolean

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(item: SavedBriefFollowup): Long

    @Query("DELETE FROM brief_followup_saved WHERE slice_id = :sliceId AND turn_id = :turnId AND revision = :revision")
    suspend fun delete(sliceId: Long, turnId: String, revision: String): Int
}

internal class BriefFollowupReceipt(
    val sliceId: Long,
    val revision: String,
    val generation: Long,
    val turnId: String,
    val question: String,
    val answer: String,
)

internal class BriefFollowupHistory(private val db: InfoAgentDatabase) {
    fun observe(slice: BriefSliceEntity) = db.briefFollowupHistoryDao().observe(slice.id, revision(slice))

    suspend fun save(receipt: BriefFollowupReceipt) = db.withTransaction {
        val current = db.briefSliceDao().byId(receipt.sliceId)
        val dao = db.briefFollowupHistoryDao()
        when {
            current?.state != "OK" || current.payloadJson == null || revision(current) != receipt.revision ||
                StoredContentEpoch.current(db) != receipt.generation -> false
            receipt.question.isBlank() || receipt.question.length > 400 ||
                receipt.answer.isBlank() || receipt.answer.length > 3000 -> false
            dao.contains(receipt.sliceId, receipt.turnId) -> true
            dao.count(receipt.sliceId) >= 12 -> false
            else -> dao.insert(SavedBriefFollowup(receipt.sliceId, receipt.turnId, receipt.revision,
                receipt.question, receipt.answer, System.currentTimeMillis())) != -1L
        }
    }

    suspend fun delete(item: SavedBriefFollowup): Boolean =
        db.briefFollowupHistoryDao().delete(item.sliceId, item.turnId, item.revision) == 1

    companion object {
        fun revision(slice: BriefSliceEntity): String {
            val bytes = "${slice.createdAt}:\u0000${slice.payloadJson.orEmpty()}".toByteArray(Charsets.UTF_8)
            return MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        }

        internal fun installRevisionTrigger(db: SupportSQLiteDatabase) {
            db.execSQL("""CREATE TRIGGER IF NOT EXISTS brief_followup_drop_on_revision
                AFTER UPDATE OF state, payload_json, created_at ON brief_slice
                WHEN NEW.state <> 'OK' OR NEW.payload_json IS NOT OLD.payload_json OR NEW.created_at <> OLD.created_at
                BEGIN DELETE FROM brief_followup_saved WHERE slice_id = NEW.id; END""")
        }
    }
}
