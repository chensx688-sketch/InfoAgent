package com.infoagent.data.repo

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.infoagent.data.db.InfoAgentDatabase
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

/** §8.8 入库链路验收：事务内 主表+FTS+会话 原子写入、去重刷新、删除同步 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class MessageRepositoryTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var db: InfoAgentDatabase

    @After
    fun close() {
        if (::db.isInitialized) db.close()
    }

    private fun msg(ts: Long = 1L, content: String = "明天下午三点开会") = IncomingMessage(
        appSource = "wechat",
        peerId = "peer-1",
        peerName = "王总",
        sender = "王总",
        direction = "IN",
        msgType = "text",
        content = content,
        ts = ts,
    )

    @Test
    fun `新建消息写入主表 FTS 与会话`() = runBlocking {
        db = InfoAgentDatabase.build(context, "repo-new.db")
        val repo = MessageRepository(db)
        val result = repo.ingest(msg())
        assertTrue(result is IngestResult.Created)
        val id = (result as IngestResult.Created).id
        assertEquals(1L, db.messageDao().countAll())
        assertTrue(db.ftsStore.search("开会").contains(id))
        assertEquals("王总", db.messageDao().conversation("peer-1")?.name)
    }

    @Test
    fun `重复通知只刷新时间不新增（D06）`() = runBlocking {
        db = InfoAgentDatabase.build(context, "repo-dup.db")
        val repo = MessageRepository(db)
        val first = repo.ingest(msg(ts = 100L)) as IngestResult.Created
        val second = repo.ingest(msg(ts = 999L)) // 同内容不同时间，同 notificationKey 空→none
        assertTrue(second is IngestResult.Duplicate)
        assertEquals(first.id, (second as IngestResult.Duplicate).id)
        assertEquals(1L, db.messageDao().countAll())
        assertEquals(999L, db.messageDao().findById(first.id)?.lastTs)
        assertEquals(1L, db.ftsStore.count())
    }

    @Test
    fun `乱序重放不回拨消息和会话的时间`() = runBlocking {
        db = InfoAgentDatabase.build(context, "repo-replay.db")
        val repo = MessageRepository(db)
        val dao = db.messageDao()
        val first = repo.ingest(msg(ts = 1000L)) as IngestResult.Created
        repo.ingest(msg(ts = 1500L))
        val replay = repo.ingest(msg(ts = 1100L))
        assertEquals(IngestResult.Duplicate(first.id), replay)
        val row = dao.findById(first.id)
        assertEquals("去重保留最新一次出现时间", 1500L, row?.lastTs)
        assertEquals("原消息时间和 id 不变", 1000L, row?.ts)
        assertEquals(1500L, dao.conversation("peer-1")?.lastTs)
        assertEquals(1L, dao.countAll())
        assertEquals(1L, db.ftsStore.count())
    }

    @Test
    fun `晚到的新历史消息不覆盖更新的会话排序和名称`() = runBlocking {
        db = InfoAgentDatabase.build(context, "repo-historical.db")
        val repo = MessageRepository(db)
        val dao = db.messageDao()
        val newer = msg(ts = 10_000L, content = "现在有效的会话").copy(peerName = "新名字")
        repo.ingest(newer)
        val olderDuplicate = msg(ts = 2000L, content = "历史原话一").copy(peerName = "旧名字")
        val old = repo.ingest(olderDuplicate) as IngestResult.Created
        assertEquals("历史消息仍保留", 2000L, dao.findById(old.id)?.ts)
        assertEquals(10_000L, dao.conversation("peer-1")?.lastTs)
        assertEquals("新名字", dao.conversation("peer-1")?.name)
        repo.ingest(olderDuplicate.copy(ts = 2500L))
        assertEquals(2500L, dao.findById(old.id)?.lastTs)
        assertEquals(10_000L, dao.conversation("peer-1")?.lastTs)
        val newest = newer.copy(ts = 12_000L, content = "更新的内容", peerName = "最新名字")
        repo.ingest(newest)
        assertEquals(12_000L, dao.conversation("peer-1")?.lastTs)
        assertEquals("最新名字", dao.conversation("peer-1")?.name)
        assertEquals(3L, dao.countAll())
    }

    @Test
    fun `取消关注不清除忽略或关键词规则`() = runBlocking {
        db = InfoAgentDatabase.build(context, "repo-unfocus.db")
        val dao = db.messageDao()
        val rule = com.infoagent.data.db.WatchRuleEntity(
            ruleType = "PEER", value = "peer-1", action = "FOCUS", createdAt = 10,
        )
        dao.insertWatchRule(rule)
        dao.insertWatchRule(rule.copy(action = "IGNORE"))
        dao.insertWatchRule(rule.copy(ruleType = "KEYWORD"))
        dao.insertWatchRule(rule.copy(value = "another"))
        dao.clearFocus("peer-1")
        assertEquals(setOf("another"), dao.focusPeers().toSet())
        assertEquals(listOf("peer-1"), dao.ignoredPeerIds())
        db.openHelper.writableDatabase.query("SELECT COUNT(*) FROM watch_rule WHERE rule_type = 'KEYWORD'").use {
            assertTrue(it.moveToFirst())
            assertEquals(1, it.getInt(0))
        }
    }

    @Test
    fun `撤回先按应用过滤再取最近候选`() = runBlocking {
        db = InfoAgentDatabase.build(context, "repo-recall-app.db")
        val repo = MessageRepository(db)
        val dao = db.messageDao()
        val wechat = repo.ingest(msg(ts = 1000L, content = "微信待撤回")) as IngestResult.Created
        repeat(3) { index ->
            repo.ingest(msg(ts = 2000L + index, content = "QQ 近况 $index").copy(appSource = "qq"))
        }
        val candidates = dao.withdrawCandidates("wechat", "peer-1", "王总", 0L, 3000L)
        assertEquals(listOf(wechat.id), candidates.map { it.id })
        assertEquals(3, dao.withdrawCandidates("qq", "peer-1", "王总", 0L, 3000L).size)
    }

    @Test
    fun `不同 notification_key 视为不同消息`() = runBlocking {
        db = InfoAgentDatabase.build(context, "repo-key.db")
        val repo = MessageRepository(db)
        repo.ingest(msg(content = "好的"))
        repo.ingest(msg(content = "好的").copy(notificationKey = "other:tag", ts = 2L))
        assertEquals(2L, db.messageDao().countAll())
    }

    @Test
    fun `删除消息同步清 FTS`() = runBlocking {
        db = InfoAgentDatabase.build(context, "repo-del.db")
        val repo = MessageRepository(db)
        val id = (repo.ingest(msg()) as IngestResult.Created).id
        repo.deleteMessage(id)
        assertEquals(0L, db.messageDao().countAll())
        assertEquals(0L, db.ftsStore.count())
    }

    @Test
    fun `关闭采集的会话直接丢弃不入库`() = runBlocking {
        db = InfoAgentDatabase.build(context, "repo-muted.db")
        val repo = MessageRepository(db)
        repo.ingest(msg(content = "先建立会话"))
        db.messageDao().setConversationMuted(msg().peerId, 1L)
        val before = db.messageDao().countAll()

        val r = repo.ingest(msg(content = "这条不该进来").copy(ts = msg().ts + 60_000L))
        assertTrue(r is IngestResult.Muted)
        assertEquals("不采集的会话不能占库", before, db.messageDao().countAll())

        // 打开后立即恢复采集
        db.messageDao().setConversationMuted(msg().peerId, 0L)
        val again = repo.ingest(msg(content = "恢复了").copy(ts = msg().ts + 120_000L))
        assertTrue(again is IngestResult.Created)
    }

    @Test
    fun `搜索预览邻句不混入其他应用或粘贴来源`() = runBlocking {
        db = InfoAgentDatabase.build(context, "search-context-by-source.db")
        val repo = MessageRepository(db)
        val dao = db.messageDao()
        val ts = 1_782_612_000_000L
        suspend fun ingest(text: String, platform: String = "wechat", origin: String = "notification") =
            (repo.ingest(msg(ts = ts, content = text).copy(appSource = platform, source = origin)) as IngestResult.Created).id
        val before = ingest("微信前一句")
        ingest("QQ 前一句", "qq")
        ingest("粘贴前一句", origin = "paste")
        val wxHit = ingest("唯一搜寻目标")
        ingest("粘贴后一句", origin = "paste")
        ingest("QQ 后一句", "qq")
        val after = ingest("微信后一句")

        val hit = repo.search("唯一搜寻目标").single()
        assertEquals(wxHit, hit.id)
        assertEquals(before, dao.messageBefore(hit.peerId, hit.appSource, hit.source, hit.ts, hit.id)?.id)
        assertEquals(after, dao.messageAfter(hit.peerId, hit.appSource, hit.source, hit.ts, hit.id)?.id)
        assertEquals(null, dao.messageBefore(hit.peerId, hit.appSource, hit.source, hit.ts, before))
        assertEquals(null, dao.messageAfter(hit.peerId, hit.appSource, hit.source, hit.ts, after))
    }

    @Test
    fun `旧备份没有来源信息只展示显式原话不猜邻句`() = runBlocking {
        db = InfoAgentDatabase.build(context, "unknown-context-source.db")
        val repo = MessageRepository(db)
        val dao = db.messageDao()
        val ts = 1_782_612_000_000L
        val before = (repo.ingest(msg(ts = ts, content = "不确定来源前一句").copy(appSource = "", source = "")) as IngestResult.Created).id
        val hit = (repo.ingest(msg(ts = ts + 1, content = "明确引用但旧来源空白").copy(appSource = "", source = "")) as IngestResult.Created).id
        val after = (repo.ingest(msg(ts = ts + 2, content = "不确定来源后一句").copy(appSource = "", source = "")) as IngestResult.Created).id
        val message = requireNotNull(dao.findById(hit))
        assertEquals(listOf(hit), RefFocusBuilder.load(dao, listOf(hit)).rows.map { it.msg.id })
        assertEquals(null, dao.messageBefore(message.peerId, message.appSource, message.source, message.ts, hit))
        assertEquals(null, dao.messageAfter(message.peerId, message.appSource, message.source, message.ts, hit))
        assertEquals(listOf(before, hit, after), RefFocusBuilder.load(dao, listOf(before, hit, after)).rows.map { it.msg.id })
    }

    @Test
    fun `原话只补同来源上下文但保留跨应用显式引用`() = runBlocking {
        db = InfoAgentDatabase.build(context, "ref-scoped-context.db")
        val repo = MessageRepository(db)
        val dao = db.messageDao()
        val t = 1_782_612_000_000L
        fun raw(pkg: String, content: String, ts: Long, origin: String = "notification"): IncomingMessage {
            val parsed = com.infoagent.capture.NotificationParser.parse(
                com.infoagent.capture.RawNotification(pkg, "同名班级", content, null, "ref-context", "msg", ts),
            ) as com.infoagent.capture.ParseOutcome.Messages
            return parsed.messages.single().copy(
                source = origin, conversationToken = "stable/$pkg", reportedMessageTime = ts,
            )
        }

        val qq = com.infoagent.capture.NotificationParser.QQ
        val wx = com.infoagent.capture.NotificationParser.WECHAT
        val wxContext = (repo.ingest(raw(wx, "微信上下文", t)) as IngestResult.Created).id
        val qqContext = (repo.ingest(raw(qq, "QQ 上下文", t + 1L)) as IngestResult.Created).id
        val paste = (repo.ingest(raw(wx, "这是粘贴的内容", t + 2L, "paste")) as IngestResult.Created).id
        val wxRef = (repo.ingest(raw(wx, "微信引用", t + 3L)) as IngestResult.Created).id
        val qqRef = (repo.ingest(raw(qq, "QQ 引用", t + 4L)) as IngestResult.Created).id
        assertEquals(dao.findById(wxRef)?.peerId, dao.findById(qqRef)?.peerId)
        val one = RefFocusBuilder.load(dao, listOf(wxRef))
        assertEquals(listOf(wxContext, wxRef), one.rows.map { it.msg.id })
        assertEquals(listOf(wxRef), one.rows.filter { it.focused }.map { it.msg.id })
        assertEquals(listOf("stable/$wx", "stable/$wx"), one.rows.map { it.msg.conversationToken })
        assertEquals(listOf(t, t + 3L), one.rows.map { it.msg.reportedMessageTime })
        assertEquals(listOf(qqContext, qqRef), RefFocusBuilder.load(dao, listOf(qqRef)).rows.map { it.msg.id })
        assertEquals(listOf(paste), RefFocusBuilder.load(dao, listOf(paste)).rows.map { it.msg.id })
        val explicit = RefFocusBuilder.load(dao, listOf(qqRef, wxRef))
        assertEquals(listOf(wxContext, wxRef, qqRef), explicit.rows.map { it.msg.id })
        assertEquals(listOf(wxRef, qqRef), explicit.rows.filter { it.focused }.map { it.msg.id })
        val original = requireNotNull(dao.findById(wxRef))
        dao.updateRecalled(wxRef, 1)
        val afterRecall = RefFocusBuilder.observeDisplayed(dao, one).first()
        assertEquals(listOf(wxContext, wxRef), afterRecall.rows.map { it.msg.id })
        assertEquals("", afterRecall.rows.single { it.focused }.msg.content)
        assertEquals(1L, afterRecall.rows.single { it.focused }.msg.recalled)
        assertEquals("stable/$wx", afterRecall.rows.single { it.focused }.msg.conversationToken)
        assertEquals(t + 3L, afterRecall.rows.single { it.focused }.msg.reportedMessageTime)
        dao.deleteById(wxRef)
        assertEquals(wxRef, dao.insert(original.copy(appSource = "qq", dedupKey = "swapped-other-app")))
        val afterReplacement = RefFocusBuilder.observeDisplayed(dao, one).first()
        assertEquals(listOf(wxContext), afterReplacement.rows.map { it.msg.id })
        assertEquals(0, afterReplacement.focusedCount)
    }

    @Test
    fun `按消息 id 取回原文并能拿到同会话上下文`() = runBlocking {
        db = InfoAgentDatabase.build(context, "ref-focus-test.db")
        val repo = MessageRepository(db)
        val t0 = 1_762_400_000_000L
        repo.ingest(msg(ts = t0, content = "预算 8 万能不能做"))
        repo.ingest(msg(ts = t0 + 60_000, content = "报价单已发你"))
        repo.ingest(msg(ts = t0 + 120_000, content = "收到，我看下"))
        repo.ingest(msg(ts = t0 + 7 * 3_600_000L, content = "明天再说")) // 窗口外

        val focused = db.messageDao().byIds(
            listOfNotNull(db.messageDao().findByDedupKey("")?.id).ifEmpty {
                // 用内容定位目标消息（去重键由 repo 生成，这里按内容查）
                db.messageDao().searchLike("报价单", 5).map { it.id }
            },
        )
        assertEquals(1, focused.size)

        val w = RefFocusBuilder.window(focused)
        val context = db.messageDao().aroundPeer("peer-1", "wechat", "notification", w.first, w.last)
        val focus = RefFocusBuilder.build(focused, context)

        assertEquals(3, focus.rows.size)
        assertEquals(1, focus.focusedCount)
        assertEquals("报价单已发你", focus.rows.first { it.focused }.msg.content)
        assertTrue("窗口外的消息不该混进来", focus.rows.none { it.msg.content == "明天再说" })
    }
}