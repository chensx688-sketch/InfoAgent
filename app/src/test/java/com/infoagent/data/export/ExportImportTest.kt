package com.infoagent.data.export

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.infoagent.data.db.InfoAgentDatabase
import com.infoagent.data.db.MemoItemEntity
import com.infoagent.data.db.MemoryFactEntity
import com.infoagent.data.repo.IncomingMessage
import com.infoagent.data.repo.IngestResult
import com.infoagent.data.repo.MessageRepository
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

/** A04 验收：导出 → 新库导入 → 数据与检索恢复一致；schema 版本守卫；回收站恢复（D40） */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class ExportImportTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext<Context>()
    private val dbs = mutableListOf<InfoAgentDatabase>()

    @After
    fun closeAll() {
        dbs.forEach { it.close() }
        dbs.clear()
    }

    private fun db(name: String): InfoAgentDatabase = InfoAgentDatabase.build(context, name).also { dbs.add(it) }

    @Test
    fun reminderOffsetSurvivesBackupAndLegacyKeepsSameInstant() = runBlocking {
        val source = db("reminder-lead-source.db")
        val deadline = 2_000_000_000_000L
        val id = com.infoagent.data.repo.MemoRepository(source).add("TEMP", "合成截止时间", deadline, reminderLeadMinutes = 15)
        val backup = ExportService(source).export()
        val restored = db("reminder-lead-v7.db")
        ImportService(restored).restore(backup)
        val memo = requireNotNull(restored.memoDao().byId(id))
        assertEquals(deadline, memo.assignedTime)
        assertEquals(15, memo.reminderLeadMinutes)
        assertEquals(deadline - 900_000L, com.infoagent.data.db.MemoScheduleTime.at(memo))

        val legacy = JSONObject(backup).put("schema_version", 6)
        legacy.getJSONObject("tables").getJSONArray("memo_item").getJSONObject(0).remove("reminder_lead_minutes")
        val legacyDb = db("reminder-lead-v6.db")
        ImportService(legacyDb).restore(legacy.toString())
        assertEquals(deadline, com.infoagent.data.db.MemoScheduleTime.at(requireNotNull(legacyDb.memoDao().byId(id))))
    }

    @Test
    fun recycleSnapshotFailureLeavesOriginalMessageAndMemoIntact() = runBlocking {
        val d = db("recycle-snapshot-failure.db")
        val repo = MessageRepository(d)
        val memos = com.infoagent.data.repo.MemoRepository(d)
        val id = (repo.ingest(IncomingMessage("qq", "p", "测试", "同学", "IN", "text", "测量手簿", 100L))
            as IngestResult.Created).id
        val memo = requireNotNull(memos.addFromMessage(id))
        d.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER abort_recycle BEFORE INSERT ON recycle BEGIN SELECT RAISE(ABORT,'fixture'); END",
        )
        assertTrue(runCatching { repo.deleteMessage(id) }.isFailure)
        assertTrue(runCatching { memos.delete(memo) }.isFailure)
        assertEquals(id, d.messageDao().findById(id)?.id)
        assertEquals(memo, d.memoDao().byId(memo)?.id)
        assertEquals(listOf(id), d.ftsStore.search("测量手簿"))
    }

    @Test
    fun freshMessageRecycleRetainsIdAttachmentAndExistingMemoReference() = runBlocking {
        val d = db("recycle-exact-identity.db")
        val repo = MessageRepository(d)
        val id = (repo.ingest(IncomingMessage("qq", "p", "测试", "同学", "IN", "text", "测量手簿", 100L))
            as IngestResult.Created).id
        val memo = requireNotNull(com.infoagent.data.repo.MemoRepository(d).addFromMessage(id))
        val sql = d.openHelper.writableDatabase
        sql.execSQL("INSERT INTO attach_item(id,msg_id,type,content,ts) VALUES(8,?,'URL',NULL,100)", arrayOf(id))
        val original = d.messageDao().findById(id)
        val attachments = d.messageDao().attachesOf(id)
        repo.deleteMessage(id)
        assertEquals(null, d.messageDao().findById(id))
        assertTrue(d.messageDao().attachesOf(id).isEmpty())
        val rec = d.memoryDao().recycleList(System.currentTimeMillis(), 10).single()
        val otherId = (repo.ingest(IncomingMessage("qq", "p", "测试", "同学", "IN", "text", "另一条", 101L))
            as IngestResult.Created).id
        sql.execSQL("INSERT INTO attach_item(id,msg_id,type,ts) VALUES(8,?,'URL',101)", arrayOf(otherId))
        val controller = RecycleController(d)
        assertEquals(false, controller.restore(rec.id))
        assertEquals(null, d.messageDao().findById(id))
        assertEquals(otherId, d.messageDao().attachesOf(otherId).single().msgId)
        assertEquals(rec.id, d.memoryDao().recycle(rec.id)?.id)
        sql.execSQL("DELETE FROM attach_item WHERE msg_id=?", arrayOf(otherId))
        assertTrue(controller.restore(rec.id))
        assertEquals(original, d.messageDao().findById(id))
        assertEquals(attachments, d.messageDao().attachesOf(id))
        assertEquals(id, d.memoDao().byId(memo)?.sourceMsgId)
        assertEquals(id, d.memoDao().sourcesOfMemo(memo).single().msgId)
        assertEquals(listOf(id), d.ftsStore.search("测量手簿"))
        assertEquals(null, d.memoryDao().recycle(rec.id))
    }

    @Test
    fun `置顶标记随备份一起搬家（v13）`() = runBlocking {
        val src = db("pin-src.db")
        val repo = MessageRepository(src)
        repo.ingest(
            IncomingMessage("wechat", "p1", "王总", "王总", "IN", "text", "明天下午三点开会", 100L),
        )
        repo.ingest(
            IncomingMessage("wechat", "p2", "家人群", "妈妈", "IN", "text", "周末回家吃饭", 200L, isGroup = true),
        )
        src.messageDao().setConversationPinned("p1", 1L)

        val backup = ExportService(src).export()
        assertTrue("置顶列要进备份", backup.contains("pinned"))

        val dst = db("pin-dst.db")
        ImportService(dst).restore(backup)
        assertEquals("p1 应仍是置顶", 1L, dst.messageDao().conversation("p1")?.pinned)
        assertEquals("p2 不应被置顶", 0L, dst.messageDao().conversation("p2")?.pinned)
        assertEquals("置顶查询要能查到", listOf("p1"), dst.messageDao().pinnedPeers())
    }

    @Test
    fun `导出后导入新库 数据与中文检索一致（A04）`() = runBlocking {
        val src = db("exp-src.db")
        val repo = MessageRepository(src)
        repo.ingest(
            IncomingMessage("wechat", "p1", "王总", "王总", "IN", "text", "明天下午三点开会", 100L),
        )
        repo.ingest(
            IncomingMessage("wechat", "p2", "家人群", "妈妈", "IN", "text", "周末回家吃饭", 200L, isGroup = true),
        )
        src.memoDao().insert(
            MemoItemEntity(
                kind = "TEMP", text = "买猫粮", sortOrder = 1, cycleDate = "2026-11-04",
                createdAt = 1L, updatedAt = 1L,
            ),
        )

        val backup = ExportService(src).export()
        assertTrue(backup.contains("\"wechat_message\""))
        assertTrue("导出不得含 api_key", !backup.contains("api_key"))

        val dst = db("exp-dst.db")
        val report = ImportService(dst).restore(backup)
        assertEquals(2, report.messagesImported)
        assertEquals(0, report.messagesSkipped)
        assertEquals(1, report.memosImported)

        assertEquals(2L, dst.messageDao().countAll())
        assertTrue("导入后中文检索可用（FTS 重建）", dst.ftsStore.search("开会").isNotEmpty())
        assertTrue(dst.ftsStore.search("回家").isNotEmpty())
        assertEquals(1, dst.memoDao().list("2026-11-04", "TEMP").size)
    }

    @Test
    fun `重复导入幂等（dedup_key SKIP）`() = runBlocking {
        val src = db("exp-dup-src.db")
        MessageRepository(src).ingest(
            IncomingMessage("wechat", "p1", "王总", "王总", "IN", "text", "明天下午三点开会", 100L),
        )
        val backup = ExportService(src).export()

        val dst = db("exp-dup-dst.db")
        val first = ImportService(dst).restore(backup)
        val second = ImportService(dst).restore(backup)
        assertEquals(1, first.messagesImported)
        assertEquals(1, second.messagesSkipped)
        assertEquals(1L, dst.messageDao().countAll())
    }

    @Test
    fun `记忆的时间有效性在导出导入后保留（P0-2）`() = runBlocking {
        val src = db("exp-mem-src.db")
        src.memoryDao().insertFact(
            MemoryFactEntity(
                category = "HABIT", subject = "住址", factText = "以前住城西",
                confidence = 60, evidenceCount = 2, status = "ACTIVE",
                validFrom = 100L, validTo = 200L, createdAt = 100L, updatedAt = 200L,
            ),
        )
        src.memoryDao().insertFact(
            MemoryFactEntity(
                category = "HABIT", subject = "住址", factText = "现在住滨江",
                confidence = 70, evidenceCount = 3, status = "ACTIVE",
                validFrom = 200L, validTo = null, createdAt = 200L, updatedAt = 200L,
            ),
        )
        val backup = ExportService(src).export()
        assertTrue("schema_version 应升到 7：$backup", backup.contains("\"schema_version\": 7"))

        val dst = db("exp-mem-dst.db")
        ImportService(dst).restore(backup)
        val rows = mutableListOf<Pair<Long, Long?>>()
        dst.openHelper.readableDatabase.query("SELECT valid_from, valid_to FROM memory_fact ORDER BY id").use { c ->
            while (c.moveToNext()) {
                val to = if (c.isNull(1)) null else c.getLong(1)
                rows += c.getLong(0) to to
            }
        }
        assertEquals(2, rows.size)
        assertEquals(100L to 200L, rows[0])
        assertEquals(200L to null, rows[1])
    }

    @Test
    fun `高于当前版本的导入包被拒绝`() = runBlocking {
        val dst = db("exp-ver.db")
        val bad = JSONObject().put("schema_version", 99).put("tables", JSONObject()).toString()
        var failed = false
        try {
            ImportService(dst).restore(bad)
        } catch (e: ImportService.UnsupportedSchema) {
            failed = true
        }
        assertTrue(failed)
    }

    @Test
    fun `回收站恢复备忘与消息（D40）`() = runBlocking {
        val d = db("recycle.db")
        val recycle = RecycleController(d)

        val memoId = d.memoDao().insert(
            MemoItemEntity(kind = "TEMP", text = "临时备忘", sortOrder = 1, cycleDate = "2026-11-04", createdAt = 1L, updatedAt = 1L),
        )
        recycle.softDelete(
            "memo_item",
            JSONObject()
                .put("id", memoId).put("kind", "TEMP").put("text", "临时备忘")
                .put("sort_order", 1).put("done", 0).put("cycle_date", "2026-11-04")
                .put("created_at", 1L).put("updated_at", 1L),
        )
        d.memoDao().delete(memoId)

        val rec = d.memoryDao().recycleList(System.currentTimeMillis(), 10).first()
        assertTrue(recycle.restore(rec.id))
        assertEquals("临时备忘", d.memoDao().list("2026-11-04", "TEMP").first().text)

        // 消息恢复（含 FTS 补写）
        val repo = MessageRepository(d)
        val mid = (repo.ingest(IncomingMessage("wechat", "p1", "王总", "王总", "IN", "text", "被删的消息", 100L)) as IngestResult.Created).id
        val rowJson = JSONObject()
            .put("peer_id", "p1").put("peer_name", "王总").put("sender", "王总")
            .put("direction", "IN").put("msg_type", "text").put("content", "被删的消息")
            .put("ts", 100L).put("first_ts", 100L).put("last_ts", 100L)
            .put("source", "notification").put("app_source", "wechat")
            .put("dedup_key", "recycle-dedup-1").put("recalled", 0).put("archived", 0).put("flagged", 0)
        // Model an old no-ID snapshot without adding a second, fresh snapshot for the same row.
        recycle.softDelete("wechat_message", rowJson)
        d.messageDao().deleteById(mid)
        d.ftsStore.delete(mid)
        val rec2 = d.memoryDao().recycleList(System.currentTimeMillis(), 10).single()
        assertTrue(recycle.restore(rec2.id))
        assertEquals(1L, d.messageDao().countAll())
        assertTrue(d.ftsStore.search("被删").isNotEmpty())
    }

    @Test
    fun `导入后备忘与消息来源指向新 id（A4）`() = runBlocking {
        val src = db("remap-src.db")
        val repo = MessageRepository(src)
        val oldMsgId = (repo.ingest(
            IncomingMessage("wechat", "p1", "王总", "王总", "IN", "text", "明天带合同", 100L),
        ) as IngestResult.Created).id
        val memoId = src.memoDao().insert(
            MemoItemEntity(
                kind = "TEMP", text = "带合同", sortOrder = 1, cycleDate = "2026-11-04",
                origin = "AI", sourceApp = "wechat", sourceConv = "王总", sourceMsgId = oldMsgId,
                createdAt = 1L, updatedAt = 1L,
            ),
        )
        src.memoDao().insertSource(
            com.infoagent.data.db.MemoSourceEntity(memoId = memoId, msgId = oldMsgId),
        )

        val backup = ExportService(src).export()
        val dst = db("remap-dst.db")
        // 先占一个 id，确保导入后的消息 id 与导出时不同，才能真正验证映射
        MessageRepository(dst).ingest(
            IncomingMessage("wechat", "p0", "占位", "占位", "IN", "text", "本地已有消息", 50L),
        )
        ImportService(dst).restore(backup)

        val newMsg = dst.messageDao().messagesSince(0L, 10).first { it.content == "明天带合同" }
        val newMemo = dst.memoDao().list("2026-11-04", "TEMP").first()
        assertTrue("导入后消息 id 应重新分配", newMsg.id != oldMsgId)
        assertEquals("备忘的来源消息必须指向新 id", newMsg.id, newMemo.sourceMsgId)
        assertEquals(
            "memo_source 也必须指向新 id",
            newMsg.id,
            dst.memoDao().sourcesOfMemo(newMemo.id).first().msgId,
        )
    }

    @Test
    fun importLimitCountsUtf8BytesEvenWithUnknownLength() {
        val bytes = "测量".toByteArray()
        assertEquals("测量", ImportService.readBackup(bytes.inputStream(), bytes.size))
        assertTrue(runCatching {
            ImportService.readBackup(bytes.inputStream(), bytes.size - 1)
        }.exceptionOrNull() is ImportService.TooLarge)
    }

    @Test
    fun repeatedImportUsesLocalIdsForMemoSources() = runBlocking {
        val source = db("old-messages.db")
        val local = db("new-messages.db")
        val message = IncomingMessage("wechat", "p1", "小组", "小组", "IN", "text", "交报告", 2000L)
        val oldId = (MessageRepository(source).ingest(message) as IngestResult.Created).id
        val memo = requireNotNull(com.infoagent.data.repo.MemoRepository(source).addFromMessage(oldId))
        val backup = ExportService(source).export()
        MessageRepository(local).ingest(message.copy(content = "无关内容"))
        val localId = (MessageRepository(local).ingest(message) as IngestResult.Created).id
        assertTrue(localId != oldId)
        repeat(2) { ImportService(local).restore(backup) }
        assertEquals(localId, local.memoDao().byId(memo)?.sourceMsgId)
        assertEquals(localId, local.memoDao().sourcesOfMemo(memo).single().msgId)
    }
    @Test
    fun collidingBackupRollsBackWithoutReplacingLocalMemoBriefOrReminder() = runBlocking {
        val date = "2026-11-04"
        for (table in listOf("brief_slice", "memo_item", "reminder")) {
            val source = db("collision-source-$table.db")
            val local = db("collision-local-$table.db")
            val originalMemo = MemoItemEntity(
                id = 7L, kind = "TEMP", text = "本地重要待办", sortOrder = 1,
                cycleDate = date, assignedTime = 5000L, createdAt = 1L, updatedAt = 1L,
            )
            val originalBrief = com.infoagent.data.db.BriefSliceEntity(
                id = 11L, bizDate = date, seq = 1, trigger = "MANUAL",
                fromTs = 0L, toTs = 4000L, payloadJson = """{"local":"本地简报"}""", state = "OK", createdAt = 2L,
            )
            val originalReminder = com.infoagent.data.db.ReminderEntity(
                id = 13L, kind = "MEMO", memoId = originalMemo.id, title = "本地提醒", fireAt = 5000L,
            )
            local.memoDao().insert(originalMemo)
            local.briefSliceDao().insert(originalBrief)
            local.scheduleDao().insertReminder(originalReminder)
            MessageRepository(source).ingest(
                IncomingMessage("wechat", "fixture", "备份", "备份", "IN", "text", "导入过程中临时写入", 2000L),
            )
            when (table) {
                // Same day/sequence conflicts even though numeric primary keys are different.
                "brief_slice" -> source.briefSliceDao().insert(originalBrief.copy(id = 22L, toTs = 2000L))
                "memo_item" -> source.memoDao().insert(originalMemo.copy(text = "备份的另一条待办"))
                "reminder" -> {
                    source.memoDao().insert(originalMemo.copy(id = 8L, text = "备份中暂时插入的待办"))
                    source.scheduleDao().insertReminder(originalReminder.copy(memoId = 8L, title = "备份提醒"))
                }
            }
            val backup = ExportService(source).export()
            repeat(2) {
                val error = runCatching { ImportService(local).restore(backup) }.exceptionOrNull()
                assertTrue("预期 $table 导入冲突，实际 $error", error is ImportService.RestoreConflict)
                assertEquals(table, (error as ImportService.RestoreConflict).table)
                assertEquals(originalMemo, local.memoDao().byId(originalMemo.id))
                assertEquals(originalBrief, local.briefSliceDao().byId(originalBrief.id))
                assertEquals(originalReminder, local.scheduleDao().reminder(originalReminder.id))
                assertEquals(0L, local.messageDao().countAll())
                assertEquals(null, local.memoDao().byId(8L))
            }
        }
    }

    @Test
    fun historicalBriefUsesOnlyRemappedChatEvidenceInNonemptyDatabase() = runBlocking {
        val source = db("brief-source.db")
        val local = db("brief-local.db")
        val repo = MessageRepository(source)
        val msg = IncomingMessage("wechat", "fixture", "实训群", "同学", "IN", "text", "交报告", 2000L)
        val fresh = (repo.ingest(msg) as IngestResult.Created).id
        val repeated = (repo.ingest(msg.copy(content = "记得带尺子")) as IngestResult.Created).id
        val missing = repeated + 1
        val json = JSONObject("""
            {"wechat_points":[{"conv":"实训群","point":"通知","refs":[$fresh,$missing]}],
             "advice":[{"who":"同学","refs":[$repeated]},{"who":"不带来源的旧建议"}],
             "topics":[{"name":"实训","refs":["$repeated",$fresh,$missing]}],
             "recommendations":[{"memory_refs":[$fresh,$missing]}],
             "legacy_metadata":{"refs":[$fresh,$missing]}}
        """.trimIndent())
        source.briefSliceDao().insert(
            com.infoagent.data.db.BriefSliceEntity(
                id = 21L, bizDate = "2026-11-04", seq = 1, trigger = "MORNING",
                fromTs = 0L, toTs = 4000L, payloadJson = json.toString(), newCount = 2,
                state = "OK", createdAt = 1L, coveredMaxId = repeated,
            ),
        )
        val destination = MessageRepository(local)
        destination.ingest(msg.copy(content = "另一条本机消息"))
        destination.ingest(msg.copy(content = "占第二个编号"))
        val localRepeated = (destination.ingest(msg.copy(content = "记得带尺子")) as IngestResult.Created).id
        assertEquals(missing, localRepeated)
        val backup = ExportService(source).export()
        repeat(2) { ImportService(local).restore(backup) }
        val localFresh = local.messageDao().messagesSince(0L, 20).single { it.content == "交报告" }.id
        val stored = JSONObject(requireNotNull(local.briefSliceDao().byId(21L)?.payloadJson))
        fun refs(field: String, key: String = "refs"): List<Long> {
            val values = stored.getJSONArray(field).getJSONObject(0).getJSONArray(key)
            return (0 until values.length()).map { values.getLong(it) }
        }
        assertEquals(listOf(localFresh), refs("wechat_points"))
        assertEquals(listOf(localRepeated), refs("advice"))
        assertEquals(listOf(localRepeated, localFresh), refs("topics"))
        assertEquals(listOf(fresh, missing), refs("recommendations", "memory_refs"))
        assertEquals(json.getJSONObject("legacy_metadata").toString(), stored.getJSONObject("legacy_metadata").toString())
        assertTrue(!stored.getJSONArray("advice").getJSONObject(1).has("refs"))
        val focused = com.infoagent.data.repo.RefFocusBuilder.load(local.messageDao(), refs("wechat_points"))
        assertEquals("交报告", focused.rows.single { it.focused }.msg.content)
    }
    @Test
    fun stagedExportCanBeReadAndRestoredByTheCurrentImporter() = runBlocking {
        val source = db("staged-backup-source.db")
        val receipt = MessageRepository(source).ingest(
            IncomingMessage("qq", "fixture", "fixture", "fixture", "IN", "text", "实训手簿", 123L),
        ) as IngestResult.Created
        val memo = requireNotNull(com.infoagent.data.repo.MemoRepository(source).addFromMessage(receipt.id))
        val staged = BackupExportStage.prepare(context.cacheDir) { ExportService(source).exportTo(it) }
        val delivered = java.io.ByteArrayOutputStream()
        try {
            BackupExportStage.publish(staged, { delivered }, { delivered.toByteArray().inputStream() })
            val dest = db("staged-backup-destination.db")
            val report = ImportService(dest).restore(ImportService.readBackup(delivered.toByteArray().inputStream()))
            assertEquals(1, report.messagesImported)
            assertEquals(1, report.memosImported)
            val restored = dest.memoDao().byId(memo)!!
            assertEquals("实训手簿", dest.messageDao().findById(restored.sourceMsgId!!)!!.content)
            assertEquals(listOf(restored.sourceMsgId), dest.ftsStore.search("实训手簿"))
        } finally {
            staged.delete()
        }
    }
}
