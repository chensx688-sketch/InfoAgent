# 发版说明

这份文档回答三件事：**谁能发、怎么发、发之前必须确认什么。**

---

## 一、为什么"不是谁都能发"

发一个**别人能覆盖安装**的包，需要同时满足三个条件：

| 条件 | 谁有 | 说明 |
|---|---|---|
| 仓库写权限 | 维护者 / Collaborator | 推代码、建 Release |
| **签名 keystore** | 只有持有者 | 没有它，`assembleRelease` 出的是**未签名包**，装不上 |
| Release 发布权限 | 写权限即可 | 上传 APK、建 tag |

关键在第二条。Android 的规则是：

> 同一个包名，新包必须用**同一个 keystore** 签名，否则系统拒绝覆盖安装
> （`INSTALL_FAILED_UPDATE_INCOMPATIBLE`）。

所以：

- 用别人的 keystore 签 → 装不上（除非卸载重装，数据全丢）；
- 用新生成的 keystore 签 → 同样装不上；
- **keystore 一旦更换，所有老用户都必须卸载重装** —— 它是不可轮换的。

项目里对应的判断：

```kotlin
val hasReleaseKeystore = releaseStore != null && file(releaseStore).exists()
if (hasReleaseKeystore) signingConfig = signingConfigs.getByName("release")
```

---

## 二、两条发版路径

### 路径 A：本机发版（持有 keystore 的人）

```powershell
# 在项目根目录
.\scripts\release.ps1 -Notes "本次改了什么"
```

脚本会依次：跑单测 → `assembleRelease` → `apksigner verify` 校验签名 →
算 SHA-256 → 重写 `cloud/update.json` → 打印后续手动步骤。

然后手动做两件事：

1. 建 Release 并上传 APK：
   `https://github.com/chensx688-sketch/InfoAgent/releases/new?tag=v<版本号>`
2. 提交清单：
   ```bash
   git add cloud/update.json
   git commit -m "chore(release): manifest for v<版本号>"
   git push
   ```

**顺序很重要**：先让 Release 资产可访问，再推 `update.json`，
否则客户端拿到清单去下载会 404。

### 路径 B：CI 发版（推荐，谁都能发）

`.github/workflows/release.yml` 已经就位。配置一次 Secrets 之后，
任何人点一下 **Actions → Release → Run workflow** 就能发版，私钥不会离开 CI。

需要的 Secrets（Settings → Secrets and variables → Actions）：

| Secret | 值 |
|---|---|
| `KEYSTORE_BASE64` | keystore 的 base64 单行文本 |
| `KEYSTORE_PASSWORD` | storePassword |
| `KEY_ALIAS` | keyAlias |
| `KEY_PASSWORD` | keyPassword |

生成 `KEYSTORE_BASE64`（在有 keystore 的机器上执行一次）：

```powershell
[Convert]::ToBase64String([IO.File]::ReadAllBytes("C:\path\to\release.jks")) | Set-Clipboard
```

CI 会做：解码 keystore → 配置签名 → 单测 → `assembleRelease` → `apksigner verify`
→ 算 SHA-256 → 重写 `cloud/update.json` → 提交回 main → 建 tag + Release 上传 APK。

> 注意：如果 `main` 开了分支保护，最后那步 `git push` 会被拒。
> 两种处理：给 bot 开绕过，或把清单更新改成本地手动提交（把 workflow 里
> `Commit manifest back to main` 那步删掉）。

---

## 三、发版前检查清单

- [ ] `versionCode` 已递增（不能相同，也不能变小）
- [ ] `versionName` 与 `CHANGELOG.md` 顶部一致
- [ ] `./gradlew testDebugUnitTest` 全绿
- [ ] `app/schemas` 有改动就一起提交（CI 会拦：schema 没提交 = 迁移校验关闭）
- [ ] 产物是**已签名**的（`apksigner verify` 通过，文件名是 `app-release.apk` 而不是 `-unsigned`）
- [ ] `cloud/update.json` 的 `versionCode` / `versionName` / `sha256` 与实际包一致
- [ ] `apkUrl` 指向真实存在的 Release 资产
- [ ] 装一次新包，确认能覆盖安装且数据还在
- [ ] 提醒类功能在锁屏下仍能弹出（发版前真机验一次）

---

## 四、常见失败与原因

| 现象 | 原因 |
|---|---|
| 手机提示"应用未安装" / 解析包错误 | 出的是未签名包（没配 keystore） |
| 提示"签名不一致，无法安装" | 用了别的 keystore 签 |
| 客户端"检查更新失败" | `update.json` 不可达，或字段格式不对 |
| 下载后校验失败 | `sha256` 与 APK 不一致（换了包没更新清单） |
| 点更新没反应 | `versionCode` 没大于当前版本 |
| CI 在 `git push` 那步失败 | `main` 有分支保护 |

---

## 五、安全底线

- `local.properties`、`*.jks`、`*.keystore` 已在 `.gitignore` 里，**永远不要提交**；
- keystore 只通过加密渠道传递，不要走公开网盘、不要走群文件；
- OTA 客户端只校验 SHA-256 + 签名一致，**签名对了就放行**——
  所以拿到 keystore 等于拿到"官方发布权"；
- 如果走 CI，Secret 一旦写入就不要再回显；怀疑泄露时，
  应立刻停用发布流程并评估是否需要迁移包名（因为 keystore 无法轮换）。