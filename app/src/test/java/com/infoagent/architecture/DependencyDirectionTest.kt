package com.infoagent.architecture

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 依赖方向护栏（结构体检 P0-1 / P0-2）：
 * agent 是领域层，不允许再 import remind（调度/通知）或 island（系统展示实现）。
 * 用源码扫描锁死，避免后续又直接 new NotificationFactory / NotificationChannels。
 */
class DependencyDirectionTest {

    private val agentDir = File("src/main/java/com/infoagent/agent")

    @Test
    fun `agent 不依赖 remind 或 island`() {
        assertTrue("找不到 agent 目录：${agentDir.absolutePath}", agentDir.isDirectory)
        val violations = agentDir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .flatMap { file ->
                file.readLines().withIndex()
                    .filter { (_, line) -> line.contains("com.infoagent.remind") || line.contains("com.infoagent.island") }
                    .map { (index, line) -> "${file.name}:${index + 1} ${line.trim()}" }
            }
            .toList()
        assertTrue(
            "agent 只能依赖接口，不能直接依赖 remind/island：\n" + violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }
}