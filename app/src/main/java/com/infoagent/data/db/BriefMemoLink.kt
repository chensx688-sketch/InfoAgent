package com.infoagent.data.db

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

/**
 * Local receipt, not a message source, consent grant or portable backup record.
 * A detail route carries the receipt ID, never a recyclable memo ID or private text.
 */
@Entity(
    tableName = "brief_memo_link",
    foreignKeys = [
        ForeignKey(entity = BriefSliceEntity::class, parentColumns = ["id"], childColumns = ["slice_id"],
            onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = MemoItemEntity::class, parentColumns = ["id"], childColumns = ["memo_id"],
            onDelete = ForeignKey.CASCADE),
    ],
    indices = [Index(value = ["slice_id", "slot"], unique = true), Index(value = ["memo_id"], unique = true)],
)
data class BriefMemoLink(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "slice_id") val sliceId: Long,
    val revision: String,
    val slot: Int,
    @ColumnInfo(name = "memo_id") val memoId: Long,
) {
    companion object {
        internal fun installRevisionTrigger(db: SupportSQLiteDatabase) {
            db.execSQL("""CREATE TRIGGER IF NOT EXISTS brief_memo_drop_on_revision
                AFTER UPDATE OF state, payload_json, created_at, trigger ON brief_slice
                WHEN NEW.state <> 'OK' OR NEW.payload_json IS NOT OLD.payload_json
                    OR NEW.created_at <> OLD.created_at OR NEW.trigger <> OLD.trigger
                BEGIN DELETE FROM brief_memo_link WHERE slice_id = NEW.id; END""")
        }
    }
}

@Dao
interface BriefMemoLinkDao {
    @Query("SELECT * FROM brief_memo_link WHERE slice_id = :sliceId AND revision = :revision")
    fun observe(sliceId: Long, revision: String): Flow<List<BriefMemoLink>>

    @Query("SELECT * FROM brief_memo_link WHERE slice_id = :sliceId AND slot = :slot")
    suspend fun at(sliceId: Long, slot: Int): BriefMemoLink?

    @Query("SELECT * FROM brief_memo_link WHERE memo_id = :memoId")
    suspend fun forMemo(memoId: Long): BriefMemoLink?

    @Query("SELECT m.* FROM memo_item m JOIN brief_memo_link l ON m.id = l.memo_id WHERE l.id = :linkId")
    fun observeTarget(linkId: Long): Flow<List<MemoItemEntity>>

    @Insert
    suspend fun insert(link: BriefMemoLink): Long
}
