package com.infoagent.data.db

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
                if (version == 19) {
                    raw.execSQL("INSERT INTO stored_content_epoch(id,generation) VALUES (1,7)")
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
                assertTrue("v$version 迁移后缺 brief_slice", "brief_slice" in tables)
                assertTrue("v$version 迁移后缺 memory_fact", "memory_fact" in tables)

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
                assertEquals(setOf("id", "generation", "capture_cutoff"), columns("stored_content_epoch"))
                db.query("SELECT generation,capture_cutoff FROM stored_content_epoch").use {
                    if (version == 19) {
                        assertTrue(it.moveToFirst())
                        assertEquals(7L, it.getLong(0))
                        assertTrue("older clears acquire a conservative cut-off", it.getLong(1) > 0)
                        assertTrue(!it.moveToNext())
                    } else {
                        assertTrue("an untouched previous database cannot gain an erasure marker", !it.moveToFirst())
                    }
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

    private fun resourceOrNull(path: String): String? =
        javaClass.classLoader?.getResourceAsStream(path)?.bufferedReader()?.use { it.readText() }
}
