# InfoAgent 整体 UI 改版验收基线

基线：1.10.6 / code 57，`f919951`。Windows 基线报告 373 项测试通过；此数字不等于新界面或真机通过。HTML 是页面结构参考：今日、消息、简报三个根页；今日有明显的「+」及全部备忘；长期记忆在简报内；设置独立。9.36 秒视频是交互下限：来回滑时页面跟手位移，只有移动胶囊下方的背景局部折射、静态轨道保持轻且中性；不是给整个导航栏涂一层模糊。

| 路径 | 数据与现有能力不可丢 | 通过标准 / 既有自动证据 |
| --- | --- | --- |
| 今日 → 添加/全部备忘 → 完成/撤销 | `TodayScreen/TodayViewModel` 的今日待办、临期提醒、待回复、值得看仍分明；`MemosScreen/MemosViewModel → MemoRepository → ReminderScheduler` 负责编辑、完成、排序、提醒；收录记录继续可查。 | 首屏能发现手动添加；在今日创建带截止时间的任务，编辑、完成、撤销，在全部备忘和今日看到一致状态；末项能滚出底栏遮挡。`MemoRolloverTest`、`RefFocusBuilderTest`。 |
| 消息 → 搜索/会话 → 原文 → 备忘 | `NotifyCaptureService → NotificationParser → MessageRepository/Room`；`MessagesScreen/MessagesViewModel` 手动粘贴、搜索、会话、置顶/关注/分组、复制、转备忘、删除反馈。 | 用合成导入或离线粘贴测试，从列表和搜索都能到原文，转备忘后仍能回原文；返回保留查询；无权限、断开、空列表、搜索无结果和失败是不同状态。`NotificationParserTest`、`MessageRepositoryTest`、`MessageTranscriptTest`、`MessagePagingTest`、`DeleteFeedbackTest`。 |
| 简报 → 原文/重试 → 长期记忆 | `AgentScreen/BriefingPipeline` 的历史、生成、重试和来源；`MemoryTab/MemoryDao` 的新增、编辑、停用；`AppNavHost` 保留 `agent?sliceId=…` 通知深链。 | 离线用历史简报/替代模型检查来源、日期和深链返回；失败显示可操作重试；新增、修改、停用一条偏好，刷新后状态一致。`BriefingPipelineTest`、`MemoryPipelineTest`、`BriefingWorkerSlotTest`。 |
| 设置 → 权限/计划/备份/回收站 | `SettingsScreen` 仍能到采集授权、模型、提示词、简报时间、提醒、失败重试、备份和回收站；`BriefingPrefs` 存计划，`ExportService/ImportService` 与 Room 是备份/回收结果依据。 | 权限被拒不冒充正常；错误计划不保存；合成库验证导出、冲突导入不覆写本地、删除后可恢复。清空与永久删除仍单独确认。`CaptureBootstrapTest`、`BriefingPrefsPersistenceTest`、`ExportImportTest`、`MigrationChainTest`。 |
| 三根页、视觉与可达性 | `AppNavHost` 负责根页与独立设置；标签/图标在折射层之上，不把备忘独立成第四根页。 | 三根页往返与有效松手仅切页一次；拖出/取消留在原页，点按和系统返回仍可用。浅/深色均在真实列表文字经过底栏时检视；深色中性、文字可读；系统关闭动画时不跟手拉页、不弹跳但正常切换。`DesignSystemUiTest`、`DockGlassVisualTest`。 |

**执行次序**：① 首页手动加任务、编辑/完成/撤销；② 用内存假数据验证消息搜索、转备忘及找回原文，逐个检查拒绝授权/断开/失败；③ 假简报验证时间线、来源和重试，再新增/停用记忆；④ 独立临时库验证设置、备份和回收；⑤ 浅/深色各跑一次双向拖动、取消、底栏滚动及关闭动画。只用合成数据、替代模型和离线测试；不要读取真实通知/数据库、发送消息或调用付费模型。以上是新改动的验收入口，不是已执行结果。Android 16 上真实通知/系统闹钟、GPU 局部折射、双向动画流畅度和屏幕阅读器手势仍需设备验收；自动/示意渲染不替代视频对照。
