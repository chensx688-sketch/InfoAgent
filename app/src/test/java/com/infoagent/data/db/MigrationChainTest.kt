package com.infoagent.data.db

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.infoagent.data.repo.BriefVoteStore
import com.infoagent.data.util.DedupKeys
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

/**
 * 迁移链全档验收：**1 → 当前版本，每一档都要能真的被 Room 打开**。
 *
 * 原来只有「v1 升到最新」和「v5 升到最新」两条路径被覆盖（因为测试资源里只有 1/2/3/5.json），
 * 中间某一档写错（比如 v11→v12 少补一列）只能等用户升级后崩溃才发现。
 * 这里按导出的 schema 逐档造库，让 Room 走完整 onUpgrade + 校验：
 * - 缺任何一档 `schemas/N.json` 直接失败（快照没提交 = 迁移没被验证）；
 * - 任何一档迁移抛异常 / 校验不过，失败信息里直接带版本号。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class MigrationChainTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun `1 到当前版本的导出 schema 一份不少`() {
        for (version in 1..DbSchema.VERSION) {
            val json = resourceOrNull("schemas/$version.json")
            assertTrue(
                "缺少 schemas/$version.json：迁移快照没导出/没提交，Room 的自动迁移校验等于关闭",
                json != null,
            )
            val identity = JSONObject(json!!).getJSONObject("database").optString("identityHash")
            assertTrue("schemas/$version.json 没有 identityHash", identity.isNotBlank())
        }
    }

    @Test
    fun `每一个历史版本都能升到当前版本并被 Room 打开`() {
        for (version in 1 until DbSchema.VERSION) {
            val dbName = "chain-from-$version.db"
            val file = context.getDatabasePath(dbName)
            file.parentFile?.mkdirs()
            if (file.exists()) file.delete()

            val schema = JSONObject(resourceOrNull("schemas/$version.json")!!)
            val raw = android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(file, null)
            try {
                val database = schema.getJSONObject("database")
                val entities = database.getJSONArray("entities")
                for (i in 0 until entities.length()) {
                    val entity = entities.getJSONObject(i)
                    val table = entity.getString("tableName")
                    fun realSql(sql: String) = sql.replace("\${TABLE_NAME}", table)
                    raw.execSQL(realSql(entity.getString("createSql")))
                    val indices = entity.optJSONArray("indices") ?: continue
                    for (j in 0 until indices.length()) {
                        raw.execSQL(realSql(indices.getJSONObject(j).getString("createSql")))
                    }
                }
                raw.execSQL("CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)")
                raw.execSQL(
                    "INSERT OR REPLACE INTO room_master_table (id, identity_hash) VALUES(42, '" +
                        database.optString("identityHash") + "')",
                )
                if (version == 13) {
                    // 超过旧实现的 500 条查询上限，混入未终结的重试和损坏记录。
                    fun job(key: String, state: String, result: String) {
                        raw.execSQL(
                            "INSERT INTO auto_memo_job(batch_hash, state, result_json, created_at, updated_at) " +
                                "VALUES(?, ?, ?, 1, 1)",
                            arrayOf(key, state, result),
                        )
                    }
                    raw.beginTransaction()
                    try {
                        repeat(501) { job("ok-$it", "DONE", """{"maxMsgId":$it}""") }
                        job("dead", "FAILED", """{"dead":true,"maxMsgId":800}""")
                        job("retry", "FAILED", """{"attempts":1,"maxMsgId":900}""")
                        job("later", "DONE", """{"maxMsgId":700}""")
                        job("corrupt", "DONE", "not json")
                        raw.setTransactionSuccessful()
                    } finally {
                        raw.endTransaction()
                    }
                }
                if (version >= 14) {
                    raw.execSQL("INSERT INTO auto_memo_progress (id,last_message_id) VALUES (1,899)")
                    raw.execSQL("INSERT INTO memory_fact (id,category,fact_text,confidence,evidence_count,feedback_sum,valid_from,status,created_at,updated_at) " +
                        "VALUES (7,'PREFERENCE','synthetic v14 retained',100,1,0,1,'ACTIVE',1,1)")
                }
                if (version == 23) {
                    raw.execSQL("INSERT INTO stored_content_epoch(id,generation,capture_cutoff) VALUES (1,11,500)")
                    raw.execSQL(
                        "INSERT INTO wechat_message(id,peer_id,peer_name,sender,direction,msg_type,content,ts,first_ts,last_ts,source,app_source,dedup_key,recalled,archived,flagged,conversation_token,reported_message_time) " +
                            "VALUES(78,'old','old','synthetic','IN','text','retain',1,1,1,'notification','qq','legacy-backup-revision',0,0,0,'stable',1)",
                    )
                }
                if (version == 22) {
                    raw.execSQL("INSERT INTO memo_item(id,kind,text,sort_order,done,cycle_date,origin,created_at,updated_at) " +
                        "VALUES(80,'TEMP','old converted',1,0,'2026-12-16','MANUAL',1,1)," +
                        "(81,'TEMP','unproven legacy',2,0,'2026-12-16','MANUAL',1,1)")
                    raw.execSQL("INSERT INTO brief_slice(id,biz_date,seq,trigger,from_ts,to_ts,payload_json,new_count," +
                        "tokens_in,tokens_out,cost_est,state,created_at,covered_max_id,context_json) " +
                        "VALUES(82,'2026-12-16',1,'MORNING',1,2,'{}',0,0,0,0,'OK',3,0,'')")
                    raw.execSQL("INSERT INTO brief_memo_link(id,slice_id,revision,slot,memo_id) " +
                        "VALUES(83,82,'prior',0,80)")
                }
                if (version == 21) {
                    raw.execSQL("INSERT INTO brief_slice(id,biz_date,seq,trigger,from_ts,to_ts,payload_json,new_count," +
                        "tokens_in,tokens_out,cost_est,state,created_at,covered_max_id,context_json) " +
                        "VALUES(72,'2026-12-16',1,'MORNING',1,2,'{}',0,0,0,0,'OK',3,0,'')")
                }
                if (version == 20) {
                    // A matching old title is NOT a receipt: migration must never infer ownership.
                    raw.execSQL("INSERT INTO memo_item(id,kind,text,sort_order,done,cycle_date,origin,created_at,updated_at) " +
                        "VALUES(8,'TEMP','legacy',1,0,'2026-12-16','MANUAL',1,1)")
                    raw.execSQL("INSERT INTO brief_slice(id,biz_date,seq,trigger,from_ts,to_ts,payload_json,new_count," +
                        "tokens_in,tokens_out,cost_est,state,created_at,covered_max_id,context_json) " +
                        "VALUES(7,'2026-12-16',1,'MORNING',1,2,'{\"recommendations\":[{\"text\":\"legacy\"}]}',0,0,0,0,'OK',3,0,'')")
                }
                if (version == 19) {
                    raw.execSQL("INSERT INTO stored_content_epoch(id,generation) VALUES (1,7)")
                    raw.execSQL(
                        "INSERT INTO brief_slice(id,biz_date,seq,trigger,from_ts,to_ts,payload_json,new_count,tokens_in," +
                            "tokens_out,cost_est,state,created_at,covered_max_id,context_json) " +
                            "VALUES(40,'2026-12-16',1,'MORNING',1,8,?,0,0,0,0,'OK',8,0,'')",
                        arrayOf(v19Payload),
                    )
                    raw.execSQL(
                        "INSERT INTO brief_feedback(id,slice_id,section,item_index,vote,reason,ts) " +
                            "VALUES(41,40,'recommendation',0,1,?,9),(42,40,'recommendation',1,1,NULL,9)",
                        arrayOf("brief-vote-v1:" + DedupKeys.contentHash("4:旧库建议依据")),
                    )
                }
                if (version == 24) {
                    raw.execSQL("INSERT INTO memo_item(id,kind,text,sort_order,done,cycle_date,origin,created_at,updated_at,assigned_time,ai_origin_proof) " +
                        "VALUES(92,'TEMP','kept task',1,0,'2026-12-19','MANUAL',1,1,99,1)")
                    raw.execSQL("INSERT INTO reminder(id,kind,memo_id,title,fire_at,fired,fired_at) " +
                        "VALUES(93,'MEMO_TRACKED',92,'kept task',99,1,100)")
                    raw.execSQL("INSERT INTO wechat_message(id,peer_id,peer_name,sender,direction,msg_type,content,ts,first_ts,last_ts,source,app_source,dedup_key,recalled,archived,flagged) " +
                        "VALUES(94,'old','old','synthetic','IN','text','kept capture',1,1,1,'notification','qq','v24-test',0,0,0)")
                }
                raw.version = version
            } finally {
                raw.close()
            }

            val opened = try {
                InfoAgentDatabase.build(context, dbName)
            } catch (e: Throwable) {
                throw AssertionError("v$version → v${DbSchema.VERSION} 迁移失败：${e.message}", e)
            }
            try {
                val db = opened.openHelper.readableDatabase
                val tables = mutableSetOf<String>()
                db.query("SELECT name FROM sqlite_master WHERE type='table'").use { c ->
                    while (c.moveToNext()) tables.add(c.getString(0))
                }
                if (version == 24) {
                    db.query("SELECT r.tap_token,m.text,r.fired,w.content FROM reminder r JOIN memo_item m ON r.memo_id=m.id " +
                        "JOIN wechat_message w ON w.id=94 WHERE r.id=93").use {
                        assertTrue(it.moveToFirst()); assertTrue(it.isNull(0)); assertEquals("kept task",it.getString(1))
                        assertEquals(1L,it.getLong(2)); assertEquals("kept capture",it.getString(3))
                    }
                }
                assertTrue("v$version 迁移后缺 brief_slice", "brief_slice" in tables)
                assertTrue("v$version 迁移后缺 memory_fact", "memory_fact" in tables)

                db.query("SELECT COUNT(*) FROM ai_conversation_rule").use {
                    assertTrue(it.moveToFirst())
                    assertEquals(0, it.getInt(0))
                }
                if (version == 21) {
                    db.query("SELECT ai_policy_revision FROM brief_slice WHERE id=72").use {
                        assertTrue(it.moveToFirst())
                        assertTrue(it.isNull(0))
                    }
                }
                db.query("SELECT COUNT(*) FROM brief_memo_link").use {
                    assertTrue(it.moveToFirst())
                    assertEquals(if (version == 22) 1 else 0, it.getInt(0))
                }
                if (version == 22) {
                    db.query("SELECT ai_origin_proof FROM memo_item ORDER BY id").use {
                        assertTrue(it.moveToFirst()); assertEquals(2, it.getInt(0))
                        assertTrue(it.moveToNext()); assertEquals(0, it.getInt(0))
                    }
                }
                if (version == 20) {
                    db.query("SELECT text FROM memo_item WHERE id=8").use {
                        assertTrue(it.moveToFirst())
                        assertEquals("legacy", it.getString(0))
                    }
                }
                fun columns(table: String): Set<String> {
                    val cols = mutableSetOf<String>()
                    db.query("PRAGMA table_info($table)").use { c ->
                        while (c.moveToNext()) cols.add(c.getString(1))
                    }
                    return cols
                }
                assertTrue("v$version 迁移后 memory_fact 缺 valid_from", "valid_from" in columns("memory_fact"))
                assertTrue("v$version 迁移后 brief_slice 缺 covered_max_id", "covered_max_id" in columns("brief_slice"))
                // v12 的关键列：👍/👎 挂到具体片段，缺了反馈就永远错位
                assertTrue("v$version 迁移后 brief_feedback 缺 slice_id", "slice_id" in columns("brief_feedback"))
                // v13 的关键列：置顶写在会话表上；缺了这列，「置顶」点了不报错但也不会生效
                assertTrue("v$version 迁移后 conversation 缺 pinned", "pinned" in columns("conversation"))
                assertTrue("reminder_lead_minutes" in columns("memo_item"))
                assertEquals(setOf("id", "title", "weekday", "start_after", "last_emitted", "enabled"),
                    columns("manual_weekly_memo"))
                db.query("SELECT COUNT(*) FROM manual_weekly_memo").use {
                    assertTrue(it.moveToFirst())
                    assertEquals("Legacy data must not create explicit repeat schedules", 0, it.getInt(0))
                }
                assertEquals(setOf("id", "generation", "capture_cutoff", "backup_revision"), columns("stored_content_epoch"))
                db.query("SELECT generation,capture_cutoff,backup_revision FROM stored_content_epoch").use {
                    if (version == 19) {
                        assertTrue(it.moveToFirst())
                        assertEquals(7L, it.getLong(0))
                        assertTrue("older clears acquire a conservative cut-off", it.getLong(1) > 0)
                        assertEquals(0L, it.getLong(2))
                        assertTrue(!it.moveToNext())
                    } else if (version == 23) {
                        assertTrue(it.moveToFirst())
                        assertEquals(11L, it.getLong(0))
                        assertEquals(500L, it.getLong(1))
                        assertEquals(0L, it.getLong(2))
                    } else {
                        assertTrue("an untouched previous database cannot gain an erasure marker", !it.moveToFirst())
                    }
                }
                if (version == 23) {
                    db.query("SELECT content,recalled,conversation_token,reported_message_time FROM wechat_message WHERE id=78").use {
                        assertTrue(it.moveToFirst())
                        assertEquals("retain", it.getString(0))
                        assertEquals(0L, it.getLong(1))
                        assertEquals("stable", it.getString(2))
                        assertEquals(1L, it.getLong(3))
                    }
                    fun assertRevision(expected: Long) {
                        db.query("SELECT generation,capture_cutoff,backup_revision FROM stored_content_epoch WHERE id=1").use {
                            assertTrue(it.moveToFirst())
                            assertEquals(11L, it.getLong(0))
                            assertEquals(500L, it.getLong(1))
                            assertEquals(expected, it.getLong(2))
                        }
                    }
                    db.execSQL("UPDATE wechat_message SET recalled=1 WHERE id=78")
                    assertRevision(1L)
                    db.execSQL("DELETE FROM wechat_message WHERE id=78")
                    assertRevision(2L)
                    db.query("PRAGMA foreign_key_check").use { assertTrue(!it.moveToFirst()) }
                }
                assertEquals(setOf("kind", "local_id"), columns("memory_forget_marker"))
                db.query("SELECT COUNT(*) FROM memory_forget_marker").use {
                    assertTrue(it.moveToFirst())
                    assertEquals(0, it.getInt(0))
                }
                assertEquals(setOf("memo_id", "generation", "fingerprint"), columns("memory_memo_approval"))
                db.query("SELECT COUNT(*) FROM memory_memo_approval").use {
                    assertTrue(it.moveToFirst())
                    assertEquals(0, it.getInt(0))
                }
                db.query("PRAGMA foreign_key_list(memory_memo_approval)").use {
                    assertTrue(it.moveToFirst())
                    assertEquals("memo_item", it.getString(it.getColumnIndexOrThrow("table")))
                    assertEquals("CASCADE", it.getString(it.getColumnIndexOrThrow("on_delete")))
                }
                if (version == 19) runBlocking {
                    val dao = opened.agentDao()
                    val knownTextButUnknownRevision = dao.recommendationVotesAt(40, 0).single()
                    val unknown = dao.recommendationVotesAt(40, 1).single()
                    val otherReceipts = requireNotNull(BriefVoteStore.receipts(opened, 40, v19Payload, 8))
                    assertTrue(BriefVoteStore.blocked(otherReceipts[0]))
                    assertNull(BriefVoteStore.choice(otherReceipts[0]))
                    assertTrue(BriefVoteStore.blocked(otherReceipts[1]))
                    assertNull(otherReceipts[2])
                    assertTrue(BriefVoteStore.blocked(
                        BriefVoteStore.record(opened, 40, v19Payload, 8, 0, false, "2026-12-16"),
                    ))
                    assertEquals(knownTextButUnknownRevision, dao.recommendationVotesAt(40, 0).single())
                    assertTrue(BriefVoteStore.blocked(
                        BriefVoteStore.record(opened, 40, v19Payload, 8, 1, false, "2026-12-16"),
                    ))
                    assertEquals(unknown, dao.recommendationVotesAt(40, 1).single())
                }
                if (version >= 14) {
                    db.query("SELECT fact_text FROM memory_fact WHERE id=7").use {
                        assertTrue(it.moveToFirst())
                        assertEquals("synthetic v14 retained", it.getString(0))
                    }
                }
                assertEquals(
                    setOf("message_id", "fingerprint", "queued_at", "state", "offer"),
                    columns("brief_overflow"),
                )
                db.query("SELECT COUNT(*) FROM brief_overflow").use {
                    assertTrue(it.moveToFirst())
                    assertEquals("历史水位不能作为暂存来源", 0, it.getInt(0))
                }
                db.query("SELECT last_message_id FROM auto_memo_progress WHERE id = 1").use { progress ->
                    assertTrue("v$version 迁移后缺自动整理进度", progress.moveToFirst())
                    assertEquals(when { version == 13 -> 800L; version >= 14 -> 899L; else -> 0L }, progress.getLong(0))
                }
            } finally {
                opened.close()
                file.delete()
            }
        }
    }

    private val v19Payload = """{"window":"MORNING","wechat_points":[],
        "memo_status":{"done":0},"plan":{"timeline":[]},"recommendations":[
        {"text":"旧库建议","reason":"依据"},{"text":"不明旧票"}]}"""

    private fun resourceOrNull(path: String): String? =
        javaClass.classLoader?.getResourceAsStream(path)?.bufferedReader()?.use { it.readText() }
}
