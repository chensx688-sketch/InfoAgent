# 真机部署记录

## 设备

| 项 | 值 |
|---|---|
| 厂商 / 型号 | Xiaomi / 22127RK46C（Redmi K60，代号 socrates） |
| 系统 | HyperOS 3.0.304.0.WMKCNXM / Android 16 |
| adb 序列号 | a846839e |

## 安装

```powershell
$adb = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
& $adb install -r "D:\InfoAgent\app\build\outputs\apk\release\app-release.apk"
# 结果：Success；包名 com.infoagent，versionCode=1，targetSdk=35
```

## 已配置的权限（adb 预置）

| 权限 | 状态 | 命令 |
|---|---|---|
| POST_NOTIFICATIONS | allow | `pm grant com.infoagent android.permission.POST_NOTIFICATIONS` |
| 通知使用权 | 已登记且系统已绑定（live listener） | `settings put secure enabled_notification_listeners <原值>:com.infoagent/com.infoagent.capture.NotifyCaptureService` |
| 电池优化白名单 | 已在白名单 | `dumpsys deviceidle whitelist +com.infoagent` |
| 精确闹钟 | 已尝试 allow（`appops set com.infoagent SCHEDULE_EXACT_ALARM allow`） | — |
| HyperOS 自启动 | **无法经 adb 设置**（系统无该 appops），需手动：设置 → 应用设置 → 信息小agent → 自启动/后台运行 | — |

## 验证命令

```powershell
& $adb shell dumpsys notification | Select-String "live notification listener"
& $adb shell dumpsys activity services com.infoagent
& $adb shell appops get com.infoagent POST_NOTIFICATION
& $adb shell dumpsys deviceidle whitelist | Select-String com.infoagent
& $adb exec-out screencap -p > screenshot.png
```

## 当前状态（2026-11-27，1.4.6）

- 版本：以仓库 `app/build.gradle.kts` 为准（当前 `versionName=1.6.4` / `versionCode=42`）
- 构建产物：由 CI 或本地 `./gradlew assembleRelease` 生成；**不在此固定 SHA**，避免文档与代码漂移
- 本版重点：DB v6（记忆只增 + 时间有效性）、简报增量片段、外部信息（天气/搜索）与错误码、采集保活
- 仓库：https://github.com/chensx688-sketch/InfoAgent
- 单测：242 项全绿（CI 每次 push 校验）
- 说明：签名证书与 keystore 只在本机，不入库；发布包请以 CI/本地构建结果为准

## 历史记录（0.9.4）

- SHA256 `A071F9223B2CA3DFA401A700B065DE766AEC64A6BB46CC6EB11CA2A273BCEEA5`（已废弃，仅追溯）

## 历史记录（0.9.3）

- SHA256 `A8B794AC19DD2911E9A4A05C59489A03427626AFD0CAB83183437067262F0580`（已废弃，仅追溯）

## 历史记录（0.9.2）

- SHA256 `200ADDDA3493A08277093795C781A7CCE94C8DA52B00ED3A4614E51FC38F02CB`（已废弃，仅追溯）

## 历史记录（0.9.0）

- SHA256 `AE185CFC954FB286DC7B46E9DE38675905C04056E82FF47ED016F223AB1CA6B2`（已废弃，仅追溯）

## 历史记录（0.8.2）

- SHA256 `E21E77D96A276D9DDF4BC63A6C0C4BF26858D4BF98F62F6B55F755194D1B8DB5`（已废弃，仅追溯）

## 历史记录（0.7.3，已废弃）

- 旧包 SHA256：`C0080FB910F4E569…`（12.52 MB）
- 该记录与后续 0.8.0 不一致，仅作追溯。

## 历史记录（0.7.0，已废弃）

- 旧包 SHA256：`27989B9F1A90E206F397771E9B3F9AED0793585DF0C7A94AF4EFB05530134D0A`
- 该记录与后续 0.7.1/0.7.2 的包不一致，保留仅作追溯。

## 待用户完成

1. 向导第 3 步填接口地址、模型名、API Key → 保存并继续 → 开始使用。
2. HyperOS 手动开启「自启动」与「后台无限制」（否则三段定时可能被系统冻结）。
3. 用微信给自己发一条消息，检查「消息」页是否出现该会话。











