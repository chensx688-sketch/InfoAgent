package com.infoagent.data.db

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.infoagent.data.repo.IncomingMessage
import com.infoagent.data.repo.IngestResult
import com.infoagent.data.repo.MessageRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class StoredContentClearTest {
    private fun db(name: String) = InfoAgentDatabase.build(
        ApplicationProvider.getApplicationContext<Context>(), name,
    )

    private suspend fun seed(d: InfoAgentDatabase): Long {
        val message = IncomingMessage("qq", "fixture", "样本", "同学", "IN", "text", "测量手簿", 100)
        val id = (MessageRepository(d).ingest(message) as IngestResult.Created).id
        d.messageDao().setConversationMuted("fixture", 1)
        d.openHelper.writableDatabase.execSQL("INSERT INTO memory_forget_marker VALUES ('memo',99)")
        return id
    }

    @Test fun clearsIndexWithPrimaryAndPreservesProtection() = runBlocking<Unit> {
        val d = db("scoped-clear-valid.db")
        try {
            val id = seed(d)
            val names = mutableSetOf<String>()
            d.openHelper.writableDatabase.query(
                "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' " +
                    "AND name NOT LIKE 'wechat_message_fts%' AND name NOT IN ('android_metadata','room_master_table')",
            ).use { while (it.moveToNext()) names += it.getString(0) }
            assertEquals(names, StoredContentClear.removed.toSet() + StoredContentClear.retained)
            assertEquals(listOf(id), d.ftsStore.search("测量手簿"))
            assertEquals(0L, StoredContentEpoch.current(d))
            StoredContentClear.run(d)
            assertEquals(1L, StoredContentEpoch.current(d))
            assertNull(d.messageDao().findById(id))
            assertTrue(d.ftsStore.search("测量手簿").isEmpty())
            assertEquals(1L, d.messageDao().conversation("fixture")?.muted)
            assertEquals(listOf(99L), d.memoryForgetDao().blockedIds("memo", listOf(99)))
        } finally { d.close() }
    }

    @Test fun ftsFaultRollsBackTheEntireCleanup() = runBlocking<Unit> {
        val d = db("scoped-clear-rollback.db")
        try {
            val id = seed(d)
            d.openHelper.writableDatabase.execSQL("DROP TABLE wechat_message_fts")
            assertTrue(runCatching { StoredContentClear.run(d) }.isFailure)
            assertEquals(0L, StoredContentEpoch.current(d))
            assertEquals(id, d.messageDao().findById(id)?.id)
            assertEquals(100L, d.messageDao().conversation("fixture")?.lastTs)
        } finally { d.close() }
    }
}
