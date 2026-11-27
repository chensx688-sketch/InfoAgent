package com.infoagent.data.repo

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.infoagent.data.db.InfoAgentDatabase
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

/** 结构化消息：同分钟同内容的两条不能互相吞掉；同一数组重投仍要去重 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class StructuredDedupTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private var db: InfoAgentDatabase? = null

    @After
    fun close() {
        db?.close()
    }

    private fun msg(salt: String, ts: Long = 60_000L) = IncomingMessage(
        appSource = "wechat",
        peerId = "王总",
        peerName = "王总",
        sender = "王总",
        direction = "IN",
        msgType = "text",
        content = "好的",
        ts = ts,
        dedupSalt = salt,
    )

    @Test
    fun `同分钟同内容不同盐各自入库`() = runBlocking {
        val database = InfoAgentDatabase.build(context, "dedup-structured.db").also { db = it }
        val repo = MessageRepository(database)

        assertTrue(repo.ingest(msg("#0")) is IngestResult.Created)
        assertTrue(repo.ingest(msg("#1")) is IngestResult.Created)
        assertEquals(2, database.messageDao().countSince(0L))
    }

    @Test
    fun `同一数组重投仍然去重`() = runBlocking {
        val database = InfoAgentDatabase.build(context, "dedup-structured-2.db").also { db = it }
        val repo = MessageRepository(database)

        assertTrue(repo.ingest(msg("#0")) is IngestResult.Created)
        assertTrue(repo.ingest(msg("#0")) is IngestResult.Duplicate)
        assertEquals(1, database.messageDao().countSince(0L))
    }
}