package com.infoagent.ui.messages

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.WechatMessageEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

/**
 * 回归：会话详情必须显示**最新** N 条，而不是最旧的 N 条。
 * 旧 SQL `ORDER BY ts ASC LIMIT` 会让 7194 条的群永远停在早期消息。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class MessagePagingTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private var db: InfoAgentDatabase? = null

    @After
    fun close() {
        db?.close()
    }

    private fun message(index: Int): WechatMessageEntity = WechatMessageEntity(
        peerId = "群A",
        peerName = "群A",
        sender = "成员$index",
        direction = "IN",
        msgType = "text",
        content = "第 $index 条",
        ts = 1_000L + index * 1_000L,
        firstTs = 1_000L + index * 1_000L,
        lastTs = 1_000L + index * 1_000L,
        source = "wechat",
        appSource = "wechat",
        dedupKey = "dedup-$index",
    )

    @Test
    fun `首次加载取最新300条并按时间升序返回`() = runBlocking {
        val database = InfoAgentDatabase.build(context, "paging-test.db").also { db = it }
        repeat(400) { database.messageDao().insert(message(it)) }

        val page = database.messageDao().observeMessages("群A", 0L, 300).first()
        assertEquals(300, page.size)
        assertEquals("应包含第 100 条（最新 300 条的起点）", 100, page.first().dedupKey.removePrefix("dedup-").toInt())
        assertEquals("应包含第 399 条（最新一条）", 399, page.last().dedupKey.removePrefix("dedup-").toInt())
        assertTrue("返回必须按时间升序", page.zipWithNext().all { (a, b) -> a.ts <= b.ts })
    }

    @Test
    fun `加载更多向更早扩展而不是更晚`() = runBlocking {
        val database = InfoAgentDatabase.build(context, "paging-more.db").also { db = it }
        repeat(400) { database.messageDao().insert(message(it)) }

        val more = database.messageDao().observeMessages("群A", 0L, 600).first()
        assertEquals(400, more.size)
        assertEquals("最旧的也应包含在内", 0, more.first().dedupKey.removePrefix("dedup-").toInt())
        assertEquals(399, more.last().dedupKey.removePrefix("dedup-").toInt())
    }
}
