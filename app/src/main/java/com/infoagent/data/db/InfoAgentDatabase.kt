package com.infoagent.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        WechatMessageEntity::class,
        ReplyDisposition::class,
        ConversationEntity::class,
        WatchRuleEntity::class,
        AttachItemEntity::class,
        MemoItemEntity::class,
        MemoSourceEntity::class,
        MemoArchiveEntity::class,
        RepeatRuleEntity::class,
        ManualWeeklyMemo::class,
        AutoMemoJobEntity::class,
        AutoMemoProgressEntity::class,
        AgentRunEntity::class,
        FollowupChatEntity::class,
        SavedBriefFollowup::class,
        BriefMemoLink::class,
        AiConversationRule::class,
        AgentTraceEntity::class,
        BriefFeedbackEntity::class,
        BudgetCounterEntity::class,
        ProviderConfigEntity::class,
        ModelRouteEntity::class,
        ScheduledRunEntity::class,
        ReminderEntity::class,
        MemoryFactEntity::class,
        MemoryForgetMarkerEntity::class,
        MemoryMemoApproval::class,
        StreakEntity::class,
        RecycleEntity::class,
        MessageArchiveEntity::class,
        AgentLockEntity::class,
        NotificationIdMapEntity::class,
        BriefSliceEntity::class,
        BriefOverflow::class,
        StoredContentGeneration::class,
        EnrichCacheEntity::class,
    ],
    version = DbSchema.VERSION,
    exportSchema = true,
)
abstract class InfoAgentDatabase : RoomDatabase() {

    abstract fun messageDao(): MessageDao
    abstract fun replyDispositionDao(): ReplyDispositionDao
    abstract fun memoDao(): MemoDao
    abstract fun manualWeeklyMemoDao(): ManualWeeklyMemoDao
    abstract fun agentDao(): AgentDao
    abstract fun scheduleDao(): ScheduleDao
    abstract fun memoryDao(): MemoryDao
    abstract fun memoryForgetDao(): MemoryForgetDao
    abstract fun memoryMemoApprovalDao(): MemoryMemoApprovalDao
    abstract fun briefMemoLinkDao(): BriefMemoLinkDao
    abstract fun aiConversationRuleDao(): AiConversationRuleDao
    abstract fun briefSliceDao(): BriefSliceDao
    abstract fun briefFollowupHistoryDao(): BriefFollowupHistoryDao
    abstract fun briefOverflowDao(): BriefOverflowDao

    abstract fun storedContentGenerationDao(): StoredContentGenerationDao

    abstract fun enrichDao(): EnrichDao

    val ftsStore: MessageFtsStore by lazy { MessageFtsStore(this) }

    companion object {
        @Volatile
        private var INSTANCE: InfoAgentDatabase? = null

        /** v1→v2：A7 记忆反馈列（旧库补列，不丢数据，禁止 destructive migration） */
        val MIGRATION_1_2 = object : androidx.room.migration.Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE memory_fact ADD COLUMN feedback_sum INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** v2→v3：新增 brief_slice（时间轴），并把 agent_run 历史回填为已读片段 */
        val MIGRATION_2_3 = object : androidx.room.migration.Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `brief_slice` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `biz_date` TEXT NOT NULL,
                        `seq` INTEGER NOT NULL,
                        `trigger` TEXT NOT NULL,
                        `from_ts` INTEGER NOT NULL,
                        `to_ts` INTEGER NOT NULL,
                        `payload_json` TEXT,
                        `new_count` INTEGER NOT NULL,
                        `tokens_in` INTEGER NOT NULL,
                        `tokens_out` INTEGER NOT NULL,
                        `cost_est` REAL NOT NULL,
                        `state` TEXT NOT NULL,
                        `error` TEXT,
                        `created_at` INTEGER NOT NULL,
                        `read_at` INTEGER
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_brief_slice_biz_date_seq` ON `brief_slice` (`biz_date`, `seq`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_brief_slice_state_to_ts` ON `brief_slice` (`state`, `to_ts`)")

                // 历史回填：按 created_at 升序，每天从 1 开始编号；历史一律已读
                val seqByDay = mutableMapOf<String, Int>()
                db.query(
                    "SELECT biz_date, window, brief_json, tokens_used, cost_est, created_at " +
                        "FROM agent_run WHERE biz_date IS NOT NULL ORDER BY created_at ASC",
                ).use { c ->
                    while (c.moveToNext()) {
                        val bizDate = c.getString(0) ?: continue
                        val window = c.getString(1) ?: "MANUAL"
                        val payload = c.getString(2)
                        val tokens = c.getLong(3)
                        val cost = c.getDouble(4)
                        val createdAt = c.getLong(5)
                        val seq = (seqByDay[bizDate] ?: 0) + 1
                        seqByDay[bizDate] = seq
                        val startOfDay = runCatching {
                            java.time.LocalDate.parse(bizDate)
                                .atStartOfDay(java.time.ZoneId.systemDefault())
                                .toInstant().toEpochMilli()
                        }.getOrDefault(createdAt)
                        db.execSQL(
                            "INSERT INTO brief_slice " +
                                "(biz_date, seq, trigger, from_ts, to_ts, payload_json, new_count, " +
                                "tokens_in, tokens_out, cost_est, state, error, created_at, read_at) " +
                                "VALUES (?, ?, ?, ?, ?, ?, 0, 0, ?, ?, 'OK', NULL, ?, ?)",
                            arrayOf(
                                bizDate,
                                seq,
                                window,
                                startOfDay,
                                createdAt,
                                payload,
                                tokens,
                                cost,
                                createdAt,
                                createdAt,
                            ),
                        )
                    }
                }
            }
        }

        /**
         * v3→v4：片段记录「覆盖到哪条消息 id」。
         *
         * 只加列，老片段 covered_max_id=0，pipeline 遇到 0 会退回按时间窗取数（兼容历史）；
         * 新片段开始按 id 增量，时间戳异常/迟到投递的新消息不会再被水位线永久挡住。
         */
        val MIGRATION_3_4 = object : androidx.room.migration.Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE brief_slice ADD COLUMN covered_max_id INTEGER NOT NULL DEFAULT 0")
            }
        }

        /**
         * v4→v5：外部信息缓存表 + 片段记录「本次参考了什么」。
         *
         * context_json 存本次用到的外部事实（天气/搜索摘要），
         * 一来下次渲染可以直接展示「这条简报参考了哪些实时数据」（透明可核），
         * 二来模型换版本重新解析历史简报时不用重查、也不烧额度。
         */
        val MIGRATION_4_5 = object : androidx.room.migration.Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `enrich_cache` (" +
                        "`cache_key` TEXT NOT NULL, `payload` TEXT NOT NULL, `ts` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`cache_key`))",
                )
                db.execSQL("ALTER TABLE brief_slice ADD COLUMN context_json TEXT NOT NULL DEFAULT ''")
            }
        }

        /**
         * v6：记忆从「覆盖式合并」改成「只增 + 时间有效性」。
         *
         * 加两列：valid_from（何时开始为真）、valid_to（何时失效，null=仍有效）。
         * 老数据没有这两个信息，一律按「created_at 起就有效、至今有效」处理 —— 不做假精确。
         */
        val MIGRATION_5_6 = object : androidx.room.migration.Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE memory_fact ADD COLUMN valid_from INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE memory_fact ADD COLUMN valid_to INTEGER")
                db.execSQL("UPDATE memory_fact SET valid_from = COALESCE(created_at, 0) WHERE valid_from = 0")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_memory_fact_subject_valid_to` " +
                        "ON `memory_fact` (`subject`, `valid_to`)",
                )
            }
        }

        /** v6→v7：清洗历史通知文案——剥掉微信自带的 `[N条]` 前缀，群聊里把 `名字: 内容` 拆回 sender */
        val MIGRATION_6_7 = object : androidx.room.migration.Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                data class Row(val id: Long, val peerName: String, val sender: String, val content: String, val isGroup: Long)

                val rows = mutableListOf<Row>()
                db.query(
                    "SELECT m.id, m.peer_name, m.sender, m.content, IFNULL(c.is_group, 0) " +
                        "FROM wechat_message m LEFT JOIN conversation c ON c.peer_id = m.peer_id",
                ).use { c ->
                    while (c.moveToNext()) {
                        rows += Row(c.getLong(0), c.getString(1).orEmpty(), c.getString(2).orEmpty(), c.getString(3).orEmpty(), c.getLong(4))
                    }
                }
                rows.forEach { r ->
                    val cleaned = com.infoagent.data.util.MessageSanitizer.clean(
                        peerName = r.peerName,
                        sender = r.sender,
                        content = r.content,
                        isGroup = r.isGroup == 1L,
                    )
                    val nextSender = cleaned.sender ?: r.sender
                    if (nextSender != r.sender || cleaned.content != r.content) {
                        db.execSQL(
                            "UPDATE wechat_message SET sender = ?, content = ? WHERE id = ?",
                            arrayOf(nextSender, cleaned.content, r.id),
                        )
                    }
                }
            }
        }

        /**
         * v7→v8：修复「群被当成人」。
         * 群通知带 `[N条]` 时旧版没记下这个证据，会话被标成非群、sender 落成群名。
         * 这里用「同一会话出现过多个不同发送者」作为可靠证据：标回群，并把仍是群名的行拆出人名。
         */
        val MIGRATION_7_8 = object : androidx.room.migration.Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                data class Row(
                    val id: Long,
                    val peerName: String,
                    val sender: String,
                    val content: String,
                    val direction: String,
                    val isGroup: Long,
                )

                val rows = mutableListOf<Row>()
                db.query(
                    "SELECT m.id, m.peer_name, m.sender, m.content, m.direction, IFNULL(c.is_group, 0) " +
                        "FROM wechat_message m LEFT JOIN conversation c ON c.peer_id = m.peer_id",
                ).use { c ->
                    while (c.moveToNext()) {
                        rows += Row(
                            c.getLong(0), c.getString(1).orEmpty(), c.getString(2).orEmpty(),
                            c.getString(3).orEmpty(), c.getString(4).orEmpty(), c.getLong(5),
                        )
                    }
                }
                rows.groupBy { it.peerName }.forEach { (peerName, groupRows) ->
                    val distinctSenders = groupRows
                        .filter { it.direction != "OUT" && it.sender.isNotBlank() && it.sender != peerName }
                        .map { it.sender }
                        .distinct()
                    val isGroup = groupRows.first().isGroup == 1L || distinctSenders.isNotEmpty()
                    if (!isGroup) return@forEach

                    db.execSQL("UPDATE conversation SET is_group = 1 WHERE peer_id = ?", arrayOf(peerName))
                    groupRows.forEach { r ->
                        val cleaned = com.infoagent.data.util.MessageSanitizer.clean(
                            peerName = r.peerName,
                            sender = r.sender,
                            content = r.content,
                            isGroup = true,
                        )
                        val nextSender = cleaned.sender ?: r.sender
                        if (nextSender != r.sender || cleaned.content != r.content) {
                            db.execSQL(
                                "UPDATE wechat_message SET sender = ?, content = ? WHERE id = ?",
                                arrayOf(nextSender, cleaned.content, r.id),
                            )
                        }
                    }
                }
            }
        }

        /**
         * v8→v9：历史数据里 sender 全落成群名、但正文有明显人名前缀的会话（标题表情被系统截断等），
         * 用「正文出现 ≥2 个不同人名前缀」补判成群，并拆出 sender。
         */
        val MIGRATION_8_9 = object : androidx.room.migration.Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                data class Row(val id: Long, val peerName: String, val sender: String, val content: String, val direction: String)

                val rows = mutableListOf<Row>()
                db.query(
                    "SELECT m.id, m.peer_name, m.sender, m.content, m.direction " +
                        "FROM wechat_message m",
                ).use { c ->
                    while (c.moveToNext()) {
                        rows += Row(c.getLong(0), c.getString(1).orEmpty(), c.getString(2).orEmpty(), c.getString(3).orEmpty(), c.getString(4).orEmpty())
                    }
                }
                rows.groupBy { it.peerName }.forEach { (peerName, groupRows) ->
                    val senders = groupRows.filter { it.direction != "OUT" }.map { it.sender }
                    val contents = groupRows.map { it.content }
                    val isGroup = com.infoagent.data.util.MessageSanitizer.looksLikeGroup(peerName, senders, contents)
                    if (!isGroup) return@forEach

                    db.execSQL("UPDATE conversation SET is_group = 1 WHERE peer_id = ?", arrayOf(peerName))
                    groupRows.forEach { r ->
                        val cleaned = com.infoagent.data.util.MessageSanitizer.clean(r.peerName, r.sender, r.content, true)
                        val nextSender = cleaned.sender ?: r.sender
                        if (nextSender != r.sender || cleaned.content != r.content) {
                            db.execSQL(
                                "UPDATE wechat_message SET sender = ?, content = ? WHERE id = ?",
                                arrayOf(nextSender, cleaned.content, r.id),
                            )
                        }
                    }
                }
            }
        }

        /**
         * v9→v10：补「谁在群聊中发了一个表情」这类无冒号行——sender 仍是群名，但正文已指名发送者。
         */
        val MIGRATION_9_10 = object : androidx.room.migration.Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                data class Row(val id: Long, val peerName: String, val sender: String, val content: String)

                val rows = mutableListOf<Row>()
                db.query("SELECT id, peer_name, sender, content FROM wechat_message").use { c ->
                    while (c.moveToNext()) {
                        rows += Row(c.getLong(0), c.getString(1).orEmpty(), c.getString(2).orEmpty(), c.getString(3).orEmpty())
                    }
                }
                val actionPeers = mutableSetOf<String>()
                rows.forEach { r ->
                    val cleaned = com.infoagent.data.util.MessageSanitizer.cleanAction(r.peerName, r.content) ?: return@forEach
                    val nextSender = cleaned.sender ?: r.sender
                    if (nextSender != r.sender || cleaned.content != r.content) {
                        db.execSQL(
                            "UPDATE wechat_message SET sender = ?, content = ? WHERE id = ?",
                            arrayOf(nextSender, cleaned.content, r.id),
                        )
                        actionPeers += r.peerName
                    }
                }
                actionPeers.forEach {
                    db.execSQL("UPDATE conversation SET is_group = 1 WHERE peer_id = ?", arrayOf(it))
                }
            }
        }

        /** v10→v11：群内没有发送者前缀的历史行，sender 从群名改为「群成员」，不再冒充某个人 */
        val MIGRATION_10_11 = object : androidx.room.migration.Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                data class Row(val id: Long, val peerName: String, val sender: String, val content: String)

                val rows = mutableListOf<Row>()
                db.query(
                    "SELECT m.id, m.peer_name, m.sender, m.content FROM wechat_message m " +
                        "JOIN conversation c ON c.peer_id = m.peer_id WHERE c.is_group = 1",
                ).use { c ->
                    while (c.moveToNext()) {
                        rows += Row(c.getLong(0), c.getString(1).orEmpty(), c.getString(2).orEmpty(), c.getString(3).orEmpty())
                    }
                }
                rows.forEach { r ->
                    val cleaned = com.infoagent.data.util.MessageSanitizer.clean(r.peerName, r.sender, r.content, true)
                    val nextSender = cleaned.sender ?: r.sender
                    if (nextSender != r.sender || cleaned.content != r.content) {
                        db.execSQL(
                            "UPDATE wechat_message SET sender = ?, content = ? WHERE id = ?",
                            arrayOf(nextSender, cleaned.content, r.id),
                        )
                    }
                }
            }
        }

        /** v11→v12：反馈挂到具体片段（时间轴用 sliceId；run_id 保留兼容旧数据） */
        val MIGRATION_11_12 = object : androidx.room.migration.Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE brief_feedback ADD COLUMN slice_id INTEGER")
            }
        }

        /** v12→v13：会话置顶（长按菜单「置顶」，列表顶部单独一段） */
        val MIGRATION_12_13 = object : androidx.room.migration.Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE conversation ADD COLUMN pinned INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** v13→v14：一次性恢复所有已结束批次的最大消息编号，不依赖设备的 SQLite JSON 扩展。 */
        val MIGRATION_13_14 = object : androidx.room.migration.Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE auto_memo_progress (id INTEGER NOT NULL PRIMARY KEY, last_message_id INTEGER NOT NULL)",
                )
                var lastId = 0L
                db.query(
                    "SELECT state, result_json FROM auto_memo_job " +
                        "WHERE state IN ('DONE','FAILED') AND result_json IS NOT NULL",
                ).use { rows ->
                    while (rows.moveToNext()) {
                        val payload = try {
                            org.json.JSONObject(rows.getString(1))
                        } catch (_: org.json.JSONException) {
                            continue
                        }
                        if (rows.getString(0) == "DONE" || payload.optBoolean("dead")) {
                            lastId = maxOf(lastId, payload.optLong("maxMsgId", 0L))
                        }
                    }
                }
                db.execSQL("INSERT INTO auto_memo_progress(id, last_message_id) VALUES(1, ?)", arrayOf(lastId))
            }
        }

        /** 统一入口：任何 builder 都必须挂 FTS 建表 Callback（P0-1） */
        val MIGRATION_14_15 = object : androidx.room.migration.Migration(14, 15) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS memory_forget_marker (" +
                        "kind TEXT NOT NULL, local_id INTEGER NOT NULL, PRIMARY KEY(kind,local_id))",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS memory_memo_approval (" +
                        "memo_id INTEGER NOT NULL PRIMARY KEY, generation TEXT NOT NULL, fingerprint TEXT NOT NULL, " +
                        "FOREIGN KEY(memo_id) REFERENCES memo_item(id) ON DELETE CASCADE)",
                )
            }
        }

        /** Only future, deliberately deferred material gets ledger rows. Never infer old coverage. */
        val MIGRATION_15_16 = object : androidx.room.migration.Migration(15, 16) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS brief_overflow (" +
                        "message_id INTEGER NOT NULL PRIMARY KEY, fingerprint TEXT NOT NULL, " +
                        "queued_at INTEGER NOT NULL, state TEXT NOT NULL, offer TEXT, " +
                        "FOREIGN KEY(message_id) REFERENCES wechat_message(id) ON DELETE CASCADE)",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_brief_overflow_state_queued_at_message_id " +
                    "ON brief_overflow(state, queued_at, message_id)")
            }
        }

        /** Local-only backup privacy revision. Do not rewrite content or the clear epoch. */
        // Old scheduled reminders have no tap authority; their next real delivery can issue it.
        val MIGRATION_24_25 = object : androidx.room.migration.Migration(24, 25) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE reminder ADD COLUMN tap_token TEXT")
            }
        }

        val MIGRATION_23_24 = object : androidx.room.migration.Migration(23, 24) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE stored_content_epoch ADD COLUMN backup_revision INTEGER NOT NULL DEFAULT 0")
                BackupPrivacyRevision.install(db)
            }
        }

        val MIGRATION_22_23 = object : androidx.room.migration.Migration(22, 23) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE memo_item ADD COLUMN ai_origin_proof INTEGER NOT NULL DEFAULT 0")
                db.execSQL("UPDATE memo_item SET ai_origin_proof=2 WHERE id IN (SELECT memo_id FROM brief_memo_link)")
                db.execSQL("ALTER TABLE wechat_message ADD COLUMN conversation_token TEXT")
                db.execSQL("ALTER TABLE wechat_message ADD COLUMN reported_message_time INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE ai_conversation_rule ADD COLUMN stable_token TEXT")
            }
        }

        val MIGRATION_21_22 = object : androidx.room.migration.Migration(21, 22) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE ai_conversation_rule (app_source TEXT NOT NULL, peer_id TEXT NOT NULL, " +
                    "local_only INTEGER NOT NULL, after_id INTEGER NOT NULL, after_ts INTEGER NOT NULL, " +
                    "revision INTEGER NOT NULL, PRIMARY KEY(app_source, peer_id))")
                db.execSQL("ALTER TABLE brief_slice ADD COLUMN ai_policy_revision INTEGER")
            }
        }

        /** Earlier drafts held no durable identity. Do not guess links from matching titles. */
        val MIGRATION_20_21 = object : androidx.room.migration.Migration(20, 21) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE brief_memo_link (" +
                    "id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, slice_id INTEGER NOT NULL, " +
                    "revision TEXT NOT NULL, slot INTEGER NOT NULL, memo_id INTEGER NOT NULL, " +
                    "FOREIGN KEY(slice_id) REFERENCES brief_slice(id) ON DELETE CASCADE, " +
                    "FOREIGN KEY(memo_id) REFERENCES memo_item(id) ON DELETE CASCADE)")
                db.execSQL("CREATE UNIQUE INDEX index_brief_memo_link_slice_id_slot ON brief_memo_link(slice_id, slot)")
                db.execSQL("CREATE UNIQUE INDEX index_brief_memo_link_memo_id ON brief_memo_link(memo_id)")
                BriefMemoLink.installRevisionTrigger(db)
            }
        }

        val MIGRATION_19_20 = object : androidx.room.migration.Migration(19, 20) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE stored_content_epoch ADD COLUMN capture_cutoff INTEGER NOT NULL DEFAULT 0")
                // Prior clears did not persist a time. Use the upgrade instant conservatively
                // only for stores known to have been cleared.
                db.execSQL("UPDATE stored_content_epoch SET capture_cutoff = ? WHERE generation > 0",
                    arrayOf(System.currentTimeMillis().coerceAtLeast(1L)))
            }
        }

        val MIGRATION_18_19 = object : androidx.room.migration.Migration(18, 19) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS brief_followup_saved (" +
                    "slice_id INTEGER NOT NULL, turn_id TEXT NOT NULL, revision TEXT NOT NULL, " +
                    "question TEXT NOT NULL, answer TEXT NOT NULL, saved_at INTEGER NOT NULL, " +
                    "PRIMARY KEY(slice_id, turn_id), FOREIGN KEY(slice_id) REFERENCES brief_slice(id) " +
                    "ON UPDATE NO ACTION ON DELETE CASCADE)")
                BriefFollowupHistory.installRevisionTrigger(db)
            }
        }

        val MIGRATION_17_18 = object : androidx.room.migration.Migration(17, 18) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS reply_disposition (" +
                    "message_id INTEGER NOT NULL, dedup_key TEXT NOT NULL, app_source TEXT NOT NULL, " +
                    "status TEXT NOT NULL, operation_token TEXT NOT NULL, resume_at INTEGER, PRIMARY KEY(message_id), " +
                    "FOREIGN KEY(message_id) REFERENCES wechat_message(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
            }
        }

        val MIGRATION_16_17 = object : androidx.room.migration.Migration(16, 17) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE memo_item ADD COLUMN reminder_lead_minutes INTEGER NOT NULL DEFAULT 0")
                db.execSQL("CREATE TABLE IF NOT EXISTS manual_weekly_memo (" +
                    "id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, title TEXT NOT NULL, weekday INTEGER NOT NULL, " +
                    "start_after TEXT NOT NULL, last_emitted TEXT, enabled INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE IF NOT EXISTS stored_content_epoch (id INTEGER NOT NULL PRIMARY KEY, generation INTEGER NOT NULL)")
            }
        }

        /** Shared opening path, including the external FTS initialization callback. */
        fun build(context: Context, name: String): InfoAgentDatabase =
            Room.databaseBuilder(
                context.applicationContext,
                InfoAgentDatabase::class.java,
                name,
            )
                .addMigrations(
                    MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6,
                    MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11,
                    MIGRATION_11_12, MIGRATION_12_13, MIGRATION_13_14, MIGRATION_14_15, MIGRATION_15_16, MIGRATION_16_17, MIGRATION_17_18, MIGRATION_18_19, MIGRATION_19_20, MIGRATION_20_21, MIGRATION_21_22, MIGRATION_22_23, MIGRATION_23_24, MIGRATION_24_25,
                )
                .addCallback(Callback)
                .build()

        fun get(context: Context): InfoAgentDatabase =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: build(context, "info_agent.db").also { INSTANCE = it }
            }

        /**
         * 仅测试用：关闭并清空单例。
         *
         * Robolectric 每个用例都会重建应用上下文和数据库目录，静态单例留着会指向已关闭的连接，
         * 单跑绿、整套跑红（Illegal connection pointer）。用例开始时重置即可。
         */
        @androidx.annotation.VisibleForTesting
        fun resetSingletonForTest() {
            synchronized(this) {
                runCatching { INSTANCE?.close() }
                INSTANCE = null
            }
        }

        private object Callback : RoomDatabase.Callback() {
            override fun onCreate(db: SupportSQLiteDatabase) {
                super.onCreate(db)
                MessageFtsStore.ensureTable(db)
            }

            override fun onOpen(db: SupportSQLiteDatabase) {
                super.onOpen(db)
                BackupPrivacyRevision.install(db)
                BriefMemoLink.installRevisionTrigger(db)
                BriefFollowupHistory.installRevisionTrigger(db)
                // 幂等：仅不存在则建，绝不 DROP（P0-1）
                MessageFtsStore.ensureTable(db)
            }
        }
    }
}





