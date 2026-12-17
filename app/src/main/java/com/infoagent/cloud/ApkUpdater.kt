package com.infoagent.cloud

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.infoagent.BuildConfig
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

sealed interface InstallResult {
    data object Started : InstallResult
    data object NeedPermission : InstallResult
    data class Failed(val reason: String) : InstallResult
}

/**
 * 新包的签名和已装应用不一致。
 *
 * 这不是「文件坏了」，而是发布方换了签名证书——系统层面无解，只能卸载重装一次
 * （或者用原证书重发）。单独成类是为了让界面给出**能照做**的提示，而不是一句"签名不一致"。
 */
class SignatureChangedException(val detail: String) : Exception(detail)

/**
 * APK 下载、校验、拉起系统安装器。
 *
 * 不做静默安装：Android 必须由用户确认，本模块只负责把**正确的包**送到安装器。三道校验：
 * 1. SHA-256 与清单一致；
 * 2. 包名与本机一致，版本号精确匹配清单且高于当前已安装版本；
 * 3. 当前签名证书集合与**已安装应用**完全相同，身份无法读取时不交给安装器。
 *
 * 第 3 条以「当前已安装应用的签名」为准，而不是写死某个哈希：换机器、自建 keystore 的
 * fork 也能正常升级；写死哈希只会在换签名那天变成"怎么都装不上"。
 */
class ApkUpdater(
    private val context: Context,
    /** 下载专用：13MB 包在限速镜像上要几分钟，不能用清单的短读超时 */
    private val http: OkHttpClient = downloadHttp(),
    /** 私有仓库只读令牌；非空时下载会带 Authorization，并在跳转到对象存储时摘掉 */
    private val token: String = "",
) {

    companion object {
        private const val DIR = "updates"

        /** 下载客户端：连接 10s / 读 30s / 整次 15 分钟；清单检查仍用短超时 */
        fun downloadHttp(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.MINUTES)
            .build()

        fun fileFor(context: Context, info: UpdateInfo): File =
            File(File(context.cacheDir, DIR), "infoagent-${info.versionCode}.apk")
    }

    /** 已下好且校验通过的包（切走页面/重启后能直接点安装，不用重下） */
    suspend fun pendingFile(info: UpdateInfo): File? = withContext(Dispatchers.IO) {
        fileFor(context, info).takeIf { validationIssue(it, info) == null }
    }

    /**
     * 按 [UpdateInfo.apkUrls] 顺序下载：直连被掐就换加速镜像。
     * 每个源都单独校验，失败即换下一个。
     */
    suspend fun download(
        info: UpdateInfo,
        onProgress: (Int) -> Unit = {},
    ): Result<Downloaded> = withContext(Dispatchers.IO) {
        cleanup(info)
        var last: Throwable? = null
        val ordered = SourceHealth.order(context, info.apkUrls, "apk")
        for ((index, url) in ordered.withIndex()) {
            try {
                val file = fetchFrom(url, info, onProgress)
                SourceHealth.markOk(context, url, "apk")
                return@withContext Result.success(Downloaded(file, url, mirrored = index > 0))
            } catch (t: Throwable) {
                // 签名不一致不是「源坏了」，冷却源没有意义，反而会把好源排到后面
                if (t !is SignatureChangedException) SourceHealth.markFail(context, url, "apk")
                last = t
            }
        }
        Result.failure(last ?: IllegalStateException("没有可用的下载地址"))
    }

    /** 清理缓存：只留当前版本 APK；.part 超过 7 天视为垃圾 */
    private fun cleanup(info: UpdateInfo) {
        val dir = File(context.cacheDir, DIR)
        val keep = fileFor(context, info).name
        val now = System.currentTimeMillis()
        dir.listFiles()?.forEach { f ->
            when {
                f.name.endsWith(".part") && now - f.lastModified() > 7 * 24 * 3_600_000L -> f.delete()
                f.name.endsWith(".apk") && f.name != keep -> f.delete()
            }
        }
    }

    private fun fetchFrom(url: String, info: UpdateInfo, onProgress: (Int) -> Unit): File {
        val dir = File(context.cacheDir, DIR).apply { mkdirs() }
        val target = File(dir, "infoagent-${info.versionCode}.apk")
        val tmp = File(dir, "infoagent-${info.versionCode}.part")
        if (target.exists()) target.delete()
        // 断点续传：13MB 在国内网速下可能下两分钟，断一次就从头再来太浪费
        val existing = if (tmp.isFile) tmp.length() else 0L
        val resp = request(url, existing)
        resp.use {
            val resume = it.code == 206 && existing > 0
            if (!it.isSuccessful) {
                // 服务器不认 Range 但整体可用时，会返回 200 → 从头写
                if (it.code != 200) {
                    error(
                        if (it.code == 404 && token.isBlank()) "下载失败：HTTP 404（私有仓库需填更新令牌）"
                        else "下载失败：HTTP ${it.code}",
                    )
                }
            }
            val body = it.body ?: error("下载响应为空")
            if (!resume && existing > 0) tmp.delete()
            val skip = if (resume) existing else 0L
            val len = body.contentLength()
            val total = if (len > 0) len + skip else 0L
            var read = skip
            var lastPct = -1
            java.io.FileOutputStream(tmp, resume).use { output ->
                body.byteStream().use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        read += n
                        if (total > 0) {
                            // 只在百分比变化时回调：13MB 从 ~200 次重组降到 ~100 次以内
                            val pct = ((read * 100) / total).toInt().coerceIn(0, 100)
                            if (pct != lastPct) {
                                lastPct = pct
                                onProgress(pct)
                            }
                        }
                    }
                }
            }
        }
        val issue = validationIssue(tmp, info)
        if (issue != null) {
            tmp.delete()
            if (issue == UpdatePackageIssue.SIGNER) throw SignatureChangedException(reason(issue))
            error(reason(issue))
        }
        if (!tmp.renameTo(target)) error("APK 落盘失败")
        onProgress(100)
        return target
    }

    /**
     * 发请求并按需跟随重定向。
     *
     * 私有仓库的资产下载会 302 到 objects.githubusercontent.com 的预签名链接，
     * 那个链接**不能**再带 Authorization（S3 会判签名不匹配），所以换 host 就摘掉令牌。
     */
    private fun request(url: String, resumeFrom: Long): okhttp3.Response {
        var current = url
        var auth = token.isNotBlank()
        var hops = 0
        val client = http.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
        while (true) {
            val builder = Request.Builder().url(current).get()
            if (auth) builder.header("Authorization", "token ${token.trim()}")
            if (resumeFrom > 0) builder.header("Range", "bytes=$resumeFrom-")
            val resp = client.newCall(builder.build()).execute()
            val location = resp.header("Location")
            val code = resp.code
            if (code in 300..399 && !location.isNullOrBlank() && hops < 5) {
                resp.close()
                val next = java.net.URI(current).resolve(location).toString()
                if (hostOf(current) != hostOf(next)) auth = false
                current = next
                hops++
                continue
            }
            return resp
        }
    }

    private fun hostOf(url: String): String =
        runCatching { java.net.URI(url).host }.getOrNull().orEmpty()

    fun verifySha(file: File, expected: String): Boolean = runCatching {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        digest.digest().joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') } ==
            expected.lowercase()
    }.getOrDefault(false)

    private fun validationIssue(file: File, info: UpdateInfo): UpdatePackageIssue? {
        val hashMatches = file.isFile && file.length() > 0 && verifySha(file, info.sha256)
        if (!hashMatches) return UpdatePackageIssue.HASH
        val pm = context.packageManager
        @Suppress("DEPRECATION")
        val flag = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val installed = runCatching { pm.getPackageInfo(context.packageName, flag).trustedIdentity() }.getOrNull()
        val incoming = runCatching { pm.getPackageArchiveInfo(file.absolutePath, flag)?.trustedIdentity() }.getOrNull()
        return updatePackageIssue(context.packageName, info.versionCode, true, installed, incoming)
    }

    @Suppress("DEPRECATION")
    private fun android.content.pm.PackageInfo.trustedIdentity(): UpdatePackageIdentity? {
        val name = packageName ?: return null
        val code = if (Build.VERSION.SDK_INT >= 28) longVersionCode else versionCode.toLong()
        val raw = if (Build.VERSION.SDK_INT >= 28) signingInfo?.apkContentsSigners else signatures
        return UpdatePackageIdentity(name, code, raw.orEmpty().mapTo(hashSetOf()) {
            MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).joinToString("") { byte ->
                (byte.toInt() and 0xff).toString(16).padStart(2, '0')
            }
        })
    }

    private fun reason(issue: UpdatePackageIssue): String = when (issue) {
        UpdatePackageIssue.HASH -> "APK 校验失败（SHA-256 不一致）"
        UpdatePackageIssue.UNKNOWN_IDENTITY -> "无法确认本机或更新包的身份，未打开安装器"
        UpdatePackageIssue.PACKAGE -> "包名与当前应用不一致，拒绝安装"
        UpdatePackageIssue.VERSION -> "更新包版本与清单不一致，或不高于当前安装版本"
        UpdatePackageIssue.SIGNER -> "更新包与当前应用的签名不一致，无法覆盖安装"
    }

    /** Android 8+ 需要「允许安装未知应用」 */
    fun canInstall(): Boolean =
        Build.VERSION.SDK_INT < 26 || context.packageManager.canRequestPackageInstalls()

    suspend fun install(file: File, info: UpdateInfo): InstallResult {
        val validFile = withContext(Dispatchers.IO) {
            runCatching { file.canonicalFile == fileFor(context, info).canonicalFile }.getOrDefault(false)
        }
        if (!validFile) return InstallResult.Failed("更新文件不在预期位置")
        val issue = withContext(Dispatchers.IO) { validationIssue(file, info) }
        if (issue != null) return InstallResult.Failed(reason(issue))
        if (!canInstall()) return InstallResult.NeedPermission
        return runCatching {
            val uri: Uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file,
            )
            val intent = Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            InstallResult.Started
        }.getOrElse { InstallResult.Failed("无法拉起安装器：${it.message?.take(80)}") }
    }

    fun openInstallPermissionSettings() {
        runCatching {
            val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
                .setData(Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }
    }

    /** 换签名时唯一的出路：去发布页手动下包（先卸载）。地址来自清单，不写死。 */
    fun openReleasePage(url: String) {
        runCatching {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(url))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    /** 下载结果：哪个源、是否走了镜像 */
    data class Downloaded(val file: File, val url: String, val mirrored: Boolean)
}