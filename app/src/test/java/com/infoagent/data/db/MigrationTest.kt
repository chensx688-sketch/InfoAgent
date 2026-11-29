package com.infoagent.data.db

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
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
 * R2/D2：v1→v2 迁移测试。
 * 1) SQL 级：手工建 v1 的 memory_fact → 执行 MIGRATION_1_2 → 断言列与默认值。
 * 2) Room 级：用导出的 schema(1.json) 建库 + v2 identityHash，让 Room 真正打开并校验。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class MigrationTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext<Context>()
    private var helper: SupportSQLiteOpenHelper? = null

    @After
    fun tearDown() {
        helper?.close()
        context.getDatabasePath("migration-test.db").delete()
        context.getDatabasePath("migration-room.db").delete()
    }

    private val v1Schema = """
        CREATE TABLE memory_fact (
            id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
            category TEXT NOT NULL,
            subject TEXT,
            fact_text TEXT,
            confidence INTEGER NOT NULL,
            evidence_count INTEGER NOT NULL,
            last_seen INTEGER,
            source_refs TEXT,
            period_hint TEXT,
            status TEXT NOT NULL,
            created_at INTEGER NOT NULL,
            updated_at INTEGER NOT NULL
        )
    """.trimIndent()

    @Test
    fun `v1 到 v2 补出 feedback_sum 列且默认 0`() {
        val file = context.getDatabasePath("migration-test.db")
        file.parentFile?.mkdirs()
        if (file.exists()) file.delete()

        val config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name("migration-test.db")
            .callback(object : SupportSQLiteOpenHelper.Callback(1) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL(v1Schema)
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()
        val openHelper = FrameworkSQLiteOpenHelperFactory().create(config).also { helper = it }
        val db = openHelper.writableDatabase

        db.execSQL(
            "INSERT INTO memory_fact(category, confidence, evidence_count, status, created_at, updated_at) " +
                "VALUES('HABIT', 50, 1, 'ACTIVE', 1, 1)",
        )

        InfoAgentDatabase.MIGRATION_1_2.migrate(db)

        val columns = mutableListOf<String>()
        db.query("PRAGMA table_info(memory_fact)").use { cursor ->
            while (cursor.moveToNext()) columns += cursor.getString(cursor.getColumnIndexOrThrow("name"))
        }
        assertTrue("迁移后应存在 feedback_sum 列", "feedback_sum" in columns)

        db.query("SELECT feedback_sum FROM memory_fact").use { cursor ->
            assertTrue("旧行应被补上默认值 0", cursor.moveToFirst())
            assertTrue("默认值应为 0", cursor.getLong(0) == 0L)
        }
    }

    @Test
    fun `Room 真实打开 v1 库并走迁移校验`() = runBlocking {
        val file = context.getDatabasePath("migration-room.db")
        file.parentFile?.mkdirs()
        if (file.exists()) file.delete()

        val schema1 = org.json.JSONObject(readResource("schemas/1.json"))
        val schema2 = org.json.JSONObject(readResource("schemas/2.json"))
        val raw = android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(file, null)
        val entities = schema1.getJSONObject("database").getJSONArray("entities")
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
        val identity = schema2.getJSONObject("database").getString("identityHash")
        // v6→v7 迁移用例：模拟旧版本入库的脏文案（微信自带的 [N条] 前缀 + 群名当 sender）
        raw.execSQL("INSERT INTO conversation(peer_id,name,is_group,last_ts,priority,muted) VALUES('群A','群A',1,1000,0,0)")
        raw.execSQL(
            "INSERT INTO wechat_message(peer_id,peer_name,sender,direction,msg_type,content,ts,first_ts,last_ts," +
                "source,app_source,dedup_key,recalled,archived,flagged) " +
                "VALUES('群A','群A','群A','IN','text','[273条]淑芬姐: [动画表情]',1000,1000,1000,'wechat','wechat','mig-d1',0,0,0)",
        )
        raw.execSQL("INSERT INTO conversation(peer_id,name,is_group,last_ts,priority,muted) VALUES('误判群','误判群',0,2000,0,0)")
        raw.execSQL(
            "INSERT INTO wechat_message(peer_id,peer_name,sender,direction,msg_type,content,ts,first_ts,last_ts," +
                "source,app_source,dedup_key,recalled,archived,flagged) " +
                "VALUES('误判群','误判群','钅','IN','text','在吗',2000,2000,2000,'wechat','wechat','mig-d2',0,0,0)",
        )
        raw.execSQL(
            "INSERT INTO wechat_message(peer_id,peer_name,sender,direction,msg_type,content,ts,first_ts,last_ts," +
                "source,app_source,dedup_key,recalled,archived,flagged) " +
                "VALUES('误判群','误判群','误判群','IN','text','钅: 在吗',2010,2010,2010,'wechat','wechat','mig-d3',0,0,0)",
        )
        raw.execSQL("INSERT INTO conversation(peer_id,name,is_group,last_ts,priority,muted) VALUES('表情群','表情群',0,3000,0,0)")
        raw.execSQL(
            "INSERT INTO wechat_message(peer_id,peer_name,sender,direction,msg_type,content,ts,first_ts,last_ts," +
                "source,app_source,dedup_key,recalled,archived,flagged) " +
                "VALUES('表情群','表情群','表情群','IN','text','彬: 格调好',3000,3000,3000,'wechat','wechat','mig-d4',0,0,0)",
        )
        raw.execSQL(
            "INSERT INTO wechat_message(peer_id,peer_name,sender,direction,msg_type,content,ts,first_ts,last_ts," +
                "source,app_source,dedup_key,recalled,archived,flagged) " +
                "VALUES('表情群','表情群','表情群','IN','text','陈英钿: 下星期5一节课',3010,3010,3010,'wechat','wechat','mig-d5',0,0,0)",
        )
        raw.execSQL(
            "INSERT INTO wechat_message(peer_id,peer_name,sender,direction,msg_type,content,ts,first_ts,last_ts," +
                "source,app_source,dedup_key,recalled,archived,flagged) " +
                "VALUES('表情群','表情群','表情群','IN','text','钅: 在吗',3020,3020,3020,'wechat','wechat','mig-d6',0,0,0)",
        )
        raw.execSQL(
            "INSERT INTO wechat_message(peer_id,peer_name,sender,direction,msg_type,content,ts,first_ts,last_ts," +
                "source,app_source,dedup_key,recalled,archived,flagged) " +
                "VALUES('表情群','表情群','表情群','IN','text','钅在群聊中发了一个表情',3030,3030,3030,'wechat','wechat','mig-d7',0,0,0)",
        )
        raw.execSQL(
            "INSERT INTO wechat_message(peer_id,peer_name,sender,direction,msg_type,content,ts,first_ts,last_ts," +
                "source,app_source,dedup_key,recalled,archived,flagged) " +
                "VALUES('群A','群A','群A','IN','text','存步名刀定',1010,1010,1010,'wechat','wechat','mig-d8',0,0,0)",
        )
        raw.execSQL("CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)")
        raw.execSQL("INSERT OR REPLACE INTO room_master_table (id, identity_hash) VALUES(42, '$identity')")
        raw.version = 1
        raw.close()

        // InfoAgentDatabase.build：应执行 MIGRATION_1_2 并通过 Room 的 schema 校验
        val opened = InfoAgentDatabase.build(context, "migration-room.db")
        try {
            val columns = mutableListOf<String>()
            opened.openHelper.readableDatabase.query("PRAGMA table_info(memory_fact)").use { cursor ->
                while (cursor.moveToNext()) columns += cursor.getString(cursor.getColumnIndexOrThrow("name"))
            }
            assertTrue("Room 迁移后应有 feedback_sum", "feedback_sum" in columns)
            // v2→v3：时间轴表必须存在且可读写
            val sliceTables = mutableListOf<String>()
            opened.openHelper.readableDatabase
                .query("SELECT name FROM sqlite_master WHERE type='table' AND name='brief_slice'")
                .use { c -> while (c.moveToNext()) sliceTables += c.getString(0) }
            assertTrue("Room 迁移后应有 brief_slice", "brief_slice" in sliceTables)
            val sliceId = opened.briefSliceDao().insert(
                BriefSliceEntity(
                    bizDate = "2026-11-04",
                    seq = 1,
                    trigger = "MANUAL",
                    fromTs = 1L,
                    toTs = 2L,
                    state = "OK",
                    createdAt = 2L,
                ),
            )
            assertTrue(sliceId > 0)
            assertEquals(1, opened.briefSliceDao().listByDay("2026-11-04").size)
            // v11→v12：反馈表要有 slice_id，且能写入
            val feedbackColumns = mutableListOf<String>()
            opened.openHelper.readableDatabase.query("PRAGMA table_info(brief_feedback)").use { c ->
                while (c.moveToNext()) feedbackColumns += c.getString(c.getColumnIndexOrThrow("name"))
            }
            assertTrue("brief_feedback 应有 slice_id", "slice_id" in feedbackColumns)
            opened.agentDao().insertBriefFeedback(
                com.infoagent.data.db.BriefFeedbackEntity(
                    sliceId = sliceId,
                    section = "recommendation",
                    itemIndex = 0,
                    vote = 1,
                    ts = 1L,
                ),
            )
            opened.openHelper.readableDatabase.query(
                "SELECT slice_id FROM brief_feedback ORDER BY id DESC LIMIT 1",
            ).use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(sliceId, c.getLong(0))
            }

            opened.memoryDao().insertFact(
                MemoryFactEntity(
                    category = "HABIT",
                    factText = "迁移后可写",
                    confidence = 50,
                    evidenceCount = 1,
                    status = "ACTIVE",
                    createdAt = 1L,
                    updatedAt = 1L,
                ),
            )
            assertTrue(opened.memoryDao().topActiveFacts(5).any { it.factText == "迁移后可写" })

            // v6→v7：旧数据里的 [273条] 前缀与“群名当发送者”必须被清洗
            opened.openHelper.readableDatabase.query(
                "SELECT sender, content FROM wechat_message WHERE dedup_key = 'mig-d1'",
            ).use { c ->
                assertTrue("迁移后应还能查到那条消息", c.moveToFirst())
                assertEquals("淑芬姐", c.getString(0))
                assertEquals("[动画表情]", c.getString(1))
            }

            // v7→v8：被误标成单聊的群（sender 落成群名）应改回群，并把人名拆出来
            opened.openHelper.readableDatabase.query(
                "SELECT is_group FROM conversation WHERE peer_id = '误判群'",
            ).use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("应被修正为群聊", 1, c.getInt(0))
            }
            opened.openHelper.readableDatabase.query(
                "SELECT sender, content FROM wechat_message WHERE dedup_key = 'mig-d3'",
            ).use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("钅", c.getString(0))
                assertEquals("在吗", c.getString(1))
            }

            // v8→v9：sender 全是群名、但正文有多个人名前缀的会话，也要补判成群
            opened.openHelper.readableDatabase.query(
                "SELECT is_group FROM conversation WHERE peer_id = '表情群'",
            ).use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(1, c.getInt(0))
            }
            opened.openHelper.readableDatabase.query(
                "SELECT sender, content FROM wechat_message WHERE dedup_key = 'mig-d5'",
            ).use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("陈英钿", c.getString(0))
                assertEquals("下星期5一节课", c.getString(1))
            }

            // v9→v10：「谁在群聊中发了什么」这类无冒号行，sender 也要改成人名
            opened.openHelper.readableDatabase.query(
                "SELECT sender, content FROM wechat_message WHERE dedup_key = 'mig-d7'",
            ).use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("钅", c.getString(0))
                assertEquals("[表情]", c.getString(1))
            }

            // v10→v11：群内无发送者前缀的行，sender 改「群成员」而不是群名
            opened.openHelper.readableDatabase.query(
                "SELECT sender, content FROM wechat_message WHERE dedup_key = 'mig-d8'",
            ).use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("群成员", c.getString(0))
                assertEquals("存步名刀定", c.getString(1))
            }
        } finally {
            opened.close()
            file.delete()
        }
    }

    @Test
    fun `v5 到 v6 老记忆按 created_at 补 valid_from 且仍然有效`() = runBlocking {
        val file = context.getDatabasePath("migration-v5.db")
        file.parentFile?.mkdirs()
        if (file.exists()) file.delete()

        val schema5 = org.json.JSONObject(readResource("schemas/5.json"))
        val raw = android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(file, null)
        val entities = schema5.getJSONObject("database").getJSONArray("entities")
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
        // 一条 v5 时代的老记忆：只知道自己是什么时候写进来的，不知道有效期
        raw.execSQL(
            "INSERT INTO memory_fact (category, subject, fact_text, confidence, evidence_count, " +
                "feedback_sum, last_seen, source_refs, period_hint, status, created_at, updated_at) " +
                "VALUES ('HABIT', '健身', '每周健身两次', 50, 1, 0, 1700000000000, '', NULL, 'ACTIVE', 1700000000000, 1700000000000)",
        )
        val identity = schema5.getJSONObject("database").getString("identityHash")
        raw.execSQL("INSERT INTO conversation(peer_id,name,is_group,last_ts,priority,muted) VALUES('误判群','误判群',0,2000,0,0)")
        raw.execSQL(
            "INSERT INTO wechat_message(peer_id,peer_name,sender,direction,msg_type,content,ts,first_ts,last_ts," +
                "source,app_source,dedup_key,recalled,archived,flagged) " +
                "VALUES('误判群','误判群','钅','IN','text','在吗',2000,2000,2000,'wechat','wechat','mig-d2',0,0,0)",
        )
        raw.execSQL(
            "INSERT INTO wechat_message(peer_id,peer_name,sender,direction,msg_type,content,ts,first_ts,last_ts," +
                "source,app_source,dedup_key,recalled,archived,flagged) " +
                "VALUES('误判群','误判群','误判群','IN','text','钅: 在吗',2010,2010,2010,'wechat','wechat','mig-d3',0,0,0)",
        )
        raw.execSQL("INSERT INTO conversation(peer_id,name,is_group,last_ts,priority,muted) VALUES('表情群','表情群',0,3000,0,0)")
        raw.execSQL(
            "INSERT INTO wechat_message(peer_id,peer_name,sender,direction,msg_type,content,ts,first_ts,last_ts," +
                "source,app_source,dedup_key,recalled,archived,flagged) " +
                "VALUES('表情群','表情群','表情群','IN','text','彬: 格调好',3000,3000,3000,'wechat','wechat','mig-d4',0,0,0)",
        )
        raw.execSQL(
            "INSERT INTO wechat_message(peer_id,peer_name,sender,direction,msg_type,content,ts,first_ts,last_ts," +
                "source,app_source,dedup_key,recalled,archived,flagged) " +
                "VALUES('表情群','表情群','表情群','IN','text','陈英钿: 下星期5一节课',3010,3010,3010,'wechat','wechat','mig-d5',0,0,0)",
        )
        raw.execSQL(
            "INSERT INTO wechat_message(peer_id,peer_name,sender,direction,msg_type,content,ts,first_ts,last_ts," +
                "source,app_source,dedup_key,recalled,archived,flagged) " +
                "VALUES('表情群','表情群','表情群','IN','text','钅: 在吗',3020,3020,3020,'wechat','wechat','mig-d6',0,0,0)",
        )
        raw.execSQL(
            "INSERT INTO wechat_message(peer_id,peer_name,sender,direction,msg_type,content,ts,first_ts,last_ts," +
                "source,app_source,dedup_key,recalled,archived,flagged) " +
                "VALUES('表情群','表情群','表情群','IN','text','钅在群聊中发了一个表情',3030,3030,3030,'wechat','wechat','mig-d7',0,0,0)",
        )
        raw.execSQL(
            "INSERT INTO wechat_message(peer_id,peer_name,sender,direction,msg_type,content,ts,first_ts,last_ts," +
                "source,app_source,dedup_key,recalled,archived,flagged) " +
                "VALUES('群A','群A','群A','IN','text','存步名刀定',1010,1010,1010,'wechat','wechat','mig-d8',0,0,0)",
        )
        raw.execSQL("CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)")
        raw.execSQL("INSERT OR REPLACE INTO room_master_table (id, identity_hash) VALUES(42, '$identity')")
        raw.version = 5
        raw.close()

        val opened = InfoAgentDatabase.build(context, "migration-v5.db")
        try {
            val columns = mutableListOf<String>()
            opened.openHelper.readableDatabase.query("PRAGMA table_info(memory_fact)").use { cursor ->
                while (cursor.moveToNext()) columns += cursor.getString(cursor.getColumnIndexOrThrow("name"))
            }
            assertTrue("v6 应补出 valid_from", "valid_from" in columns)
            assertTrue("v6 应补出 valid_to", "valid_to" in columns)

            val fact = opened.memoryDao().allFacts().first()
            assertEquals("valid_from 应按 created_at 回填", 1_700_000_000_000L, fact.validFrom)
            assertTrue("老记忆默认仍然有效", fact.validTo == null)
            assertEquals("迁移后仍进注入列表", 1, opened.memoryDao().topActiveFacts(5).size)
        } finally {
            opened.close()
            file.delete()
        }
    }

    private fun readResource(path: String): String =
        javaClass.classLoader!!.getResourceAsStream(path)!!.bufferedReader().use { it.readText() }
}



