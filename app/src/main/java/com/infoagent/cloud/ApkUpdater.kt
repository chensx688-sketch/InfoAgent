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
 * 2. 包名一致且 versionCode 大于当前（防"清单写错导致装成别的应用/降级失败"）；
 * 3. 签名证书与**已安装应用**一致（升级安装的硬性要求）。
 *
 * 第 3 条以「当前已安装应用的签名」为准，而不是写死某个哈希：换机器、自建 keystore 的
 * fork 也能正常升级；写死哈希只会在换签名那天变成"怎么都装不上"。
 */
class ApkUpdater(
    private val context: Context,
    private val http: OkHttpClient = UpdateChecker.defaultHttp(),
) {

    companion object {
        /** 官方发布证书 SHA-256；只在读不到当前安装签名时兜底 */
        const val EXPECTED_CERT_SHA256 =
            "a24eaec36e6c5a13b46404c32da93530a1e8bbcfe3b01650f94e03ff9e00de31"

        private const val DIR = "updates"

        fun fileFor(context: Context, info: UpdateInfo): File =
            File(File(context.cacheDir, DIR), "infoagent-${info.versionCode}.apk")
    }

    /** 已下好且校验通过的包（切走页面/重启后能直接点安装，不用重下） */
    fun pendingFile(info: UpdateInfo): File? = fileFor(context, info)
        .takeIf { it.isFile && it.length() > 0 && verifySha(it, info.sha256) }

    /**
     * 按 [UpdateInfo.apkUrls] 顺序下载：直连被掐就换加速镜像。
     * 每个源都单独校验，失败即换下一个。
     */
    suspend fun download(
        info: UpdateInfo,
        onProgress: (Int) -> Unit = {},
    ): Result<Downloaded> = withContext(Dispatchers.IO) {
        var last: Throwable? = null
        for ((index, url) in info.apkUrls.withIndex()) {
            try {
                val file = fetchFrom(url, info, onProgress)
                return@withContext Result.success(Downloaded(file, url, mirrored = index > 0))
            } catch (t: Throwable) {
                last = t
            }
        }
        Result.failure(last ?: IllegalStateException("没有可用的下载地址"))
    }

    private fun fetchFrom(url: String, info: UpdateInfo, onProgress: (Int) -> Unit): File {
        val dir = File(context.cacheDir, DIR).apply { mkdirs() }
        val target = File(dir, "infoagent-${info.versionCode}.apk")
        val tmp = File(dir, "infoagent-${info.versionCode}.part")
        if (target.exists()) target.delete()
        // 断点续传：13MB 在国内网速下可能下两分钟，断一次就从头再来太浪费
        val existing = if (tmp.isFile) tmp.length() else 0L
        val builder = Request.Builder().url(url).get()
        if (existing > 0) builder.header("Range", "bytes=$existing-")
        http.newCall(builder.build()).execute().use { resp ->
            val resume = resp.code == 206 && existing > 0
            if (!resp.isSuccessful) {
                // 服务器不认 Range 但整体可用时，会返回 200 → 从头写
                if (resp.code != 200) error("下载失败：HTTP ${resp.code}")
            }
            val body = resp.body ?: error("下载响应为空")
            if (!resume && existing > 0) tmp.delete()
            val skip = if (resume) existing else 0L
            val len = body.contentLength()
            val total = if (len > 0) len + skip else 0L
            var read = skip
            java.io.FileOutputStream(tmp, resume).use { output ->
                body.byteStream().use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        read += n
                        if (total > 0) onProgress(((read * 100) / total).toInt().coerceIn(0, 100))
                    }
                }
            }
        }
        if (!verifySha(tmp, info.sha256)) {
            tmp.delete()
            error("APK 校验失败（SHA-256 不一致），已丢弃")
        }
        if (!verifySigner(tmp)) {
            // 先把两边的指纹取出来（删了文件就读不到了）再抛，界面上能直接给人看
            val installed = installedCertSha256()?.take(12) ?: "读不到"
            val incoming = certSha256Of(tmp)?.take(12) ?: "读不到"
            tmp.delete()
            throw SignatureChangedException(
                "新版本换了签名证书（已装 $installed… / 新包 $incoming…），系统不允许跨签名覆盖安装。",
            )
        }
        val archive = archiveInfo(tmp) ?: run {
            tmp.delete()
            error("APK 无法解析，可能下载不完整")
        }
        if (archive.packageName != context.packageName) {
            tmp.delete()
            error("包名不一致（${archive.packageName}），拒绝安装")
        }
        if (archive.versionCode <= BuildConfig.VERSION_CODE) {
            tmp.delete()
            error("清单版本号未高于当前（${archive.versionCode} ≤ ${BuildConfig.VERSION_CODE}），拒绝安装")
        }
        if (!tmp.renameTo(target)) error("APK 落盘失败")
        onProgress(100)
        return target
    }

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

    /** 与「本机已安装应用」的签名比对；读不到时退回官方证书哈希 */
    fun verifySigner(file: File): Boolean {
        val expected = installedCertSha256() ?: EXPECTED_CERT_SHA256
        val actual = certSha256Of(file) ?: return false
        return actual == expected
    }

    private fun installedCertSha256(): String? = runCatching {
        val pm = context.packageManager
        @Suppress("DEPRECATION")
        val info = if (Build.VERSION.SDK_INT >= 28) {
            pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        } else {
            pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
        }
        @Suppress("DEPRECATION")
        val sig = if (Build.VERSION.SDK_INT >= 28) {
            info.signingInfo?.apkContentsSigners
        } else {
            info.signatures
        }?.firstOrNull()
        sig?.let { sha256(it.toByteArray()) }
    }.getOrNull()

    private fun certSha256Of(file: File): String? = runCatching {
        val pm = context.packageManager
        @Suppress("DEPRECATION")
        val info = if (Build.VERSION.SDK_INT >= 28) {
            pm.getPackageArchiveInfo(file.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES)
        } else {
            pm.getPackageArchiveInfo(file.absolutePath, PackageManager.GET_SIGNATURES)
        }
        @Suppress("DEPRECATION")
        val sig = if (Build.VERSION.SDK_INT >= 28) {
            info?.signingInfo?.apkContentsSigners
        } else {
            info?.signatures
        }?.firstOrNull()
        sig?.let { sha256(it.toByteArray()) }
    }.getOrNull()

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

    private data class Archive(val packageName: String, val versionCode: Long)

    private fun archiveInfo(file: File): Archive? = runCatching {
        @Suppress("DEPRECATION")
        val info = context.packageManager.getPackageArchiveInfo(file.absolutePath, 0) ?: return null
        val name = info.packageName ?: return null
        val code = if (Build.VERSION.SDK_INT >= 28) {
            info.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            info.versionCode.toLong()
        }
        Archive(name, code)
    }.getOrNull()

    /** Android 8+ 需要「允许安装未知应用」 */
    fun canInstall(): Boolean =
        Build.VERSION.SDK_INT < 26 || context.packageManager.canRequestPackageInstalls()

    fun install(file: File): InstallResult {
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