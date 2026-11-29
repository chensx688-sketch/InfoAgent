# 本机发版：跑单测 → 出签名包 → 校验签名 → 算 SHA-256 → 更新 cloud/update.json
#
# 用法（在有 keystore 的机器上）：
#   .\scripts\release.ps1 -Notes "前端第一批：返回键、现在线、空态时点"
#   .\scripts\release.ps1 -SkipTests            # 跳过单测（不建议）
#   .\scripts\release.ps1 -DryRun               # 只出包和算哈希，不写 update.json
#
# 前置：local.properties 里有这四项（不进 git）
#   sdk.dir=C:\path\to\Android\Sdk
#   RELEASE_STORE_FILE=C:\path\to\release.jks
#   RELEASE_STORE_PASSWORD=******
#   RELEASE_KEY_ALIAS=******
#   RELEASE_KEY_PASSWORD=******
#
# 出包后仍需人工做的两件事（脚本会把命令打出来）：
#   1. GitHub Releases 建 tag、上传 APK
#   2. git commit + push cloud/update.json

[CmdletBinding()]
param(
    [string]$Notes = "",
    [switch]$SkipTests,
    [switch]$DryRun
)

$ErrorActionPreference = 'Stop'

$root = Split-Path -Parent $PSScriptRoot

# Robolectric/AGP 在中文路径下偶发失败：若存在 ASCII 别名（Junction）优先用它构建
$workDir = if (Test-Path 'D:\InfoAgent') { 'D:\InfoAgent' } else { $root }
Set-Location $workDir
Write-Host "仓库根目录: $root" -ForegroundColor Cyan
if ($workDir -ne $root) { Write-Host "构建目录(ASCII 别名): $workDir" -ForegroundColor DarkGray }

# ---------- 1. 读版本 ----------
$gradleFile = Join-Path $root 'app\build.gradle.kts'
if (-not (Test-Path $gradleFile)) { throw "找不到 $gradleFile，确认在项目根目录下运行" }

$codeText = (Select-String -Path $gradleFile -Pattern 'versionCode\s*=\s*(\d+)').Matches[0].Groups[1].Value
$nameText = (Select-String -Path $gradleFile -Pattern 'versionName\s*=\s*"([^"]+)"').Matches[0].Groups[1].Value
Write-Host "版本: $nameText (versionCode=$codeText)" -ForegroundColor Cyan

# ---------- 2. 检查签名配置 ----------
$localProps = Join-Path $root 'local.properties'
if (-not (Test-Path $localProps)) { throw "缺少 local.properties（至少要有 sdk.dir 和 RELEASE_STORE_* 四项）" }

$props = @{}
Get-Content $localProps | ForEach-Object {
    if ($_ -match '^\s*([^#=]+)=(.*)$') { $props[$Matches[1].Trim()] = $Matches[2].Trim() }
}
$storeFile = $props['RELEASE_STORE_FILE']
if (-not $storeFile) { throw "local.properties 里没有 RELEASE_STORE_FILE —— 没有 keystore 只能出未签名包，装不上" }
if (-not (Test-Path $storeFile)) { throw "keystore 不存在: $storeFile" }
Write-Host "keystore: $storeFile" -ForegroundColor Cyan

# ---------- 3. 跑测试 ----------
if (-not $SkipTests) {
    Write-Host "`n[1/5] 单测…" -ForegroundColor Yellow
    & (Join-Path $workDir 'gradlew.bat') testDebugUnitTest --no-daemon
    if ($LASTEXITCODE -ne 0) { throw "单测失败，已中止发版" }
} else {
    Write-Host "`n[1/5] 跳过单测（-SkipTests）" -ForegroundColor DarkYellow
}

# ---------- 4. 出包 ----------
Write-Host "`n[2/5] 打包 release…" -ForegroundColor Yellow
& (Join-Path $workDir 'gradlew.bat') assembleRelease --no-daemon
if ($LASTEXITCODE -ne 0) { throw "assembleRelease 失败" }

$apk = Join-Path $workDir 'app\build\outputs\apk\release\app-release.apk'
if (-not (Test-Path $apk)) {
    $dir = Join-Path $workDir 'app\build\outputs\apk\release'
    if (Test-Path $dir) { Get-ChildItem $dir | ForEach-Object { Write-Host "  $($_.Name)" } }
    throw "没有 app-release.apk —— 多半签名没生效（会生成 app-release-unsigned.apk）"
}

$sizeMb = [math]::Round((Get-Item $apk).Length / 1MB, 2)
Write-Host "  产物: $apk ($sizeMb MB)" -ForegroundColor Green

# ---------- 5. 校验签名 ----------
Write-Host "`n[3/5] 校验签名…" -ForegroundColor Yellow
$sdkDir = $props['sdk.dir']
$apksigner = $null
if ($sdkDir -and (Test-Path $sdkDir)) {
    $apksigner = Get-ChildItem (Join-Path $sdkDir 'build-tools') -Directory -ErrorAction SilentlyContinue |
        Sort-Object Name -Descending |
        ForEach-Object { Join-Path $_.FullName 'apksigner.bat' } |
        Where-Object { Test-Path $_ } |
        Select-Object -First 1
}
if ($apksigner) {
    & $apksigner verify --print-certs $apk | Select-Object -First 6
    if ($LASTEXITCODE -ne 0) { throw "apksigner verify 失败：包没有正确签名" }
} else {
    Write-Host "  未找到 apksigner，跳过（确认 build-tools 已安装）" -ForegroundColor DarkYellow
}

# ---------- 6. 算哈希 ----------
Write-Host "`n[4/5] 计算 SHA-256…" -ForegroundColor Yellow
$sha = (Get-FileHash $apk -Algorithm SHA256).Hash.ToLower()
Write-Host "  $sha" -ForegroundColor Green

# ---------- 7. 写 update.json ----------
if ($DryRun) {
    Write-Host "`n[5/5] -DryRun：不写 cloud/update.json" -ForegroundColor DarkYellow
} else {
    Write-Host "`n[5/5] 更新 cloud/update.json…" -ForegroundColor Yellow
    $manifestPath = Join-Path $root 'cloud\update.json'
    if (-not (Test-Path (Split-Path $manifestPath))) { New-Item -ItemType Directory -Path (Split-Path $manifestPath) -Force | Out-Null }

    $oldNotes = ""
    if (Test-Path $manifestPath) {
        try { $oldNotes = (Get-Content $manifestPath -Raw | ConvertFrom-Json).notes } catch { }
    }
    $finalNotes = if ($Notes.Trim()) { $Notes.Trim() } elseif ($oldNotes) { $oldNotes } else { "版本 $nameText" }

    $manifest = [ordered]@{
        versionCode = [int]$codeText
        versionName = $nameText
        apkUrl      = "https://github.com/chensx688-sketch/InfoAgent/releases/download/v$nameText/app-release.apk"
        sha256      = $sha
        notes       = $finalNotes
        minSdk      = 26
    }
    $manifest | ConvertTo-Json -Depth 5 | Set-Content -Path $manifestPath -Encoding UTF8
    Write-Host "  已写入 $manifestPath" -ForegroundColor Green
}

# ---------- 8. 后续人工步骤 ----------
Write-Host "`n================ 接下来手动做 ================" -ForegroundColor Cyan
Write-Host "1) 建 Release 并上传 APK:" -ForegroundColor White
Write-Host "   https://github.com/chensx688-sketch/InfoAgent/releases/new?tag=v$nameText"
Write-Host "   tag: v$nameText   标题: v$nameText（$codeText）"
Write-Host "   附件: $apk"
Write-Host "2) 提交清单（Release 资产就绪后再推，否则客户端会 404）:" -ForegroundColor White
Write-Host "   git add cloud/update.json"
Write-Host "   git commit -m \"chore(release): manifest for v$nameText\""
Write-Host "   git push"
Write-Host "3) 自检:" -ForegroundColor White
Write-Host "   - versionCode 必须大于线上（现在是 $codeText）"
Write-Host "   - Release 里的 APK 与本机产物的 SHA-256 必须一致（$sha）"
Write-Host "   - 装一次新包，确认能覆盖安装、不清数据"
Write-Host "=============================================" -ForegroundColor Cyan