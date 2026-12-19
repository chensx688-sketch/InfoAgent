package com.infoagent.data.db

/**
 * 数据库版本的**唯一真源**。
 *
 * 以前版本号只写在 `@Database(version = N)` 里，改迁移时容易出现
 * 「迁移加了一档、导出 schema 没跟上、测试还按旧版本跑」这种错位。
 * 现在版本号只在这里改一处，`@Database` 与迁移链测试都读它：
 * `MigrationChainTest` 会自动遍历 1..VERSION 的每一档，缺快照直接失败。
 */
object DbSchema {
    const val VERSION = 25
}
