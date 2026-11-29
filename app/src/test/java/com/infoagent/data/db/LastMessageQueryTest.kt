package com.infoagent.data.db

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

/**
 * 会话列表第二行取的是「每个会话最新一条」。
 *
 * 这条查询必须按 **MAX(id)** 而不是 MAX(ts)：微信同一条通知被系统合并后会多次入库，
 * 时间戳可能完全相同；按 ts 取会拿到更早那一句，用户看到的是「上一句话」而以为丢了消息。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class LastMessageQueryTest {

    private lateinit var db: InfoAgentDatabase

    @Before
    fun setUp() {
        InfoAgentDatabase.resetSingletonForTest()
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, InfoAgentDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        if (::db.isInitialized) db.close()
        InfoAgentDatabase.resetSingletonForTest()
    }

    private fun msg(
        peer: String,
        content: String,
        ts: Long,
        direction: String = "IN",
        sender: String = "张三",
        type: String = "text",
    ) = WechatMessageEntity(
        peerId = peer,
        peerName = peer,
        sender = sender,
        direction = direction,
        msgType = type,
        content = content,
        ts = ts,
        firstTs = ts,
        lastTs = ts,
        dedupKey = "$peer-$content-$ts-$direction",
    )

    @Test
    fun `同一时间戳的两条消息取后入库的那条`() = runBlocking {
        val ts = 1_800_000_000_000L
        db.messageDao().insert(msg("peer-a", "第一句", ts))
        db.messageDao().insert(msg("peer-a", "第二句", ts))
        db.messageDao().insert(msg("peer-b", "另一个会话", ts - 1000))

        val last = db.messageDao().observeLastMessages().first()
        assertEquals(2, last.size)
        assertEquals("第二句", last.first { it.peerId == "peer-a" }.content)
        assertEquals("另一个会话", last.first { it.peerId == "peer-b" }.content)
    }

    @Test
    fun `图片消息能取到类型_预览才有占位符可用`() = runBlocking {
        db.messageDao().insert(msg("peer-a", "看图", 1_800_000_000_000L, type = "image"))
        val last = db.messageDao().observeLastMessages().first().single()
        assertEquals("image", last.msgType)
        assertEquals("看图", last.content)
    }
}

