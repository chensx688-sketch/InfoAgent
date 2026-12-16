package com.infoagent.data.repo

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import androidx.test.core.app.ApplicationProvider
import com.infoagent.capture.ImportParser
import com.infoagent.data.db.ConversationEntity
import com.infoagent.data.db.InfoAgentDatabase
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
class PasteBatchAtomicityTest {
    @Test
    fun sqliteFailureAfterFirstFullInsertRollsBackMessagesConversationsAndSearchThenRetrySucceeds() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "paste-transaction-test.db"
        context.deleteDatabase(name)
        val db = InfoAgentDatabase.build(context, name)
        try {
            val repo = MessageRepository(db)
            val dao = db.messageDao()
            dao.insertConversationIgnore(ConversationEntity(peerId = "静音群", name = "静音群", muted = 1L))
            val paste = ImportParser.parse("同学：提交实训报告\n班长：第二行故障\n静音群：不应入库", baseTs = 1_756_000_110_000)
            val connection = db.openHelper.writableDatabase
            // Assert the first source row, conversation and FTS row are all visible inside
            // the transaction immediately before a real constraint error on the next row.
            connection.execSQL(
                """
                CREATE TRIGGER paste_test_fail BEFORE INSERT ON wechat_message
                WHEN NEW.content = '第二行故障'
                BEGIN
                    SELECT CASE WHEN EXISTS(
                        SELECT 1 FROM wechat_message AS first
                        JOIN conversation AS first_peer ON first_peer.peer_id = first.peer_id
                        JOIN wechat_message_fts AS first_fts ON first_fts.rowid = first.id
                        WHERE first.content = '提交实训报告'
                    ) THEN RAISE(ABORT, 'paste-second-row-after-indexing')
                    ELSE RAISE(ABORT, 'first-row-not-fully-indexed') END;
                END
                """.trimIndent(),
            )
            try {
                repo.ingestPasteBatch(paste)
                fail("expected injected SQLite constraint")
            } catch (error: SQLiteConstraintException) {
                assertTrue(error.message.orEmpty().contains("paste-second-row-after-indexing"))
            }

            assertEquals(0L, dao.countAll())
            assertNull(dao.conversation("同学"))
            assertNull(dao.conversation("班长"))
            assertEquals(1L, dao.conversation("静音群")?.muted)
            assertEquals(0L, db.ftsStore.count())
            assertTrue(db.ftsStore.search("实训").isEmpty())

            connection.execSQL("DROP TRIGGER paste_test_fail")
            assertEquals(2, repo.ingestPasteBatch(paste))
            assertEquals(0, repo.ingestPasteBatch(paste)) // unchanged ordinary time-bucket dedup
            assertEquals(2L, dao.countAll())
            assertEquals(2L, db.ftsStore.count())
            assertEquals(1, db.ftsStore.search("实训").size)
            assertTrue(db.ftsStore.search("不应").isEmpty())
            assertNotNull(dao.conversation("同学"))
            assertNotNull(dao.conversation("班长"))
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }
}
