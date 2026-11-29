# OTA 更新说明

应用自带一套「GitHub Release + 静态清单」的自更新链路，不依赖应用商店。整条链路只做四件事：
**读清单 → 比对版本 → 下载并校验 → 交给系统安装器**。没有任何静默安装。

```
cloud/update.json  (raw / jsDelivr / 加速前缀 三源回退)
        │  读出 versionCode / apkUrls / sha256
        ▼
每日 CloudWorker（默认开）  ──有新版本──▶  通知「InfoAgent 有新版本 1.6.5」
        │                                        │ 点通知 → 设置页更新段
        ▼                                        ▼
手动「检查更新」 ──▶ 下载（直连失败自动换镜像、支持断点续传）
                         │
                         ├─ SHA-256 与清单不符 → 丢弃
                         ├─ 签名与已装应用不一致 → 拒绝
                         ├─ 包名不一致 / 版本号没变大 → 拒绝
                         ▼
                   系统安装器（用户手动确认）
```

## 一、为什么这样设计

| 选择 | 原因 |
|---|---|
| 静态 JSON 清单，不用商店 | 个人项目没有上架渠道；清单放仓库，改版本只改一个文件 |
| 清单三级源回退 | 国内网络下 `raw.githubusercontent.com` 经常连不上，jsDelivr 一般可达，再兜底加速前缀 |
| APK 多地址 + 断点续传 | GitHub release 资产（13MB）在移动网络下经常断；三四个镜像 + Range 续传能把失败率压下来 |
| 校验 SHA-256 | 镜像不可信：任何镜像都能改包，哈希对上才说明和发布者一致 |
| 校验签名 = **已安装应用的证书** | 系统本来也只允许同签名覆盖安装；用「已装应用」比对，换机器/自建 keystore 的 fork 也能升级（写死哈希会在这天全线失灵） |
| 校验包名 & versionCode | 清单写错时给出「清单版本号未高于当前」的明确报错，而不是系统那句含糊的「应用未安装」 |
| 不做静默安装 | Android 强制要求用户确认；能做的只是把正确的包送到安装器 |

## 二、发布一版（唯一需要做的事）

> **当前状态：未发布**。`v1.6.5` 的 GitHub Release 已按要求撤下，`cloud/update.json` 回到 1.6.4。
> 签名产物保存在本机（不在仓库、不在 Release 页），发布方式待定，见文末「分发策略」。
>
> 签名 keystore 只留在本机与仓库 Secrets 中，**不进仓库**；它是这个应用的唯一身份，
> 丢了这个文件就再也发不出能覆盖安装的更新，务必自行离线备份。

```bash
# 1) 改版本号：app/build.gradle.kts 里 versionCode +1、versionName 改成新版本
# 2) 打 tag 并推送
git tag -a v1.6.6 -m "1.6.6：……"
git push origin v1.6.6
```

`.github/workflows/release.yml` 会自动：

1. 用 `RELEASE_KEYSTORE_B64` 还原签名 keystore，跑 `testDebugUnitTest`；
2. 出 `assembleRelease`，算 SHA-256，并把签名指纹打到日志（方便和已装版本核对）；
3. 建/更新 GitHub Release，上传 `app-release.apk`；
4. 把 `versionCode / versionName / sha256 / apkUrls` 写回 `cloud/update.json` 并提交到 `main`。

**需要先在仓库 Secrets 里配 4 个值**（`Settings → Secrets and variables → Actions`）：
（2026-11-29 已由脚本写入本仓库，见下文「签名变更」）

| Secret | 含义 |
|---|---|
| `RELEASE_KEYSTORE_B64` | release keystore 的 base64（`certutil -f -encodehex x.jks - | ...` 或 `base64 -w0 x.jks`） |
| `RELEASE_STORE_PASSWORD` | keystore 口令 |
| `RELEASE_KEY_ALIAS` | key alias（当前发布证书 CN=InfoAgent） |
| `RELEASE_KEY_PASSWORD` | key 口令 |

> 签名必须与已装版本一致。
> **v1.6.4 及更早**（`a24eaec3…de31`，CN=InfoAgent / L=Shanghai）的私钥不在这台机器上，无法再用；
> 本机现有 keystore 是另一把（CN=InfoAgent / L=Beijing，证书 SHA-256 `8fbd8df7…b35f`），
> 已写入仓库 Actions Secrets，之后每一版都由它签名。
> 因此下次真正发布时，1.6.4 升上去**需要卸载重装一次**（系统不允许跨签名覆盖安装）：
> 设置页「导出备份」→ 卸载 → 装新版 → 「导入备份」。清单里的 `keyChange: true` 就是这一版的标记，
> 迁移完成后把它删掉即可。

## 三、客户端怎么用

`设置 → 云端更新与状态`：

- **每天自动检查更新**（默认开）：只读一个静态 JSON，不上报任何东西；有新版发通知。
- 清单地址留空 → 用内置三源回退；填了自定义地址 → 只试那一个（自建分发用）。
- 「检查更新」→ 有新版本显示「下载并安装 1.6.5」；下载完自动拉起安装器。
- 已下载且校验过的包会保留，显示「安装已下载的 1.6.5」，切页/重启不用重下。
- 首次安装需要允许「安装未知应用」（`REQUEST_INSTALL_PACKAGES`，`AndroidManifest.xml` 已声明）；
  未授权时按钮会跳到系统设置页，回来再点一次即可。
- 下载校验时若发现**签名与已装应用不一致**，会明确报出两边的证书前 12 位，并给出
  「导出备份 → 卸载 → 打开下载页 → 导入备份」的一次性迁移步骤（`SignatureChangedException`）。

## 四、失败时怎么判断卡在哪

| 提示 | 含义 / 处理 |
|---|---|
| `host: HTTP 404` | 清单或 APK 地址不存在（tag 没发布 / 资产名不对） |
| `清单格式不对（versionCode/versionName/apkUrl(s)/sha256）` | JSON 少字段；`sha256` 必须是 64 位小写十六进制，地址必须 https |
| `APK 校验失败（SHA-256 不一致）` | 下载被截断或被镜像替换 → 重试；持续失败说明清单里的哈希和资产不匹配（流水线没更新清单） |
| `APK 签名与当前应用不一致` | 换过 keystore / 装了别人签名的包 |
| `清单版本号未高于当前（43 ≤ 43）` | 清单里的 versionCode 没涨，系统也会拒绝覆盖安装 |
| `需要允许「安装未知应用」` | 系统权限，去设置授权一次即可 |
| `新版本 1.6.5 需要 Android 35+` | 清单 `minSdk` 高于本机（`Unsupported` 分支，不下载、不反复提示） |

## 五、自测清单（真机）

1. `设置 → 检查更新`：当前 43，清单 42 → 应显示「已是最新版本」；
2. 手工把 `cloud/update.json` 的 `versionCode` 改成 44（指向已发布的资产）→ 显示「发现 1.6.5」；
3. 断网状态下点检查 → 应报清单请求失败，而不是崩溃；
4. 下载中断（切飞行模式再恢复）→ 重新点下载应从断点继续（进度不回 0）；
5. 改一个字节再下载 → SHA 校验失败并丢弃，**不会**进安装器；
6. 装好后锁屏等提醒 → 确认升级没有把提醒渠道/精确闹钟搞坏（见 `docs/CHECK-1.6.4-ANSWER.md`）。
## 六、分发策略（待定，2026-11-29）

要求：**不要把安装包放到公网可随便下的地方**。可选方案（选定后我照着改）：

| 方案 | 效果 | 要改什么 |
|---|---|---|
| A. 仓库转私有 | 代码 + Release 都不公开 | 改成私有后 raw 清单会 401，OTA 需要带 token 访问（App 里加只读 token，或改用私有 Gist） |
| B. 只留本机分发 | 公网零暴露 | 删掉 `cloud/update.json` 的地址、关掉自动检查；只手动传 APK 给用户 |
| C. 保持现状 | 已有 v1.6.0–1.6.4 一直公开 | 不改代码，仅重新发布 1.6.5 |
| D. 先清历史 | 连已公开的 5 个 Release 一起撤 | 删 Release（tag 可留）；已下载过的无法回收 |
## 七、私有仓库模式（当前策略）

仓库协作者只有两个人（owner + 一位朋友），因此：

1. **仓库必须转私有**：Settings → 底部 Danger Zone → Change visibility → Make private。
   这一步只有 owner（chensx688-sketch）能做；本机登录的是协作者账号（write 权限），API 改可见性会返回 404。
2. 转私有后：代码、Release、APK 只有两个登录账号能看到；匿名访问 github.com/<repo> 与
   aw.githubusercontent.com/... 都变 404。
3. 客户端要读私有内容，必须在 设置 → 云端更新与状态 → 更新令牌 里填一个**只读**令牌
   （fine-grained PAT，仅 Contents: Read-only，只授权这一个仓库）。填了之后：
   - 清单只走直连 aw.githubusercontent.com（jsDelivr / 加速前缀读不到私有仓库，已自动跳过）；
   - 下载 APK 时带 Authorization，302 跳到对象存储时自动**摘掉**令牌（否则 S3 会判签名不匹配）。
4. 令牌存 EncryptedSharedPreferences，不进导出/备份；换设备需重新填一次。
5. 两人的令牌各自生成，不要互相传 —— 谁泄露就单独 revoke。

> 如果以后想恢复「公开可下载」，把仓库改回 public 即可，客户端代码不用动（会自动回退到三源 + 镜像）。