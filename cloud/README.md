# 云端更新与状态

应用内「设置 → 云端更新与状态」读取本目录的 `update.json`，下载 GitHub Release 里的 APK，
校验 SHA-256 与签名后拉起系统安装器（不做静默安装）。

## 发新版流程

1. 改 `versionCode` / `versionName`，构建 release APK；
2. `gh release create vX.Y.Z app-release.apk ...` 上传资产；
3. 更新本文件：`versionCode`、`versionName`、`apkUrl`、`sha256`、`notes`；
4. 提交到 `main`（默认清单地址就是本文件的 raw 链接）。

## 网络说明

默认清单：`https://raw.githubusercontent.com/chensx688-sketch/InfoAgent/main/cloud/update.json`。
如果手机访问 GitHub 不稳，可在设置页把清单地址换成任意 HTTPS 镜像；`apkUrl` 也支持任意 HTTPS 地址，
下载后会强制校验清单里的 SHA-256 与发布证书，不信任镜像本身。

## 状态上报（可选，默认关闭）

- **Gist**：建一个 secret gist，生成 fine-grained token（只勾 `gist`），把 Gist ID 和 token 填进设置页；
  应用每天把 `infoagent-status.json` 写进该 Gist。
- **Webhook**：填任意接受 JSON `POST` 的地址，可选 Bearer token。
- token 只存本机 Keystore 加密区，不导出、不写日志。