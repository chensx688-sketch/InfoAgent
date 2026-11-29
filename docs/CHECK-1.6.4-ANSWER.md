# 1.6.4 检查单核对结果（在**真实仓库**上验证）

> 仓库：`github.com/chensx688-sketch/InfoAgent`（默认分支 `d62ea00`，`versionCode = 42` / `versionName = 1.6.4` / Room **v12**）
> 构建：Gradle 8.9 + AGP 8.6.1 + **JDK 21**（Android Studio 自带 JBR 是 JDK 25，AGP 8.6 不认：
> `Settings → Build Tools → Gradle → Gradle JDK` 选 `E:\AndroidDev\tools\jdk21\jdk-21.0.13+9`）
> 结果：`assembleDebug` 通过（`app-debug.apk` 19.3MB），`testDebugUnitTest` **247 项全绿**

---

## 0. 上一轮的前提更正

之前拿到的是 `InfoAgent-main.zip`（v1.6.1 / DB v11），据此得出的三条结论里，**②③ 的表述需要更正**——
在真实 1.6.4 仓库里：`ui/design` 已存在、`app/schemas` 有 **1~12 共 12 份**、`brief_feedback` 已有 `slice_id`。
真正的问题不是「没有」，而是下面三条各自差一口气。

---

## 1. 三条确认项的真实答案

### ① 提醒渠道没有被误降，但**简报降级在已装设备上根本没生效**

代码事实（`remind/NotificationChannels.kt`）：
- `KEY_TIME = "key_time_reminder"`，`IMPORTANCE_HIGH`，`NotificationFactory.buildReminder` 用 `PRIORITY_HIGH + CATEGORY_REMINDER`；
- `ReminderScheduler` 用 `setExactAndAllowWhileIdle(RTC_WAKEUP, …)`，无权限才退化 `setAndAllowWhileIdle`，再不行落 WorkManager。
- **提醒这条链路没有降级，早上提醒仍会弹横幅**。

真正的问题在简报：1.6.3 把 `briefing_push` 的 `IMPORTANCE_HIGH` 改成 `DEFAULT`，但 **id 没变**。
Android 的渠道 `importance` 一旦创建就不可修改，`createNotificationChannel` 对已存在 id 只更新名称/描述；
连「删掉再建同 id」也会继承旧配置。结果是：
- 新装用户：DEFAULT，横幅不弹（符合预期）；
- **老用户升级：仍是 HIGH，横幅照弹** —— 1.6.3 想解决的「澎湃弹窗」在这一半用户身上没有解决。

本批改动：新渠道 `briefing_push_v2`（DEFAULT），`ensure()` 里主动 `deleteNotificationChannel("briefing_push")`。
`NotificationFactory.buildBriefing` 自动跟到新 id，优先级本来就已是 `PRIORITY_DEFAULT`。
守门测试 `NotificationChannelTest`：简报 DEFAULT / 提醒 HIGH / 两者不同渠道 / 老渠道被清理 / 提醒仍走 `allowWhileIdle` 的精确闹钟。

### ② 切 Tab 丢状态：**确实还没修**（`BackHandler` 只覆盖了消息页内部的返回）

事实：全仓 `SaveableStateHolder` 命中 **0**；`BackHandler` 只有在 `MessagesScreen.kt:221` 一处（会话详情/搜索），
而 `InfoAgentAppUi` 的 `AnimatedContent { when(page) {...} }` 切走即销毁子树。所以：
- 从「备忘」切到「Agent」再切回来，滚动位置、时间轴展开项、搜索内容全归零；
- 在「备忘/Agent/设置」页按返回，直接退出 App（而不是回消息页）。

本批改动（`MainActivity.kt`）：
- `rememberSaveableStateHolder()` + `SaveableStateProvider(page)` 包住页面内容 → 子树 saveable 状态随切页保存/恢复；
- 返回键三层（后注册者优先）：抽屉开着 → 关抽屉；非消息页 → 回消息页；首页 → 退出；
- 页面内交互态改 `rememberSaveable`：时间轴 `expandedId`/`autoExpanded(date)`、会话列表 `selectedPeer`/`searchOpen`/`query`、备忘「已完成/已过期」折叠。

> 这一批是 `SaveableStateHolder` 方案，不是 NavHost。NavHost 迁移（P3）仍建议单独一次提交，见 §4。

### ③ schemas 主目录 1~12 是齐的，缺的是**测试压根读不到**，且没有 CI 守护

事实：
- `app/schemas/com.infoagent.data.db.InfoAgentDatabase/` 有 `1.json … 12.json`（12 份，全）；
- 但 `app/src/test/resources/schemas/` 只有 **1、2、3、5** —— 你看到「只有 1、2、3」大概率是这个目录；
- 所以 `MigrationTest` 只覆盖了 `1→…` 和 `5→…` 两条长链，**4、6~12 单独起库一次都没测过**；
- CI 也没有任何「schema 与代码一致」的检查。

本批改动：
1. `DbSchema.VERSION = 12` 作为版本号单一真源，`@Database(version = DbSchema.VERSION)`；
2. Gradle 构建期把导出的全部 schema 同步为单测资源（`syncTestSchemas` + `sourceSets.test.resources`），新增迁移零手工；
3. `MigrationChainTest`：① 1..12 每份快照必须存在；② 对每一档造库 → Room 走完整 onUpgrade → 校验最终结构（`brief_slice` / `memory_fact.valid_from` / `brief_feedback.slice_id`）；
4. CI 增加 `Schemas committed` 步骤：构建后 `git status app/schemas` 不为空即失败。

---

## 2. 本批已实现（真实仓库上）

| 项 | 改动 | 文件 |
|---|---|---|
| ① 渠道 | 简报换 v2 id + 老渠道清理；提醒链路不动 | `remind/NotificationChannels.kt` |
| ① 守门 | 渠道级别/清理/精确闹钟断言 | `test/.../remind/NotificationChannelTest.kt`（新增） |
| ② 状态 | `SaveableStateHolder` + 三层返回 + 各处 `rememberSaveable` | `MainActivity.kt`、`TimelineTab.kt`、`MessagesScreen.kt`、`MemosScreen.kt` |
| ② 动效 | `Motion.pageSwitch/pageSwitchOffset/check/expand`，切页统一 220ms | `ui/design/Motion.kt` |
| ③ 迁移 | 版本单一真源 + 全档迁移测试 + schema 同步 + CI 守护 | `data/db/DbSchema.kt`(新增)、`InfoAgentDatabase.kt`、`app/build.gradle.kts`、`.github/workflows/ci.yml`、`test/.../MigrationChainTest.kt`(新增) |
| P1 时间轴 | 竖线+节点；折叠只留「时间/一句话/箭头」；区间·tokens·触发方式下沉；底部固定「现在补一份」悬浮条；生成中骨架屏；摘要规则 `TimelineSummary`（后台线程算，首帧先显示兜底文案） | `ui/agent/TimelineTab.kt`（重写）、`ui/agent/TimelineSummary.kt`(新增)、`AgentViewModel.sliceSummary` |
| P4 备忘 | 三个分区「已完成」默认折叠；勾选框 24dp | `ui/memos/MemosScreen.kt` |
| P2 消息页 | 三段式会话行（名字+群标+时间 / 最后一条 / 今日要点）；今天·昨天·更早粘性分组；最后一条按 `MAX(id)` 取；非文本占位符、群聊带发送者、自发标「我：」；采集正常收成一行绿点 | `ui/messages/ConversationGrouping.kt`(新增)、`MessagesScreen.kt`、`MessagesViewModel.kt`、`data/db/MessageDao.kt` |
| P2 守门 | 分组按自然日 + 空桶不出现 + 预览占位符/前缀；`MAX(id)` 取最后一条 | `ConversationGroupingTest`(5 例)、`LastMessageQueryTest`(2 例) |
| P4 引导 | 4 步 → 3 步（欢迎+权限合一屏） | `ui/onboarding/OnboardingScreen.kt` |
| 测试基建 | `InfoAgentDatabase.resetSingletonForTest()`：修「单跑绿、整套跑红」的静态单例跨用例失效 | `data/db/InfoAgentDatabase.kt` |

---

## 3. 验收对照

| 验收项 | 状态 |
|---|---|
| 切 Tab 再回来，滚动位置与展开状态不丢 | 已实现（SaveableStateHolder + rememberSaveable）｜**待真机手测** |
| 会话详情按返回回到列表 | 1.6.4 已有；本批补了「非消息页返回回消息页」「抽屉返回先关抽屉」 |
| 时间轴首屏一眼看出「最新一条说了什么」 | 已实现（折叠三要素 + 摘要优先级） |
| 锁屏提醒仍弹横幅 | 渠道 HIGH + 精确闹钟（Robolectric 断言通过）｜锁屏需真机验一次 |
| 简报不再弹横幅（含老用户升级） | 已实现（换 id 才是关键）｜真机验：升级安装后看渠道设置里是否只剩「简报推送」一条 |
| `testDebugUnitTest` 全绿 | **254 / 254** |
| 迁移覆盖 1→12 全链 | `MigrationChainTest` 逐档通过 |

真机自测：
1. 覆盖安装旧版（有 `briefing_push` 的）→ 系统设置里应只剩一条「简报推送」；等一次自动简报，确认不弹横幅；
2. 排一条 1 分钟后的提醒，锁屏等：应弹横幅；
3. 消息页滚动 → 切备忘 → 切回：位置不变；在备忘页按返回：回到消息页而不是退出。

---

## 4. 还没做 / 下一批

1. ~~P2 消息页~~：本批已完成（见 §2）。剩下的可选项：会话置顶、未读角标。
2. **P3 NavHost 迁移**：把 `selected: Int`、`AgentDeepLink` 全局单例、`AgentTabs.request` 换成 route + `SavedStateHandle`，深链改 `navController.navigate("agent?sliceId=..")`；`SaveableStateProvider` 方案可平滑替换。
3. **P5 剩余**：展开/收起动画统一走 `Motion.expand()`（各页面还有写死的 `spring(stiffness=…)`）。
4. **版本号**：本批只加了 CHANGELOG「1.6.5（未发布）」，`versionCode/versionName` 未改（避免和他们自己的发版节奏打架）。