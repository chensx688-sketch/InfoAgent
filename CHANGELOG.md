## 1.10.8 (2026-12-16) · 液态玻璃与深色优化

- 底栏改为采样实际页面背景，拖动时局部折射，松手从最后显示的位置连续回弹。
- 深色模式回到中性近黑，卡片、底色和对话框分层，避免蓝灰蒙层。
- 主次按钮、工具栏、菜单、筛选和设置开关统一透光细边与按压反馈；普通内容行和安卓系统控件保持原样。

## 1.10.7 (2026-12-16) · 界面与日常流程重做

- 今日先显示最重要的事项，其他内容向下浏览；保留手工添加、全部备忘、完成与撤销。
- 今日、消息、简报共用液态玻璃底栏；拖动时页面跟手，松手确认，尊重系统关闭动画。
- AI 从消息整理待办并保留原话；没有可信依据不填截止时间，未确认的截止时间不自动设系统提醒。
- 重做简报、长期记忆与设置入口，修复消息来源搜索、备份冲突保护和简报恢复调度。

## 1.10.3 (2026-12-15) — 过渡动画收尾

- **页面交叉时长对齐**：Tab 与二级页的退出与进入改为同长（160/160、200/200）。此前退出 120ms 会让旧页提前消失，浅色/玻璃背景上会露出底层闪一下。「退出快于进入」只保留在元素级。
- **尊重系统「关闭动画」**：新增 `rememberReduceMotion()`（`ValueAnimator.areAnimatorsEnabled`，覆盖开发者选项关动画、省电模式、无障碍移除动画）。开启时页面切换与元素进出退化为即时/纯淡入淡出，二级页不再滑动。
- **清理**：删除未使用的 `Motion.pageSwitchOffset`；`Motion.snap()` 由此真正生效，不再是死代码。
- 本节一并包含此前未发布的 1.10.1、1.10.2 内容（见下两节）。
## 1.10.2 (2026-12-15) — 过渡动画：利落、有方向

- **NavHost 补过渡**：此前没传 `enter/exit/popEnter/popExit`，navigation-compose 回落到 700ms 原地淡入淡出。现顶层 Tab 统一 `fadeIn(160ms)` / `fadeOut(120ms)`（退出快于进入，Tab 是平级不加方向）。
- **二级页有方向**：`settings/{section}` 单独覆盖为横向滑入（屏宽 1/8）+ 淡入 200ms，返回反向退场（1/16 + 120ms）。
- **元素进出统一 tween**：四处 `AnimatedVisibility` 从默认 spring（400ms 带回弹）改为 `enter 160ms` / `exit 120ms`；搜索框滑入幅度从 1/3 屏高收到 1/6，并补上滑出；跳到底部按钮缩放 0.7→0.94，不再"弹出来"。
- **Motion token 补齐**：`PAGE_PUSH_MS / ENTER_MS / EXIT_MS`、`pagePush(Offset)`、`enter/exit(Offset)`、`snap()` 弹簧。
- 清理 4 个文件的死 import（`AnimatedVisibility` 导入未使用）。
- 保留：展开 spring(0.8/MediumLow)、按压 spring(0.62/Medium)、坞选中色。
## 1.10.1 (2026-12-15) — 自动整理不再生成历史日期的待办

- **扫描加时间窗口**：只整理最近 3 天的消息；更早的消息不送模型，游标照常推进（升级后不会再把两个月前的历史送进模型）。
- **提示词注入日期锚点**：「今天是 yyyy-MM-dd（周X），时区 Asia/Shanghai」，模型据此换算「明天/下周一」，并禁止输出早于今天的 due。
- **入库校验**：due 早于今天 00:00 的事项整条丢弃，不再建成带过期提醒的临时事件；丢弃数量记入 job 的 `dropped`。
- **历史数据清理**：启动时把临时事件里早于今天的提醒时间抹空（保留事项本身）。
- **死信重试**：设置 → 数据新增「自动整理失败记录」，列出连续失败 3 次的批次并可单批重试（游标退回批次起点）。
- 测试：315 项全绿（新增 6 项回归）；lint 0 error。
## 1.10.0 (2026-12-15) — 自动整理进度 / 密钥绑定 / 模型自检 / 界面收口

- **自动整理改用进度表（DB v14）**：新增 `auto_memo_progress`，按消息 id 分页推进（每批 20 条有效消息），不再每次回扫 `auto_memo_job` 的历史 JSON。旧实现只查最近 500 条记录，历史批次一多就会倒退或重复整理；v13→v14 会从已结束批次里恢复最大消息编号。迁移前只取 `DONE` 或标记 `dead` 的批次，损坏 JSON 跳过。
- **API Key 绑定服务地址**：密钥与保存时的 host/scheme/port 绑定；换服务地址必须重新输入密钥，避免把旧 key 发到别的域名。旧版没有绑定信息的密钥按当前地址沿用。
- **模型自检**：设置页新增「测试连接」，发一条极短请求验证地址/模型/密钥，分别提示 401/403/404/429/超时；不保存草稿、不读取消息表。
- **模型客户端兼容**：`max_tokens` 被拒时自动改用 `max_completion_tokens`；上下文超长单独给出可读原因；HTTP 错误只暴露状态码，不回显密钥与正文；单次调用 120 秒上限。
- **简报**：读取消息失败会记为 `FAILED` 并给出原因（不再静默生成空白简报）；生成前排除静音会话；重试复用原始时间区间。
- **提醒**：改时间/勾选/撤销完成统一走 `sync`，由数据库最新状态决定是否需要提醒；调度加互斥与事务，避免旧闹钟残留。
- **界面收口**：底部坞加入背景取景（Android 12+）、欢迎/空态改用「三条消息汇总」插画、消息页支持把一条消息转为待办、粘贴导入、顶栏标题按分区显示。
- 测试：309 项全绿（新增 18 项，含迁移 14 与模型客户端）。
## 1.9.0 (2026-12-02) — 窗口主题 / 浅色文字 / 发版卫生

- **窗口主题**：新增 `values-night/themes.xml`，去掉写死的 `windowLightStatusBar`；冷启动 windowBackground 按应用深浅色设置；`enableEdgeToEdge` 显式传 SystemBarStyle；切换主题时同步状态栏/导航栏图标与窗口背景。
- **浅色文字**：删除固定 slate 色的 `TextSecondary/TextMuted`，统一改用 `MaterialTheme.colorScheme.onSurfaceVariant/onSurface`，浅色底不再出现近白文字。
- **版本号**：改为语义化 **1.9.0 / code 50**，避免 1.81→1.90 的字符串比较歧义。
- **OTA**：清单源移除 jsDelivr（最长 12 小时缓存会读到旧清单），保留 raw + ghfast。
- **健壮性**：`ChatRows` 的 `current!!` 改为安全调用。
- **自动整理**：跳过被静音会话与 `NoiseFilter` 噪声；整理出的带时间备忘自动排到点提醒；自动整理移入 agent_lock，与简报串行。
- **引导页**：改为 4 步玻璃卡（欢迎 / 权限 / API / 就绪），API 高级项折叠、可跳过，权限返回自动刷新。
- **浅色玻璃**：告警卡、骨架屏、备忘进度卡、消息气泡补齐浅色模式。
- **文案**：采集异常提示统一为「信息小agent」。
## 1.81 (2026-12-02) — 前端工程加固：后台轮询 / 首个 UI 测试 / Windows 测试修复（已发布）

- **修复：消息页退到后台仍在每 5 秒查库**。原来是 `LaunchedEffect(Unit) { while (true) { delay(5_000); refreshCaptureState() } }`——`LaunchedEffect` 跟 composition 同生命周期，App 进后台、锁屏时 composition 不销毁，协程就一直跑；而采集状态靠系统回调更新，后台根本拿不到新值，纯耗电。改为 `PollWhileResumed`（`repeatOnLifecycle(RESUMED)`）：切走即取消，回前台立刻补一次。进页面的一次性动作（`ensureCaptureBound`、`refreshBriefPoints`）单独拆出，不再跟着轮询重复执行。
- **新增：UI 测试基线（此前为 0）**。`DesignSystemUiTest` 用 Robolectric + Compose 测试规则跑在 JVM 内，不需要真机：覆盖 `AppCard`（有/无 onClick）、`PrimaryPill` / `GhostPill` / `TintedPill` / `GlowActionPill`、`FloatingGlassDock` 三档切换、`GlowOrb` 空态、`AlertGlassCard` 标题/副标题/操作。把这几个件的「点了有没有回调、文字在不在」钉死——所有页面都建在它们上面，Modifier 顺序一旦被改坏（可点区域被 content 盖住）会先红在这里。
- **新增：`TimelineSummaryTest`**。时间轴折叠行「一句话」的取值优先级（建议 → 事项 → 会话要点 → 推荐 → 时间线 → 明天）、单行压平与 46 字截断、无内容时按状态给话（失败/跳过/生成中/新增 N 条）。这段逻辑决定用户第一眼看到什么，改错了页面不报错、只是每天都变废话。
- **修复：Windows 上 `./gradlew testDebugUnitTest` 直接崩测试 JVM**。Robolectric 的 native SQLite 在 `SQLiteConnection.finalize()` 里对已释放连接再 `nativeClose`，触发 `EXCEPTION_ACCESS_VIOLATION`（崩在 Finalizer 线程，Java 侧 catch 不到）；单跑几个类没事，跑满全量必然 GC 到它。Windows 下改为按测试类 fork JVM 隔离（`forkEvery = 1`，堆 2g），Linux/CI 行为不变。
- **清理**：`MainActivity` 移除 1.6 时代抽屉导航残留的 20 余个未使用 import（实际渲染早已走 `AppNavHost`）。
- **修复：Android 13+ 关掉通知权限后，云端更新提示永远发不出来**。`CloudWorker` 直接 `notify()`，被系统拒绝后异常又被 `runCatching` 吞掉，表现是「每天在检查，但从不提示有新版本」。改为先查 `POST_NOTIFICATIONS` 与 `areNotificationsEnabled()`。
- **修复：API 26/27 上读通知发送者有崩溃风险**。`Person#getName` 是 API 28 才有的；原实现靠一个运行时 `if` 兜住，但 lint 无法确认调用点安全。抽出 `@RequiresApi(28)` 的 `personName()`，版本判断留在调用处。
- **修复：时间轴展开态可能不刷新**。`produceState` 在「折叠置空、展开再解析」的写法上被 lint 判为 `ProduceStateDoesNotAssignValue`，展开瞬间存在拿到空值的风险；改成 `remember + LaunchedEffect`，语义一致且不踩这个坑。
- **lint 转正**：以上 3 个 error 清零后，CI 的 `lintDebug` 去掉 `continue-on-error`——从「跑一下看看」变成真门禁。
- 测试：291 项全绿（含新增 19 项）；`lintDebug` 0 error。
## 1.80 (2026-11-30) — 明显度修复：告警能看见、按钮像能点、玻璃透得出光（仅前端）

- **顶部告警重做**：废弃暗红底横幅（深色底上的暗红只比背景亮几级，读出来是装饰）。改为深玻璃底板 `#0C1219 @62%` + **左侧 3dp 发光竖条**（实色渐变 + 16dp 同色外发光），标题纯白 SemiBold、副标题 slate-300；操作只剩一个实心高亮「去开启」（橙红 `#FF5A47` + 16dp 光晕），删掉多余的「已开启，刷新」（状态每 5 秒自动刷新，不需要手点）。
- **状态条与最近入库合并**：原来「细条状态 + 下方面板」两层信息合成一块告警卡：标题/副标题/最近入库·今日条数/操作全在一张卡里；正常态仍收成一行玻璃细条。
- **按钮不再像禁用**：新增 `TintedPill`（`bg-blue/15` 式彩色玻璃：30%→14% 色相渐变 + 白 22% 描边 + 顶部 1px 内高光 + 纯白文字）与 `GlowActionPill`（实心高亮 + 同色光晕）。「启动后台采集」「立即重连」改用它。
- **环境光加回来**：背景两束光从 6~8% 提到 20%（左上深蓝紫 `#5B4BFF`）与 14%（右下青 `#38C8DC`），四色标径向渐变模拟 `blur(100px)`；暗角降到 30%。上一版压得太狠，玻璃压在纯黑上什么都不透，那才是塑料。
- **文字整体提亮**：`onSurface #F7F9FC`、新增 `TextSecondary #CBD5E1` / `TextMuted #9CA9BD`；底部坞未选中图标文字提到 slate-400 级，选中项用更亮的 slate-300。
- **空态球体**：底部加一层同色发光倒影（约 2.1 倍宽、0.62 倍高，三段渐隐），让球"浮"在空间里而不是贴在屏幕上。
- 测试：272 项全绿。
## 1.79 (2026-11-30) — 界面重构：深色玻璃拟态（仅前端）

- **设计令牌重做**：底色从纯黑换成石墨蓝灰 `#04060A → #070A10`（纯黑上做玻璃等于没有层次）；强调色由 iOS 亮蓝 `#5AC8FA` 换成低饱和粉蓝 `#A3B6FF`，警告换成柔和橙红 `#FF9E7A`；`Glass` 四件套（白 5%/9% 底、上亮下暗发丝描边、顶部 1px 内高光、黑 45% 大阴影）写进 `ui/design/Tokens.kt`。
- **不再用真模糊**：删掉背景层 `Modifier.blur(60.dp)`（滚动/切页掉帧源），改为大半径径向渐变 + 预生成噪点 + 压角暗角；切页时长 220ms → 160ms。
- **新增组件**：`GlassSurface`/`GlassPill`（唯一的玻璃实现，四层叠加）、`FloatingGlassDock`（悬浮玻璃坞，选中态是内发光而非实心块）、`GlowOrb`（空状态用的 3D 玻璃球：辉光/球体双径向/镜面高光/接触阴影，`breathe=false` 时连无限动画都不创建）、`PrimaryPill`/`GhostPill`/`InlineAction`（主/次/行内三档按钮层级）。
- **顶部采集状态**：原来整块警告卡 + 亮蓝大按钮 → 一行玻璃胶囊（7dp 状态点 + 文案 + 今日条数），异常只把文字换成橙红，操作降级为幽灵按钮，点胶囊展开详情。
- **空状态**：去掉扁平剪贴板图标，换成发光玻璃球；主操作用近白实心药丸（深色底上最高对比不是蓝色），次操作用玻璃描边。
- **其他对齐**：顶部栏改小字号 Medium + 收紧字距、透明容器；Tab 行/Memory 卡/Onboarding 卡容器改透明（不透明底会把磨砂背景切成两段）；会话气泡改玻璃（收到白 6% / 发出强调色 16%）；头像色板换成低饱和灰蓝/青/沙/玫瑰，避免彩色压过玻璃；列表置顶段与图钉沿用 1.78 逻辑。
- 测试：272 项全绿。设计走查用离线渲染脚本（Robolectric `decorView.draw`）出过一张版面图，因 NATIVE 图形在全量套件下会崩 JVM，未随仓库提交，产物见 `E:\1129pro\InfoAgent-1.79-design-board.png`。
## 1.78 (2026-11-30) — 会话置顶 / 搜索上下文 / 复制整天 / 快捷反应（已发布）

- **会话置顶（DB v13）**：`conversation` 加 `pinned` 列 + `MIGRATION_12_13`（`NOT NULL DEFAULT 0`，导入/回收站是裸 SQL 插入，必须在建表语句里给默认值）；长按会话 →「置顶会话」；置顶的会话固定在最上方一段，**不参与「今天/昨天/更早」分组**（否则点在「更早」组里的会话会沉到列表最底）；名字前显示图钉。导出/导入/回收站都带上 `pinned`，老备份缺列按未置顶处理。
- **搜索结果带上下文**：每条命中显示**上一句 + 命中句 + 下一句**（上下文压暗一行），判断「当时在聊什么」不用再点进去。新增 `MessageDao.messageBefore/messageAfter`（按 `peer_id,ts,id` 定位）。
- **复制整天对话**：详情页时间分隔行点一下 → 复制那天全部对话为纯文本（`—— 2026-11-30 与 张三 的对话（12 条）——`，逐条 `[14:02] 张三：…`，自己发的标「我」，图片/语音给 `[图片]` 占位，超 4 万字截断）。逻辑抽成 `MessageTranscript` 纯函数，6 条单测。
- **气泡长按快捷反应**：面板顶部一排 `⭐ 重要 / ✅ 待办 / 📌 稍后看`——重要/稍后看写 `flagged=1/2`（再点取消，气泡角上留记号），待办直接落成临时备忘（带来源，可从备忘跳回这句）。
- 测试：272 项全绿（新增置顶拆分/复制文案 6 例、置顶随备份迁移 1 例；迁移链测试补 `conversation.pinned` 断言，覆盖 1→13 每一档）。
## 1.77 (2026-11-30) — UI 缺陷修复

- 设置分区：采集范围/云端/Enrich 归位，进「关于」不再串出采集范围。
- 设置状态：新增 SettingsViewModel，Activity 级共享；二级页不再新建 VM、草稿不丢。
- 授权刷新：通知使用权在 ON_RESUME 重新读取。
- 保存 Key：成功后清空输入框，避免重复写入。
- 磨砂：背景加光斑/噪点/BitmapShader，时间轴与消息卡片改用半透明+高光边。
- 主题：三档明选；顶/底栏加 scrim。
- 深链：避免重复入栈，返回一次回一级。
- 空分区：section 为空显示空态，不再渲染全部。
## 1.7.0 (2026-11-29) — 底部导航 + 设置重做 + 纯黑纯白 + 磨砂 + OTA 提速

- **导航**：抽屉改为底部三 Tab（消息 / 备忘 / Agent），设置收进顶栏齿轮；NavHost 路由化，切 Tab 保留滚动与展开状态；通知深链改为 `agent?sliceId=..&date=..` 参数。
- **设置**：首页 6 组 +「外观」，每行右侧直接显示当前值（模型名、通知权限、简报时点、版本、主题）；点进二级页只显示对应分区；清空数据独立红色入口 + 二次确认。
- **色彩**：深色 `#000000` 底 / `#0B0B0E` 卡片；浅色 `#FFFFFF`；正文不用 100% 黑白；主题支持跟随系统/浅色/深色并持久化；深色禁阴影，靠描边分层。
- **磨砂**：根布局极暗渐变 + 半透明卡片 + 渐变描边；不做真 backdrop blur（避免掉帧）。
- **OTA**：新增源健康记忆（上次成功优先、失败源冷却 30 分钟）；清单检查 20 秒总预算；下载独立超时（connect 10s / read 30s / callTimeout 15min）+ 缓存清理 + 进度按百分比节流；同一版本只通知一次；自动检查带上私有仓库 token。
- 测试：265 项全绿。
## 1.6.5 (2026-11-29) — 检查单落地 + OTA 加固

- **简报渠道换 id**（`briefing_push` → `briefing_push_v2`）：1.6.3 只把 importance 从 HIGH 改成 DEFAULT，但**渠道 importance 创建后改不了**，同 id 重建不生效——老用户升级后仍是 HIGH，横幅照弹。现改为新 id 按 DEFAULT 创建，并主动删除老渠道（否则设置里出现两条「简报推送」）。提醒渠道 `key_time_reminder` 保持 HIGH + `setExactAndAllowWhileIdle` 不变。
- **切页保状态**：`InfoAgentAppUi` 加 `rememberSaveableStateHolder()`，切 Tab 时保存/恢复子树状态；时间轴展开项、会话列表滚动与选中、搜索框内容、备忘「已完成/已过期」折叠都改成 `rememberSaveable`。返回键分三层：抽屉开着先关抽屉 → 非消息页先回消息页 → 再按退出。
- **时间轴重排**：左侧竖线 + 节点；折叠态只留「时间 / 一句话 / 箭头」，区间、tokens、触发方式下沉到展开态；「现在补一份」从列表末尾改为底部固定悬浮条；生成中显示骨架屏；新增 `TimelineSummary`（建议 → 事项 → 会话要点 → 推荐 → 时间线，取不到则说明失败/跳过/无新内容）。
- **备忘页**：三个分区「已完成」默认折叠（只报数量，点开才展开）；勾选框收到 24dp。
- **引导页**：4 步压到 3 步（欢迎与通知使用权合一屏，第一屏就有可点的按钮）。
- **迁移保障**：新增 `DbSchema.VERSION` 单一真源（`@Database` 与测试同读）；新增 `MigrationChainTest`（1..12 每一档单独起库、让 Room 走完整 onUpgrade 并校验 v12 的 `slice_id` 等关键列）；构建时把全部导出 schema 自动同步为单测资源（`syncTestSchemas`）；CI 增加 `Schemas committed` 步骤，快照没提交直接红。
- **OTA 更新**：清单改为 `apkUrls` 多地址（直连 + ghfast / gh-proxy / ghproxy 镜像）并按序回退；APK 下载支持断点续传（Range）；校验升级为三道——SHA-256、包名 + versionCode、**与已安装应用**的签名比对（不再写死证书哈希，换机器/自建 keystore 也能升级）；清单新增 `minSdk` 判定（`Unsupported` 分支：不下载、不反复提示）；清单三级源回退（raw → jsDelivr → 加速前缀）；自动检查更新与状态上报拆成两个开关（默认只开更新检查）；新增 `.github/workflows/release.yml`（打 tag 自动签名出包 → 发 Release → 回写 `cloud/update.json`）；新增 `docs/OTA.md`。版本 `versionCode 43 / versionName 1.6.5`。
- **P2 消息页**：会话行改三段式（名字+群标+时间 / 最后一条说了什么 / 今日要点）；列表按「今天·昨天·更早」粘性分组；最后一条按 `MAX(id)` 取（同分钟连发时按 ts 会取到上一句）；图片/语音/文件等给占位符，群聊带发送者、自己发的标「我：」；采集状态正常时收成一行「● 采集正常 · 今日 N 条」，异常才展开整块。
- **动效**：`Motion` 增加 `pageSwitch/pageSwitchOffset/check/expand`，切页统一 220ms（原来各页 220/260/140/200 四套并存）。
- **消息页交互（参照 Jetchat / skydoves·chatgpt-android 的做法）**：
  - **会话内搜索**：详情页顶部放大镜 → 关键词高亮、命中计数（`3/12`）、上下箭头在命中之间跳并自动滚到眼前；搜不到显示「无命中」。
  - **长按气泡改底部动作面板**：先显示「谁 · 几点」和这句原文（最多三行），再给「转为备忘 / 复制这条 / 删除」；长按带触感反馈。原来是下拉菜单，选项和被操作的消息不在同一处。
  - **列表筛选条**：全部 / 关注 / 群聊 三个 chip 带数量；筛选后为空给一句人话 + 一键回「全部」。
  - **关注可见化**：已关注会话在名字旁显示星标（原来只在长按菜单文案里体现）。
  - **滚动时浮日期胶囊**：详情页往上翻时顶部显示当前可见的是哪天，长会话不用再找分隔线。
  - **「回到最新」加缩放进出**；**空态直接给「开启通知权限 / 粘贴导入」两个按钮**（不再让用户去右上角找）。
- 测试：264 项全绿。

## 1.6.4 (2026-11-29) — 前端第一批（行为修复 + token + 拆文件）

- **返回键**：会话详情/搜索按返回先回列表，不再直接退出 App。
- **切日期**：去掉 metrics 重复加载（setDate 与 LaunchedEffect 各一次）。
- **现在线**：从 remember(slices) 改为每分钟 ticker，不再僵住。
- **空态**：自动生成时点读 BriefingPrefs，不再写死 10:00/13:30/22:00。
- **生成入口**：合并“生成中”和“补一份”为同一个底部入口。
- **用量**：从列表最底部移到日期头下方，进页即可见。
- **设计系统**：新增 `ui/design`（Space/Radius/InfoTypography/AppCard/AppEmptyState/AppErrorBar/AppSkeleton/pressScale）；主题接入 5 级字号与 surfaceContainer 层级。
- **拆文件**：AgentScreen → AgentScreen / SettingsScreen / SettingsSections / MemoryTab；MessagesScreen → MessagesScreen / MessageDetail。
- 测试：242 项全绿。
## 1.6.3 (2026-11-29) — 通知/深链修复

- **澎湃弹窗**：简报渠道 `IMPORTANCE_HIGH → DEFAULT`、通知优先级 `HIGH → DEFAULT`；岛装饰（HyperOS 焦点 extras）改为默认关闭，设置页新增开关，未开启时不再加任何焦点 extras。
- **通知点击不跳转**：`AgentDeepLink` 改为 StateFlow；通知带 `biz_date`，点击后先切日期再滚到对应片段；页面已打开时同样生效（原来只在首次组合读取，且“记忆”页签会吞掉深链）。
- 测试：242 项全绿（新增岛装饰开关用例）。
## 1.6.2 (2026-11-29) — Agent 前后端联动修复

- **P0-1 重试无效**：`retrySlice(id)` 改为按原片段区间原地重试，成功后更新同一行（seq/总数不变）；不再“再补一份”。
- **P0-2 并发丢片段**：UI 生成也抢 `AgentLockGuard`；seq 改为事务内 `MAX(seq)+1`；插入异常不再吞成 0。
- **P1-1 切日期**：`setDate` 同步刷新新鲜度。
- **P1-2 反馈错位**：`brief_feedback` 新增 `slice_id`（DB v12），👍/👎 挂到当前片段。
- **P1-3 展开卡顿**：payload 解析移到 Default 线程，并按 id+内容缓存。
- **P2-1**：进入 Agent 页不再预扫全窗口（移除 `loadWindow` 调用）。
- **P2-2**：页面 ON_RESUME 刷新剩余次数/新鲜度。
- 测试：244 项全绿（重试原地更新、删片段后 seq、v12 反馈列）。
## 1.6.1 (2026-11-29)

- 修复 `open=settings` 深链被忽略（0..2 改为 0..3）。
- OTA 端到端自测版本（无业务改动）。
## 1.6.0 (2026-11-29) — 云端更新与状态

- **OTA**：读 GitHub raw 更新清单 → 下载 Release APK → 校验 SHA-256 与签名 → 拉起系统安装器；不做静默安装。
- **状态上报（可选）**：健康快照（版本/监听是否在线/最近入库/今日条数/最近结果）写 GitHub Gist 或 Webhook；token 存本机加密区，默认关闭。
- **每日任务**：`CloudWorker` 检查更新（新版本发通知）并上报；设置页新增「云端更新与状态」。
- 新增 `REQUEST_INSTALL_PACKAGES` + FileProvider（仅暴露缓存 updates 目录）。
- 测试：云端协议/清单/校验/Gist/Webhook 用例。
## 1.5.4 (2026-11-29) — 结构治理批次 1+2

- **agent ⇄ remind 环拆除**：`AutoMemoWorker` 不再直接调 `remind.NotificationChannels`，改为 `agent.MemoNotifier` 接口。
- **agent → island 倒置拆除**：通知工厂/岛路由移到 `remind.RemindMemoNotifier`，由 `InfoAgentApp` 注入；agent 不 import remind/island。
- **护栏**：新增 `DependencyDirectionTest`，扫描 agent 源码，禁止再出现 remind/island 依赖。
- 测试：235 项全绿。
## 1.5.3 (2026-11-28) — 结构化采集（EXTRA_MESSAGES）+ 群名/发送者纠正

- **P0 结构化解析**：读 `EXTRA_MESSAGES` 的 `text/sender/time`，一条就是一条：多行不再拆、重复不再吞、连发各用各的时间；为空自动回退文本路径。
- **群判定**：优先 `EXTRA_CONVERSATION_TITLE` / `EXTRA_IS_GROUP_CONVERSATION` / 会话表，单聊「备注名 ≠ 资料名」不再误判成群。
- **群名顺序**：`CONVERSATION_TITLE` 优先于 `TITLE`；标题是应用名（微信/QQ）的折叠摘要不再建假会话。
- **发送者**：长度放宽到 20、纯数字才排除；群内无发送者前缀记「群成员」，不再拿群名当人。
- **去重**：结构化消息带数组下标盐 + 精确时间，同分钟同内容的两条不会互相吞；文本回退仍按分钟桶。
- **提示词**：`Prompts.VERSION` brief_p5 → brief_p6（1.4.8 起提示词已变，版本号补上）。
- 测试：234 项全绿（结构化边界、单聊不误判、去重盐、v11 群成员迁移）。
## 1.5.2 (2026-11-28) — 群动作句纠正

- **DB v10 `MIGRATION_9_10`**：`陈英钿在群聊中发了一个表情` 这类无冒号行，sender 从群名改为人名，正文归一为 `[表情]` 等占位符，并补标群聊。
- **解析/清洗**：仅认微信系统措辞「在群聊中」，避免把用户正文「我明天在群里发了文件」误判。
- 测试：221 项全绿（动作句拆分、单聊不误拆、v10 迁移）。
## 1.5.1 (2026-11-28) — 历史误判群补判

- **DB v9 `MIGRATION_8_9`**：sender 全落成群名、但正文出现 ≥2 个不同人名前缀的会话，补判为群并拆出 sender（标题表情被系统截断成 `□` 的历史数据）。
- **UI**：单聊误标时也按同一证据判群渲染，人名不再并进正文。
- **解析**：`[N条]` 计数前缀继续作为群聊证据（1.5.0 起）。
- 测试：219 项全绿（新增前缀判群、字段名/占位符排除、v9 迁移用例）。
## 1.5.0 (2026-11-28) — 群聊不再被当成人

- **解析**：微信群通知的 `[N条]` 计数前缀是微信只对群聊加的，现作为群聊证据；带前缀的通知直接判群并拆出发送者。
- **DB v8 `MIGRATION_7_8`**：同一会话出现过多个不同发送者 → 修正 `conversation.is_group=1`，并把仍落成群名的 `名字: 内容` 行拆回 sender。
- **UI**：会话被误标单聊时，只要历史里有不同发送者，就按群聊渲染，人名不再并进正文。
- 测试：217 项全绿（含 `[18条]钅: …` 解析、误判群迁移用例）。
## 1.4.9 (2026-11-28) — 消息列表显示修复

- **会话详情分页**：`observeMessages` 从「最旧 N 条」改为「最新 N 条、按时间升序返回」；7194 条的群不会再停在早期消息，“加载更早”现在真的向更早扩展。
- **历史文案清洗**：DB v7 `MIGRATION_6_7` 剥掉微信自带的 `[N条]` 前缀；群聊里把 `名字: 内容` 拆回 sender（字段名白名单不拆）。
- **解析入口**：`NotificationParser` 在解析前逐行剥 `[N条]`，新消息不再把前缀写进正文。
- **UI 兜底**：`MessageDetail` 渲染前再清洗一次，导入/旧库残留也不会显示脏前缀。
- 测试：216 项全绿（新增分页回归、清洗规则、迁移清洗用例）。
## 1.4.8 (2026-11-27) — 采集与简报准确性补丁

- **NoiseFilter**：不再按语言/长度判噪音——英文消息（ok / meeting at 3pm）与单字确认（好 / 嗯 / 1）保留；营销会话只通过 `isLowPriorityPeer()` 降权，不再整会话丢弃。
- **Prompts**：`BRIEF_SYSTEM` 的素材格式描述与真实输出（`[#id] {conv=…|sender=…|time=…}`）统一；refs 必须来自素材真实编号；新增「素材只含对方消息」的声明，涉及“是否已回复/已答应”一律标「推断」。
- **NotificationParser**：占位符从 `startsWith` 改为包含匹配 + 取最长键，`[图片]晚上一起吃饭？` 这类图文混排正确识别为 `image`。
- **BriefingPipeline**：素材排序接入营销会话降权（关注会话 > 普通会话 > 营销会话 > 时间新）。
- 测试：209 项全绿（新增英文/确认、营销降权、图文类型、提示词一致性用例）。

## 1.4.7 (2026-11-27) — 审查修复（P0/P1/P3 第一批）

- **P0-1** 和风天气城市查询：老 host（devapi/api.qweather.com）改走 `geoapi.qweather.com/v2/city/lookup`（无 `/geo`）；新 host 保留 `/geo`；完整 URL（代理/Mock）原样拼接。
- **P0-2** 导出/导入补齐 `memory_fact.valid_from / valid_to`，旧备份包按 `created_at / null` 兜底，记忆的“时间有效性”不再被还原抹平。
- **P0-3** 导出 `CURRENT_SCHEMA` 2 → 6，与 DB v6 对齐。
- **P1-1** `Enricher` / `ExternalFacts` 上移到 agent 包，enrich 仅保留实现与 typealias，解除 agent ⇄ enrich 循环依赖。
- **P1-2** `ApiConfig` / `EndpointSecurity` 下沉到 `com.infoagent.core`，data 层不再反向依赖 agent（agent 保留别名）。
- **P1-3** `CaptureWatchdogWorker` 移入 `capture` 包，采集层不再依赖 remind 调度层。
- **P1-4** 天气/搜索失败不再吞成 null：区分 401/403、404、429、超时、空结果；ContextEnricher 把原因透传到 `ExternalFacts.error`；设置页新增「测试连接」直接回显。
- **P1-6** `agent_lock` 按任务分锁（brief / memory / automemo），记忆与自动整理不再被长简报阻塞。
- **P1-8** 核查确认：v3 `generateSlice` 路径不读缓存，外部信息不参与缓存键的问题当前不存在；legacy `generate` 已无生产调用。
- **P3-2** 文档与 CHANGELOG 中本机路径脱敏（keystore/JDK/Gradle 分发包）。
- **P3-3** `HOSTILE` → `KEEP_INDICES`（生活指数白名单，原名误导）。
- **P3-4** 流式/非流式端点未返回 usage 时按字符数估算 token，预算不再恒为 0。
- **P3-8** 时间轴 UI 四修：默认展开只做一次、深链目标消费即清空、“下次自动”读设置时点、解析失败也有重试。
- **构建**：Gradle 增加阿里云镜像优先，规避 `dl.google.com` 读超时。
- 测试：205 项全绿（新增天气路径、错误码、记忆有效性用例）。

## 1.4.6

只加了一件小事：**界面上终于能看见版本号了**。

### 背景
有反馈「1.4.5 的会话改版看不到」。查下来最可能的原因是装的不是这一版——但 App 里**没有任何地方显示版本号**，装错了也看不出来，只能靠猜。这是产品缺陷，不是用户的问题。

### 变了
- 「消息」页标题「全部会话」右侧显示当前版本（如 `1.4.6`，浅灰小字）。
- 版本号走 `PackageManager` 读，不依赖 BuildConfig，debug/release 都准。

### 自查方法
- 消息页看到 `1.4.6` → 是这一版；会话详情页点进去，标题下应有「已加载 N 条 · 最近 15:32」。
- 看到 `1.4.4` 或没有版本号 → 装的是旧包，会话改版（成组/时间分隔/撤回重排）不在那一版里。
## 1.4.5

会话详情页（点开某个会话以后的聊天视图）重排了一遍，只动「间距、对比、圆角」三件事。

### 变了
- **连续消息成组**：同一个人 3 分钟内连发几条算一簇，只有簇首显示时间；簇内间距 2dp、簇间 12dp，一簇里只有最后一条带「小尾巴」圆角——一眼是一段话，而不是几个碎气泡。
- **时间不再条条都画**：换天插日期分隔（今天 / 昨天 / 11-03），同一天内只有间隔超过 5 分钟才插一行时间；分隔改成居中细字，不再用胶囊底色。
- **宽度自适应**：气泡上限 = 屏宽 × 78%，最大 320dp（原来写死 300dp）。
- **撤回消息换成一行说明**：「对方撤回了一条消息」/「你撤回了一条消息」，不再留读不清的空泡。
- **非文字消息说人话**：`image`/`voice`/`file` 这类原始类型名翻译成 图片/语音/文件/链接/位置/表情/红包；「微信/QQ」标签从气泡里去掉。
- **标题栏加了有用信息**：名字下面一行「已加载 N 条 · 最近 15:32」；长会话往上翻时右下角浮出「回到最新」。
- **今日要点**改成一行灰底小字，点一下展开全文，不再用主色块跟气泡抢视线。
- **长按菜单**加图标与分隔线，删除用错误色；群聊里簇首显示发送者名字（自己的消息和单聊不显示）。
- **搜索命中高亮**：搜索结果里把关键词标出来，不用自己再找一遍。

### 测试
- 新增 `ChatRowsTest` 12 条，把「分簇 / 时间分隔 / 换人换簇 / 乱序输入 / 类型名翻译」这些规则钉住——这段逻辑以前没有测试，改哪都靠肉眼。
- 全量 199 个单元测试通过。
## 1.4.4

记忆从「覆盖式合并」改成「只增 + 时间有效性」（DB v6），这是这一轮唯一的行为改动。

### 变了
- **数据库 v6**：`memory_fact` 加 `valid_from` / `valid_to`（null = 仍然有效），并为 `(subject, valid_to)` 建索引。老数据按 `created_at` 回填 `valid_from`、默认仍有效，不做假精确。
- **写入只增**：同一件事再被提到才累加证据；**事情变了就旧行标失效、新事实另起一行**，不覆盖、不删除，历史仍可查。
- **冲突判定分类型**：偏好/习惯变了直接换新值；关系/规律只是"说得更细"（二元组重合度 ≥60%）时按同一件事累加，避免记忆表塞满近义条目。
- **注入只取有效**：简报里那 10 条记忆不再包含已失效的；失效的只在「备忘 → 长期记忆 → 已过期」里折叠展示，可一键恢复。
- **备忘页新增「长期记忆」区块**：分类标签 + 事实 + 「自 M月d日 起 / 出现 N 次 / 可信 N」，右上 ⋮ 里可「这条过期了 / 有用 / 不太对」。

### 没变
- 置信度公式、👍 +2 / 👎 −5、DISMISSED 冻结与复活阈值全部原样保留；这次只补时间维度，不一次改两件事。

### 测试
- 187 个单元测试全绿（新增 3 条记忆语义 + 1 条 v5→v6 迁移，迁移测试校验「老数据按 created_at 补 valid_from 且仍然有效」）。
# 变更记录（契约/提示任何变更必须先升版本并同步 docs/PLAN-v6.1.md）

## 1.4.3

**清理提示词里的垃圾（不改行为，只删废话与幻觉字段）**
- `BRIEF_SYSTEM` **3003 → 1736 字符（−42%）**，删的全是重复与无效内容：
  - **删掉幻觉字段 `continued`**：契约里从来没这个字段，却让模型「无变化就写进 continued」——
    模型只能白烧 token，或把该说的东西藏进没人读的字段。两处（系统提示 + 用户提示）都已删。
  - **不再让模型回显 `window` / `generated_at`**：模型不知道真实时间，回显只会写错，
    写错还会让整条简报失败。改为**客户端注入**（请求窗口优先，时间取本机）。
    这同时去掉了一个真实的失败源：`window 字段非法` / `缺少 generated_at` 两种报错不会再出现。
  - **删掉写死的地点例子**（11 月杭州、西湖、断桥、苏堤）：模板泄漏，等于天天暗示模型聊西湖。
  - **合并互相矛盾的两条**：原第 5 条说「你不能联网」，第 7b 条说「外部信息以它为准」→ 合成一条实时信息口径。
  - `advice` 的 a/b/c/d 四项 + watch 五类例子 + 「不要套模板」三重重复 → 压成 kind 四行 + watch 两句。
  - 广告/接龙/红利过滤与「闲聊忽略」合并成一条；6b/7b 这类编号重排为顺号。
- 用户提示：去掉与系统提示重复的季节/天气说明、「【外部信息】」后面的解释性长句。
- `ENRICH_PLAN_SYSTEM`：两条「不许造地点」合成一条（−20 字符）。
- 新增 `PromptContractTest`（4 条护栏）：提示词里出现契约外字段名、出现 `window`/`generated_at` 回显、
  出现写死地点、长度超过 2200 字符，都会直接测试失败。
- `Prompts.VERSION` → `brief_p5`（缓存键与 prompt 版本随之变化）。
## 1.4.2

**修：手动生成报「响应不是 JSON / JSON 解析失败」**
- 根因是**输出被 `max_tokens` 截断**：简报契约这版加了怎么办（advice）、按事项（topics）、原文引用（refs），
  2048 tokens 装不下，模型在最后几个字段中途被切断，JSON 尾巴没了 → 解析必败。
- 客户端现在会读 `finish_reason`：`length` 说明是截断，不再和「模型不肯按格式答」混为一谈；
  截断时**自动把 `max_tokens` 翻倍重试一次**（上限 8192），多数情况用户根本看不到报错。
- 解析器新增**截断自愈**：补未闭合的引号/括号、必要时丢掉半个成员再闭合，
  已经算出来的怎么办/要点先救回来，并留一条「模型输出到一半被截断」的提示。
- `memo_status` / `plan` 缺失不再让整份简报作废（降级为空 + 留痕），
  它们是「已有备忘快照」和「时间线」，为它们丢掉怎么办正文不划算。
- 失败信息改成能动手的：`模型返回了空内容（推理模型/流式中断）`、
  `输出被 max_tokens 截断：把 max_tokens 调到 3500 以上`、`模型没按 JSON 回答：它开头写的是「…」`。
- 新装默认 `max_tokens` 2048 → 3072。

**修：消息页那个按钮点了没反应 —— 现在真的会启动后台采集**
- 「启动后台采集」= 把通知监听真的绑上 + 起**前台保活服务**（常驻通知，可一键停），
  不再是只调一次系统 API 就算完。
- 重连逻辑变「穷举 + 验证」：请求重绑 → 等 → 不行就**把监听组件先禁用再启用**（国产 ROM 上这条最有效，
  权限不会因此丢失）→ 再等 → 最后**如实回报**「连上了」或「系统没绑上，去通知使用权里关掉再打开」。
- 状态卡新增结果行（连上/没连上的具体原因），保活中按钮显示「已保活 · 点击停止」。

**测试**：+5（截断自愈 3、管线截断重试/空内容/说人话 3 中的既有用例调整、采集按钮 3）。
## 1.4.1 (2026-11-06) — 要点能点回原话 + 按事项看
- **看原文**：每条「怎么办」和「按事项」下多了「看原文 N 条」入口，点进去是一页原话（不是弹窗）：
  被引用的那几条用「左侧色条 + 淡底 + 简报依据」三重标记并自动滚到位置，前后各 3 小时同会话上下文一并摊开 —— 上下文关系比单条消息更重要。
  消息被清理时给可读说明（「这些消息已经被清理，看不到了」），不白屏。
- **按事项**：新增 ⚑ 区块，把散在几个会话里的同一件事聚合（合同/报价/招聘/行程），带 `进行中 / 有风险 / 已了结` 状态色和跨会话来源，
  不再要求你在脑子里把三条会话拼成一份合同的来龙去脉；超过 6 件事会提示总数。
- 落地细节：`RefFocusBuilder`（纯逻辑：时间序、去重、标记、窗口 ±3h、缺失文案）+ `MessageDao.aroundPeer`（只取时间窗，不整段读会话）+ `RefFocusScreen`（整页接管、返回即回简报）。
- **验证**：167 项单测全绿（新增 `RefFocusBuilderTest` 6 项 + `按消息 id 取回原文并能拿到同会话上下文` 1 项），`lintDebug` 0 error。
## 1.4.0 (2026-11-06) — 真联网查证（天气/地点/事实）+ 按事项聚合
- **外部信息层（`enrich/`）**：生成简报前先「查证」一次，用**用户自己的 key**：
  1) 模型（temperature=0，300 token）判断该查什么 → `{places:[{city,date,why}], queries:[…]}`；
  2) 和风天气（城市解析→实况→逐日预报→生活指数）；3) 网页搜索（默认 Tavily，接口可换）。
  查到的内容作为【外部信息】进主 prompt，回复建议里才能出现「明天杭州 12~19℃、有阵雨，带伞」这种能用的判断。
- **不假装联网的三条硬约束**：没配 key/没开启→一次外部请求都不发；查不到→主 prompt 里连【外部信息】节都不出现；模型引用必须带地点时间、不许改数字，与消息冲突以消息为准。
- **缓存与额度**：查询计划 40min / 同城同日天气 3h / 同查询搜索 12h，落 `enrich_cache`（DB v5，7 天清理）；「查什么」走独立预算 `USE_ENRICH`（8 次/日），不占简报额度。连点「补一份」不会重复烧钱。
- **透明**：本次用到的事实写进 `brief_slice.context_json`（v5 列），后续 UI 可展示「这条简报参考了什么」。
- **`brief_v3` 契约**：新增 `topics[]`（按事项跨会话聚合：name/points/convs/state/refs），解决「合同散在 3 个会话里拼不出全貌」。仍是纯增量，老简报照常渲染。
- **提示词 `brief_p4`**：外部信息使用规则（只用相关几条、带时间地点引用、冲突以消息为准）+ topics 聚合规则（短名词、state=open/done/risk）。
- **设置页**新增「外部信息」：开关、常住城市、天气 Key + API Host（兼容 `devapi` 与新版 `xxx.re.qweatherapi.com`）、搜索 Key + 端点；key 存 Keystore 加密区，不导出。
- **验证**：160 项单测全绿（新增 MockWebServer 打真实 HTTP 解析：实况/预报/生活指数/搜索/429 降级；`ContextEnricherTest` 6 项：未开启零请求、缓存命中不重复请求、垃圾计划退兜底城市、城市写错给可读原因；pipeline 2 项：外部事实进 prompt 且落库、查不到则不出现该节）；`lintDebug` 0 error。
## 1.3.0 (2026-11-06) — 从「发生了什么」升级到「怎么办」+ 自己选采集范围
- **`brief_v2` 契约（纯增量）**：新增 `advice[]`（最多 3 条）与 `wechat_points[].refs[]`（依据的消息编号）。老 payload 仍按 v1 解析，历史简报照常渲染。资产：`assets/contracts/brief_v2.schema.json`。
- **`advice` 字段语义**：`who/ask/say/why/watch/kind/due/basis/refs`。`say` 是**能直接复制发出去的回复草稿**（不是"建议你回复……"）；`watch` 是**人容易疏忽的细节**（时节天气、礼数称呼、性别避嫌、时间窗口、金额风险）；`basis` 强制自报 原文/常识/推断，禁止把猜测说成事实。
- **提示词 `brief_p3`**：人格改成"贴身助理"，产出必须回答三问（发生了什么 / 我该怎么做 / 我容易漏什么）；给出具体判断路径（对方在等我回话？要提前准备？隐性礼数？有风险？）；明示**不能联网查实时天气/限行/票价**，只能给常识级建议并提醒以实时信息为准；prompt 里注入日期+星期+月份供季节判断。
- **「怎么办」卡片（`AdviceSection`）**：左侧色条分类（红=有风险 / 蓝=要回话 / 黄=要准备 / 灰=别忘）+ 到期徽标 + 回复草稿带「复制」+ 「为什么」+ 「容易被忽略」逐条列出。颜色只表达紧急性质，不做装饰。
- **采集范围开关**：设置页新增「采集范围」，逐会话开关（写 `conversation.muted`）。关掉后 `NotificationListenerService` **直接丢弃**该会话通知（`IngestResult.Muted`，不入库不花钱），且生成简报时**历史消息也一并滤掉**，否则开关等于没生效。UI 提示"已选 N 个 / 关闭 M 个"。
- **验证**：147 项单测全绿（新增 advice 解析/容错、旧简报兼容、不采集会话拦截与素材过滤、怎么办最多 3 条）；`lintDebug` 0 error；`assembleDebug` 出包 19.09MB（1.3.0 / code 22）。

## 1.2.0 (2026-11-06) — 修「再补一份还是旧内容」+ 数据新鲜度可见
- **根因**：增量片段按「上一条 OK 的 `to_ts`」切窗，而通知的 `postTime` 不可靠（部分 ROM 更新通知沿用首次投递时间、迟到投递、时钟回拨）。一旦新消息的时间戳落在水位线之前，它就被**永久跳过**——现象正是「反复生成，永远是下午那几句，最新数据进不来」。
- **修复**：`brief_slice` 新增 `covered_max_id`（DB v3→v4，仅加列、老数据 `0` 兼容），增量改为**按消息 id 推进**（`messagesAfterId`），与时间戳彻底解耦；老片段仍按时间窗取数。
- **水位只在 OK 时推进**：额度用完、解析失败、读库失败的片段不推进，避免把这批新消息吞掉（新增回归测试）。
- **手动不再被防抖吞掉**：`appendSlice/retrySlice` 传 `force=true`，pipeline 也对 `MANUAL` 免除 5 分钟限制——之前的「点了没反应」就是这么来的。
- **跳过原因能自证**：无新消息时记录「这一段没有新消息（10:00–13:30 内 0 条；今日共 138 条，最近一条 12:30）」，而不是一句「没有新消息和备忘」。
- **「新增 N」改为真实条数**：`new_count` 现在是本片段真正读进来的消息条数（原来记的是产出条目数，UI 上「新增」一直很怪）。
- **数据新鲜度条**（`FreshnessRepository` + 时间轴顶部）：最近一条消息多久前、今日已采多少条、最近入库时间；监听未授权 / 服务没绑上分别给「去开启 / 重新连接」按钮。**采不到 ≠ 总结得不好，现在能一眼分开。**
- **验证**：141 项单测全绿（`SlicePipelineTest` 6 项，含迟到消息、失败不推进水位、手动绕过防抖）；`lintDebug` 0 error；`assembleDebug` 出包。

## 1.1.0 (2026-11-06) — 简报呈现改版：先看这 3 条 / 树状图 / 时间带 / 曲线图
- **版式重做**：新增 `BriefRichView`，把「一段段平铺文字」换成固定阅读路径——⓿ 先看这 3 条 → ① 谁在说 → ② 什么时候 → ③ 消息节奏 → ④ 我要做什么。段落带编号，用户知道自己读到第几段、下一段回答什么问题。
- **⓿ 先看这 3 条**：全量要点按**可解释加权**排序（带具体钟点 +3 / 动作词 +2 / 金额 +2 / 定论词 +1 / 风险词 +1），每条挂判据 chip（带时间·要回复·涉及钱·已定论·有风险）+ 会话与时间来源。没时间时只读这一段就够；判据公开，不是黑箱排序。
- **① 会话卡片视图**（默认）：一个会话一张卡（会话名 + 条数 + 要点 + `⏰` 时间 chip），比树更适合逐条读；右上角「看关系图」切到 `MindTree` 树状图，两种视图各取所需。
- **树状图** `MindTree`：Canvas + TextMeasurer 手绘（无第三方图表库）。根=今日，分支=会话，叶子=要点。解决「平铺列表看不出哪几条是同一个会话说的」。
- **② 垂直故事线**：时间带下方用「圆点 + 竖线 + detail」把时间点串成一天，`TimelineItem.detail` 作为二级说明，比横向独占一条轴更接近人的记忆方式。
- **曲线图** `TrendChart`：今日 vs 昨日 24 小时消息密度（面积 + 平滑折线 + 峰值标注 + 虚线对比）。数据来自 Room 真实消息（`hourlyCounts` 按本机时区 `strftime` 分桶），**不由模型生成**，杜绝数字幻觉。
- **环形图** `DonutRing`：今日必做完成率（0→主色，满→绿，未开始→琥珀）。
- **时间带** `ScheduleBand`：关键时间点在 0–24h 轴上的位置 + 「现在」虚线指示；must/maybe 两色；文字清单另列，避免手机上标签压字。
- **条形图** `PeerBars`：会话热度 Top6（按当天消息量）。
- **取数层**：`MessageDao.hourlyCounts(countsByPeerBetween)` + `BriefMetricsRepository.dayMetrics`；`AgentViewModel.metrics` 随日期切换/生成完成自动刷新。
- **语义层** `BriefLens`（纯 Kotlin，可单测）：时间文本解析（`15:00` / `下午 3:00` / `晚上8点` / `明天 09:30`）、按会话聚合要点、时间线按分钟排序、要点打分排序、计数与一句话结论（只做结构化，不做推断）。
- **提示词**：`brief_p1 → brief_p2`。`wechat_points` 改为「按会话聚合、同一会话最多 3 条、写结论不转述原句、key_time 只在原文有钟点时才填」——给树/卡片提供更实的叶子。
- **测试**：+8 项（`BriefLensTest` 6 项：时间解析/聚合/排序/空态/打分排序；`BriefMetricsRepositoryTest` 2 项：真 SQLite 小时分桶与完成率，`@Config(sdk=[26,34,35])` 三个系统版本各跑一遍），全套 **137 项全绿**。
- **验证**：AGP 8.6.1 + compileSdk 35 + JDK 21 编译通过；`lintDebug` 0 error；`assembleDebug` 出包。
- **Android Studio 预览**：`ui/agent/BriefRichPreview.kt` 提供浅色/深色/空态三个 `@Preview`，Design 面板直接看效果，不用装机。

## 1.0.2 (2026-11-05) — 采集恢复完全在 App 内完成
- 状态卡改为显示**真实绑定状态**（`NotifyCaptureService.isConnected`），不再拿历史 `connected_at` 冒充"在线"；断开时显示"监听已断开"并给出提示。
- 打开消息页时若发现未绑定：自动 `requestRebind`（400ms 后一次 + 1.5s 后复核），用户无需任何操作。
- 「立即重连」改为两次 `requestRebind`（间隔 1.2s/1.5s）并刷新真实状态，按钮显示"重连中…"；仍失败时提示去「通知使用权设置」关开一次。
- 覆盖安装/开机广播继续自动重绑；**不再需要 adb 或电脑**。
- 消息页可见时每 5 秒刷新一次状态与今日入库数，连上后状态会自己变绿。

## 1.0.1 (2026-11-05) — 修复覆盖安装后采集不到消息
- 根因：重装/覆盖安装后系统仍保留「通知使用权」授权，但**没有重新绑定** `NotifyCaptureService`，`dumpsys activity services` 里没有该服务，所有通知回调都不会发生（界面却显示"监听在线"，因为读的是历史 connected_at）。
- 修复：服务增加 `isConnected` 状态；`InfoAgentApp` 启动时、`BootReceiver` 收到 `MY_PACKAGE_REPLACED` 时，若未连接则 `requestRebind()` 自愈。
- 手动兜底：消息页「立即重连」仍可用；真机验证用 `adb shell cmd notification disallow_listener/allow_listener` 可强制重绑。

## 1.0.0 (2026-11-05) — 简报改版：一天一条时间轴 + 增量片段
- **数据模型 v3**：新增 `brief_slice`（biz_date/seq/trigger/from_ts/to_ts/payload_json/new_count/tokens/state/read_at）；`MIGRATION_2_3` 建表并回填 `agent_run` 历史（seq 按天编号，历史一律已读）；`agent_run` 保留只读暂不删。
- **生成逻辑**：新增 `BriefingPipeline.generateSlice(trigger)`——区间 =「上一条 OK 的 to_ts → now」，当天首条从 00:00 起；间隔 <5 分钟直接落 `SKIPPED(too_soon)` 不调模型；prompt 增加「上一条简报摘要」与 `continued` 指令；片段无论 OK/FAILED/SKIPPED 都落库。
- **定时/补跑**：`BriefingWorker` 改写 `brief_slice`，失败按状态机 retry，SKIPPED 终态；`catchUp` 仍按 `scheduled_run.pendingOverdue` 投递，worker 走增量生成。
- **页面重做**：删除「上午/下午/晚间/手动」分段按钮；改为日期头（前后一天）+ 片段列表（状态点/时间/触发方式/区间/新增数/未读）+ 折叠展开 + 失败重试 + 空态 + 「现在补一份」；默认展开最新一条，展开即标记已读。
- **深链**：简报通知带 `slice_id`/`biz_date`，点击进入时间轴并滚到该片段。
- **导出/导入**：`brief_slice` 入表清单（schema_version=2），按 id 覆盖导入。
- **测试**：`SlicePipelineTest`（首尾相接、间隔跳过不调模型）、`MigrationTest` 扩展 v2→v3 建表可读写；125 项全绿。
- 已知未做：P1 的日历选择器、P2 的继续项分区/全天总览；旧 `generate(window)` 仅保留给单测，业务不再调用。

## 0.9.4 (2026-11-05) — P0 回归修复：通知不再 10 秒消失
- **P0-1**：删除 `ephemeralIsland()`（`setTimeoutAfter(10s)`），该逻辑在单通知模式下会让提醒 10 秒后从状态栏消失；业务通知恢复默认生命周期。
- **P2-1**：`SystemIslandAdapter.isAvailable` 改为「非小米/OPPO/realme/一加」，Noop 兜底重新可达。
- **P2-2**：`catchup=true` 的补跑跳过自动整理，省 token。
- **P2-3**：`catchUp()` 只补最近 24 小时内的过期档期。
- 单测新增断言：提醒类通知 `timeoutAfter == 0`。
- 说明口径：岛仍是「系统通知 + 厂商 extras」，是否显示为岛/胶囊由系统决定；ColorOS 无真机验证记录。

## 0.9.3 (2026-11-05) — 复审修复：岛改为「装饰已有通知」
- **1.1–1.4**：`IslandAdapter` 改为 `decorate(ctx, builder, payload)`；删除各适配器的 dismiss / 独立 notify；`NotificationFactory` 暴露 `buildReminder/buildBriefing/buildAutoMemo`（返回 `Pair<id, Builder>`），三个调用点统一「build → decorate → notify 一次」。业务渠道复用 `key_time_reminder / briefing_push / auto_memo`，删除 `island_updates`。
- **1.5**：`setOngoing(true)` + Handler 8 秒 cancel 改为系统 `setTimeoutAfter(10s)`，进程被杀也由系统收起；不再产生僵尸常驻通知。
- **1.6**：新增 `NotificationSingleTest`，断言装饰后只 notify 1 次且渠道为业务渠道。
- **P1-1**：`loadWindow(markCached)`；生成完成后传 `false`，刚生成的结果不再显示"缓存结果"。
- **P1-2**：新增 `BriefingPipeline.previewStats()`，素材条数/估算 token 用实际会进 prompt 的 `PickedLines`，不再用「窗口全部消息 × 40」；UI 区分「窗口消息」与「实际素材」。
- **P1-3**：`BriefingScheduler.catchUp()` 在 App 启动与 BootReceiver 扫描 `pendingOverdue`，按过期档期投递一次性补跑。
- **P1-4**：纠正为单聊时同时把该会话历史 sender 归并回会话名（`resetSenders`），避免前缀又把群标记写回。
- **P2-1**：`island_test` 入口加 `BuildConfig.DEBUG` 限制。
- **P2-2/P2-3/P2-4**：渠道合并为 3 条、删死渠道；不再有第二套通知 ID；删掉 Live Updates 反射与 `POST_PROMOTED_NOTIFICATIONS`（targetSdk 35 下是空转）。
- 未做：P3-1 自绘兜底（与你「不要贴图」的要求冲突，保持纯系统通知）；P3-2 的 `Action.Builder(0)` 随装饰化一并移除。

## 0.9.2 (2026-11-05) — 系统通知版岛
- 删除悬浮窗与 `SYSTEM_ALERT_WINDOW`；`SystemIslandAdapter` 仅发系统通知，HyperOS/ColorOS 改为同一条通知带 extras。

## 0.9.1 (2026-11-05) — 岛改为系统通知（去掉悬浮窗贴图）
- 删除 `IslandOverlayController` / `OverlayAdapter` / `SYSTEM_ALERT_WINDOW` / 「优先系统岛」开关与悬浮窗授权入口。
- 新增 `SystemIslandAdapter`：只用系统通知；Android 16 上反射尝试 Live Updates（`setShortCriticalText`、`setRequestPromotedOngoing`、渠道 `setAllowPromotedOngoing`），系统支持则显示为状态栏胶囊/进度，否则就是普通高优先级横幅。
- HyperOS/ColorOS 适配器改为「同一条系统通知 + extras」，不再自绘；其它厂商直接走 SystemIslandAdapter。
- 通知 8 秒后自动取消；点击通知进对应页面；Manifest 增加 `POST_PROMOTED_NOTIFICATIONS`（低版本忽略）。
- 设置页改为「系统岛提示」：说明由系统决定形态，并提供「测试系统岛」按钮；新增 `island_test` 联调入口（adb 可触发）。
- 单测更新：其它厂商→system；去掉悬浮窗相关断言。

## 0.9.0 (2026-11-05) — 岛接入（E1–E5）
- **E1 抽象**：`IslandAdapter` / `IslandPayload` / `IslandAction` / `IslandCapability` / `IslandRouter`；业务只调 `IslandRouter.show()`，降级在各适配器内部。
- **E2 自绘兜底**：`IslandOverlayController`（WindowManager 悬浮窗，圆角胶囊、进度、最多 2 按钮、5.5s 自动消失、点击深链、同 key 覆盖）；**不用前台服务**，避免再申请 FGS 权限；无悬浮窗权限时自动只用系统通知。
- **E3 HyperOS**：`HyperOsAdapter`（xiaomi/redmi/poco && SDK≥33）写 `miui.focus.*` 候选 extras + 发通知；默认并行自绘兜底（无法可靠探测是否上岛）。
- **E4 ColorOS**：`ColorOsAdapter`（oppo/realme/oneplus）写 `com.oplus.capsule.*` 候选 extras，失败降级；仅保留最小实现。
- **E5 设置**：新增「岛提示」区：`优先系统岛` 开关（true=只发系统 extras，false=并行自绘）、`授权悬浮窗`、`测试岛提示`；文案明确「若系统支持则显示，否则用应用内浮层」。
- 接线：提醒（ReminderReceiver）、简报（BriefingWorker）、AI 待办（AutoMemoWorker）统一走 Router。
- 权限：仅恢复 `SYSTEM_ALERT_WINDOW`（悬浮窗兜底）；不引入 Xposed/LSPosed/root，不做 Hook。
- 单测新增：厂商路由选择、优先系统岛开关、载荷归一化（按钮≤2、进度裁剪）。

## 0.8.2 (2026-11-05) — 简报栏目真正区分 + 缓存统计修正
- 切换「上午/下午/晚间/手动」时加载**该栏目自己的窗口与简报**（当天该 window 的 run；没有则清空并提示），不再共用同一份。
- 新增栏目信息卡：窗口区间（如「上午 · 昨天 22:00 – 10:00」）、素材条数、是否已生成；进入时按当前时间自动选中栏目。
- 修复缓存加载时「本次素材」窗口/条数为空；历史简报也过 sanitize（丢弃空会话、`（null）` 要点的来源一并处理）。
- 要点渲染不再显示 `（null）`（模型把 null 写成字符串的情况）。

## 0.8.1 (2026-11-05) — 第三轮审查 A/B/C/D 组
- **A1** 简报素材改为**从最新往回取**（关注会话优先、每会话 6 条、全局 12k 字符上限），不再保住最旧一段。
- **A2** 简报时点校验：必须 上午<下午<晚间，且上午窗口 ≤16 小时；设置页实时显示「覆盖 昨日22:00–今日10:00（12 小时）」。
- **A3/A4** 关注会话进入缓存键；`lastTs` 移出缓存键（重复通知不再击穿缓存，内容/撤回仍失效）。
- **A5** 简报页新增「本次素材」卡片：窗口区间、消息条数、估算/实际 token、今日剩余次数与成本。
- **A6** 400 且错误体含 context/token 时直接失败并提示"素材过长"，不再三次全量重发。
- **B1** 新增 `MemoryWorker`（每晚 23:30 提炼记忆，共用 agent_lock）——"记忆"功能首次真正通电。
- **B2** 群聊判定再收紧：单批多前缀只算"疑似"（切 sender 不写 isGroup），需历史命中且并集≥2 或累计≥3 才标群；会话长按可手动「标记为单聊/群聊」纠错。
- **B3** 自动整理防抖改 `KEEP`：首次消息起 5 分钟内必跑，不再被后续消息无限重置。
- **B4** 阶段事件进入简报 prompt 与记忆提炼素材。
- **B5** 会话行改为 `INSERT OR IGNORE + UPDATE`，不再整行 REPLACE 重置 priority/muted。
- **C1** 冷启动/通知进入简报页会加载当天已有简报，不再显示"还没有今天的简报"。
- **C2** 移除流式原始 JSON 渲染与 O(n²) 拼接（生成时只显示骨架屏）。
- **C3** 删除"下面显示上一次成功简报"的假文案，失败卡片改为「重试」。
- **D1** 删除自绘岛残留：`SYSTEM_ALERT_WINDOW` / `FOREGROUND_SERVICE*` 权限与岛组件全部移除。
- **D2** 迁移测试升级：按导出的 schema 建 v1 库 + v2 identityHash，让 **Room 真正打开并校验迁移**。
- **D3** `BriefRun.permanent` 取代中文文案匹配。
- **D4** 清理 6 个零调用 DAO 方法；DEPLOY 记录 SHA256。
- 单测 **117 项全绿**。

## 0.8.0 (2026-11-05) — 第二轮审查 N/R 组 + 体验修正
- **N1 群聊判定回归**：不再依赖「会话表已标群」；证据 = 系统 `EXTRA_IS_GROUP_CONVERSATION`/MessagingStyle 多人 || 会话已标群 || 历史出现 **≥2 个**不同人名前缀 || 本次多行 ≥2 前缀。单个历史前缀不再判群（避免单聊误判），群标记「只升不降」。
- **N2 定时自取消**：`scheduleAll` 先比对「时点+时区指纹」，未变化用 `UPDATE`（不再取消即将执行的任务），只有设置变更/首次才 `CANCEL_AND_REENQUEUE`。
- **N3 停止误报**：`generate()` 单独 `catch (CancellationException)` 并重抛，主动停止不再显示“生成失败”。
- **R1 回收站可用**：设置页新增「回收站」入口（列出、恢复、清空），不再只进不出。
- **R2 迁移测试**：新增 `MigrationTest`（v1→v2 补 `feedback_sum` 并校验默认 0）。
- **R3 导出不占写锁**：`exportTo` 去掉外层写事务，分表读、事务外写文件。
- **R4 不必要重试**：简报「没素材/额度/未配置/锁占用」改为 `Result.success()`，仅网络/5xx 重试。
- **R5 空表接线**：会话长按可「关注（简报优先）」真正写 `watch_rule`；简报/自动整理调用写 `agent_trace`（成本/延迟审计）。
- **体验**：
  - 备忘时间输入改为**系统时间选择器**（不用手打冒号），设置页三个简报时点同样；
  - 简报生成中只显示骨架屏，不再刷出含 `null` 的原始 JSON；
  - **设置独立成一级页面**（抽屉第 4 项），不再挂在 Agent 第三个 Tab；
  - 简报窗口边界随时点配置走（`WindowBounds`），改时间后统计区间同步；
  - **每日必做顺延**：留档后原地保留并重置勾选，不再隔天消失；
  - 新增**阶段事件（STAGE）**栏目：跨天保留、不参与日清，只能手动编辑/删除，可拖动排序；
  - 移除自绘悬浮岛（贴图观感差、后台还起不来），提醒/简报统一用系统高优先级通知横幅。
- 单测新增：群聊精度、阶段事件、日顺延、迁移、时间窗。

## 0.7.3 (2026-11-04) — 继续完善（交互/检索/防护）
- 消息流 **分页**：首次 300 条，点「加载更早的消息」每次 +300（上限 3000），不再只有 300 条。
- 导入 **大小守卫**：备份 >12MB 直接提示，避免全量读入内存 OOM。
- 简报支持 **复制** 与 **重新生成（跳过缓存）**；`BriefingPipeline.generate(force=true)`。
- 设置页新增 **关于 / 版本 / 隐私说明**（只存本机、Key 加密、导出不含 Key 等 5 条）。
- `testOptions.isReturnDefaultValues` 改为 **false**（D5：不再用默认返回值掩盖未接线）。
- 新增回归：A4 导入 id 映射、A1 产出清洗、强制忽略缓存。
- 单测 **105 项全绿**。

## 0.7.2 (2026-11-04) — 代码审查 A/B/C/D 组修复（待整套复核后出包）
- **A1** 简报产出后置清洗 `sanitize()` 真正接上（缓存命中路径也清洗）。
- **A2** `parseAutoMemo` 缺 `items` 改 **Failed**；失败批次不写 `maxMsgId`、不推进水位。
- **A3** 失败 3 次进 **死信** 并推进水位；水位查询由「按时间戳」改 **按消息 id**（`messagesAfterId`），修复队头永久阻塞。
- **A5** 只在 **已知群聊** 时按「发送者: 内容」切分；单聊「会议地点：A 座」「https://…」不再误判。
- **A6** `dedup_key` 加 **分钟桶**，同一句话隔分钟不再被吞（同分钟重复通知仍去重）。
- **A7** `memory_fact.feedback_sum` 新列 + Room v1→v2 迁移，👍👎 不再被合并抹掉。
- **A8** 简报 `expected_at` 改计划时点，`DEGRADED` 可真实出现；`scheduled_run` 接线；定时策略 `CANCEL_AND_REENQUEUE`。
- **A9** 备忘页 `today` 改 StateFlow + 回前台信号（`DayTicker`），跨零点自动刷新归档。
- **A10** 导出改 **流式写文件**（`exportTo(OutputStream)`），版本号取 `BuildConfig.VERSION_NAME`。
- **B1** 消息/备忘删除接 **回收站**；归档 Worker 清理过期回收站。
- **B2** `agent_lock` 补租约条件；`AgentLockGuard` 接入自动整理与简报 Worker。
- **B3** 简报 👍👎 真正写入 `brief_feedback`；记忆合并改用真实反馈行构造提示词。
- **B4** 三段简报时点可配置（设置页「简报时间」+ `BriefingPrefs`），保存后立即重排。
- **B5** 后台启岛失败回退 300ms 精确闹钟 → `IslandAlarmReceiver` 再起前台服务。
- **B6** 抽屉「设置」跳转 Agent 设置页（`AgentTabs`）。
- **B7** 通知深链 `open=agent/memo/messages` 落对应页（含 `onNewIntent`）。
- **B8** 临时事件超 30 天归档；**B9** `upgradeToDaily` 同步 `cycle_date`。
- **C1** 通知回调 try/catch + 协程异常兜底；**C2** 提醒/开机去 `runBlocking`；**C3** 简报读素材异常落 error、`generate` 必解 running；**C4** 共享 OkHttp、取消走协程；**C5** 半截流不回退；**C6** 仅 429/5xx 退避重试；**C7** endpoint 去重拼接 + 400 降级；**C8** 日志去正文；**C9** 冷启动兜底。
- **C10** 检索合并 FTS + LIKE（单字/跨词可搜）；**C11** 会话条数改 SQL 聚合。
- **D4** 设置页明示「导入为合并，不清空本地」。
- 单测：103 项（新增 B4 解析、A2/A3/A6/A7 回归）。

## 0.7.1 (2026-11-04) — 交付前 UI 收口
- 消息页整体重做：采集状态卡（在线/断开/今日入库/最近事件/重连）、头像色块、今日条数与「今日要点」行、消息流日期分隔、收发气泡（不对称圆角、类型徽标、来源标注）、空态与搜索空态、列表项动画。
- 备忘页整体重做：渐变「今日完成」进度卡（百分比 + 动画）、拖动手柄实时排序（越 64dp 立即换位）、勾选颜色/缩放动效、AI 渐变徽标、来源芯片、列表项动画。
- Agent 页：渐变简报头卡（要点/必做/待办/推荐四指标）、生成中骨架屏、时间线圆点与连接线、简报内容淡入展开、无简报时的引导卡片。
- 页面切换动效：抽屉三页 `AnimatedContent` 淡入 + 横向位移（220–260ms）。
- 版本号升至 0.7.0 / versionCode 7。
- 95 项单测全绿；release 签名包重新构建。

## 0.7.0 (2026-11-04) — 真机问题修复批次
- **采集断联**：微信/QQ 折叠摘要不再整条跳过（原来会丢消息）；服务记录连接/入库时间；`onListenerDisconnected` 触发重绑；新增 `CaptureWatchdogWorker`（15 分钟巡检，超 20 分钟未连接即 `requestRebind` 自愈）；消息页新增「采集状态卡」（在线/断开、今日入库、最近事件、一键重连）。
- **群名被当正文**：解析器处理「标题即 sender: content」、剥离「群名: 」前缀、丢弃整行等于会话名的情况。
- **简报垃圾消息**：新增 `NoiseFilter`（广告/砍价/接龙/纯表情/纯链接/营销群名）；流水线按会话限 6 条、关注会话优先；提示词改 `[#id] {conv|sender|time} 正文` 结构化格式并加价值约束；产出后置清洗（要点==会话名/过短/复述群名丢弃）。
- **提醒不响**：提醒从 WorkManager 改为 **AlarmManager 精确闹钟** + `ReminderReceiver`；无精确权限时退化 `setAndAllowWhileIdle`；设置页显示精确闹钟状态与入口。
- **灵动岛**：新增自绘悬浮岛 `IslandOverlayService`（悬浮窗权限 + 胶囊 UI + 淡入淡出 + 点击进 App），由提醒/简报/AI 待办触发；设置页新增「灵动岛与提醒」开关、授权入口与「测试一下」。
- **UI/动效**：抽屉页面切换改 `AnimatedContent`（淡入+横向位移 220–260ms）；会话列表展示「今日要点」。
- 已知：测试 JVM 偶发原生崩溃（`app/hs_err_pid6304.log`），重跑即绿，待观察。

## 0.6.0 (2026-11-04) — 阶段 9 打磨 + 阶段 10 出包
- 首启向导 4 步（欢迎/通知使用权/API/完成），完成标记落 DataStore，之后不再出现。
- 设置页接通「导出备份 / 导入恢复」（SAF 文件选择 + ExportService/ImportService，A04 全链路可点）。
- Release 签名：keystore `<你的 keystore 路径>`（口令在 local.properties，不提交）；`assembleRelease` 出签名包 12.46 MB。
- 真机验收清单：`docs/ACCEPTANCE.md`（33 条，含已知未实现项）。
- 遗留（记录在验收清单）：拖拽排序、岛实验室、倒计时胶囊、P1 扩展未做。

## 0.5.0 (2026-11-04) — 阶段 6/7/8 自动整理 · 记忆 · 调度与岛
- 阶段 6：`AutoMemoPipeline`（未处理消息 ≤20 批、batch_hash 幂等、source_msg_ids → memo_source 多来源回跳、标题规范化 7 天去重、TEMP/AI/来源前三标）+ `AutoMemoWorker`（5 分钟防抖 REPLACE）+ 轻量通知。
- 阶段 7：`MemoryMath` 固定公式（50+8·log2(1+ev)+Σfb−2·days，夹紧 0–100）、`MemoryNormalizer`（同义词表归一）、`MemoryPipeline`（幂等合并/证据累计/DISMISSED 冻结与复活门槛）、记忆 Tab（事实列表/置信条/编辑/停用）、推荐 👍👎 回写记忆。
- 阶段 8：通知渠道 5 类；`NotificationFactory`（持久通知 ID D08、deep link、HyperOS/ColorOS OEM extras 守卫回退、失败静默）；`BriefingScheduler`（10:00/13:30/22:00，nextTrigger 纯函数）+ `BriefingWorker`（自动整理→简报→推送，±15 分钟标 DEGRADED 显示补发）；`ReminderScheduler`/`ReminderWorker`（备忘时间提醒）；`BootReceiver` 重建；Android 13+ 通知权限请求。
- 测试：93 项单测全绿。

## 0.4.0 (2026-11-04) — 阶段 5 Agent 核心
- 契约：`assets/contracts/{brief,auto_memo,memory,followup}_v1.schema.json`（逐字段类型/枚举/可空/最大长度/必填）。
- 解析：`SafeParser` 容错提取 JSON、必填校验、非法枚举丢弃并记 warnings；`business` 校验留给调用方。
- 缓存：`CanonicalHasher.inputHash`（含 dedup_key/content hash/recalled/last_ts，D04）与 `batchHash`。
- 预算：`BudgetGuard`（自动整理 8 / 简报 3 / 记忆 2 / 追问 8k token / 手动 10 次，落 budget_counter 跨进程持久）。
- 客户端：`OpenAiCompatibleClient`（OkHttp SSE、空 data 帧丢弃、60s 超时、IOException 重试 1 次、URL 安全校验 §6）。
- 流水线：`BriefingPipeline`（三段窗口定义、缓存命中、预算拦截、错误映射、stale 降级、原文落库）。
- UI：Agent 页三 Tab（简报/记忆占位/设置），设置含接口地址/模型/Key（Keystore 加密）/温度/权限状态。
- 69 项单测全绿。

## 0.3.0 (2026-11-04) — 阶段 3/4 采集与备忘
- 阶段 3-3：消息页 UI（会话列表/消息流/中文搜索/长按转备忘·复制·删除/手动导入弹层/权限横幅），接入抽屉首页。
- 阶段 4：备忘页 UI（每日必做 + 临时事件双区、勾选、编辑弹层带可选时间、上移/下移、升级为必做、AI 徽标与来源芯片）+ MemoRepository + 每日 00:05 ArchiveWorker（WorkManager 未初始化时静默跳过，开屏惰性归档兜底）。
- 说明：排序当前提供「上移/下移」菜单；拖拽手势留到阶段 9 打磨（计划 §5.7 动效谱系）。已记录为偏差。
- 45 项单测全绿，APK 出包。

## 0.2.0 (2026-11-04) — 阶段 3 采集层（进行中）
- 阶段 2 闭环验收：24 表 DDL + FTS 中文检索 + 去重（D06）+ 导出/导入恢复（A04）+ 回收站（D40）+ 唯一约束核对（D01）；44 项单测全绿，APK 出包。
- 阶段 3-1：通知解析器 NotificationParser（微信/QQ、群聊前缀、撤回候选、折叠占位、媒体类型映射，§8.8）+ ImportParser（手动导入）；9+3 项解析单测通过。
- 阶段 3-2：NotifyCaptureService（静默入库、撤回 2 分钟窗匹配、折叠占位 D48）、NotificationAccess 权限引导、Manifest 声明（BIND_NOTIFICATION_LISTENER_SERVICE）。编译与全量测试通过。
- 待办：阶段 3-3 消息页 UI（会话列表/消息流/搜索/长按操作/导入入口）。

## 0.1.0 (2026-11-04) — 阶段 0/1 环境与脚手架
- 批准并落盘 v6.1 计划（docs/PLAN-v6.1.md）。
- 阶段 0 工具链：Temurin JDK 17.0.21（<JDK_HOME>）+ Gradle 8.9（本地分发包 <本地 Gradle 分发包目录>）；SDK=android-35；`android.overridePathCheck=true`（中文工作区路径）。
- 工程骨架：Gradle Kotlin DSL + version catalog、Compose M3、Room/KSP、DataStore、Security-Crypto、WorkManager；三页抽屉骨架 + 主题 token。
- 阶段 2 进行中：24 表 Room 实体（@ColumnInfo 蛇形列名=§7 DDL）、五大 DAO、MessageFtsStore（应用层 bigram 写入，P0-1）、DedupKeys/DayBoundary、P2-19 资产（time_patterns/memory_synonyms/qq_parse_cases）、JVM+Robolectric 单测基建。
- 有意延迟（随对应阶段随类声明，避免空类占位）：NotificationListener / Worker / 前台服务等组件声明。
- 图标暂用 vector drawable（阶段 9 更换正式图标）。



















