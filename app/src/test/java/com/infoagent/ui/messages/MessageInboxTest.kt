package com.infoagent.ui.messages

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.MemoItemEntity
import com.infoagent.data.db.MemoSourceEntity
import com.infoagent.data.db.WechatMessageEntity
import com.infoagent.data.repo.MessageRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class MessageInboxTest {
    private fun original(app: String) = WechatMessageEntity(
        peerId = "same-name", direction = "IN", msgType = "text", ts = 1,
        firstTs = 1, lastTs = 1, appSource = app, dedupKey = "key-$app", content = "text-$app",
    )

    @Test fun sourceIsAppliedBeforeFtsAndLikeLimits() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = InfoAgentDatabase.build(context, "ui-message-inbox-scope.db")
        try {
            val repo = MessageRepository(db)
            val qq = db.messageDao().insert(original("qq").copy(content = "复查单"))
            db.ftsStore.writeRow(db.openHelper.writableDatabase, qq, "复查单", "", "")
            repeat(105) { i ->
                val id = db.messageDao().insert(original("wechat").copy(
                    content = "复查单", dedupKey = "wx-$i", ts = i + 2L,
                ))
                db.ftsStore.writeRow(db.openHelper.writableDatabase, id, "复查单", "", "")
            }
            assertEquals(100, repo.search("复查").size)
            assertEquals(listOf(qq), db.ftsStore.search("复查", 100, QuerySource.Qq.app))
            assertEquals(listOf(qq), repo.search("复查", appSource = QuerySource.Qq.app).map { it.id })
            assertEquals(listOf(qq), repo.search("单", appSource = QuerySource.Qq.app).map { it.id })
        } finally {
            db.close()
        }
        assertEquals("这条消息已撤回", visibleOriginal(original("qq").copy(recalled = 1)))
    }

    @Test fun inboxOnlyShowsOpenAiMemosWithActualOriginalLinks() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = InfoAgentDatabase.build(context, "ui-message-inbox-test.db")
        try {
            val qqId = db.messageDao().insert(original("qq"))
            db.messageDao().insert(original("wechat"))
            val pending = MemoItemEntity(
                kind = "TEMP", text = "pending", sortOrder = 1, cycleDate = "2026-12-16",
                origin = "AI", createdAt = 1, updatedAt = 1,
            )
            val dao = db.memoDao()
            val linked = dao.insert(pending)
            val manual = dao.insert(pending.copy(origin = "MANUAL"))
            val done = dao.insert(pending.copy(done = 1))
            dao.insert(pending.copy(text = "unlinked"))
            for (id in listOf(linked, manual, done)) dao.insertSource(MemoSourceEntity(id, qqId))
            assertEquals(listOf(linked), dao.observeOpenAiMessageMemos(8).first().map { it.id })
            val sourceIds = dao.sourcesOfMemo(linked).map { it.msgId }
            assertEquals(listOf("qq"), db.messageDao().byIds(sourceIds).map { it.appSource })
        } finally {
            db.close()
        }
    }
}
