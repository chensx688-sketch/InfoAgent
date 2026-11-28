package com.infoagent.cloud

import android.app.PendingIntent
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
 * APK 下载、校验、拉起系统安装器。
 * 不做静默安装：Android 必须由用户确认；本类只保证包完整、签名一致、来源正确。
 */
class ApkUpdater(
    private val context: Context,
    private val http: OkHttpClient = UpdateChecker.defaultHttp(),
) {

    companion object {
        /** 发布证书 SHA-256（与 local.properties 的 keystore 一致）；debug 包不校验 */
        const val EXPECTED_CERT_SHA256 =
            "a24eaec36e6c5a13b46404c32da93530a1e8bbcfe3b01650f94e03ff9e00de31"
    }

    suspend fun download(info: UpdateInfo, onProgress: (Int) -> Unit = {}): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val dir = File(context.cacheDir, "updates").apply { mkdirs() }
            val target = File(dir, "infoagent-${info.versionCode}.apk")
            val tmp = File(dir, "infoagent-${info.versionCode}.part")
            val request = Request.Builder().url(info.apkUrl).get().build()
            http.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) error("下载失败：HTTP ${resp.code}")
                val body = resp.body ?: error("下载响应为空")
                val total = body.contentLength()
                body.byteStream().use { input ->
                    tmp.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var read = 0L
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
            require(verifySha(tmp, info.sha256)) { "APK 校验失败（SHA-256 不一致），已丢弃" }
            require(verifySigner(tmp)) { "APK 签名与当前应用不一致，拒绝安装" }
            if (target.exists()) target.delete()
            require(tmp.renameTo(target)) { "APK 落盘失败" }
            onProgress(100)
            target
        }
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

    /** 只校验“包签名证书”与发布证书一致；debug 构建跳过（用 debug key） */
    fun verifySigner(file: File): Boolean {
        if (BuildConfig.DEBUG) return true
        return runCatching {
            val pm = context.packageManager
            @Suppress("DEPRECATION")
            val info = if (Build.VERSION.SDK_INT >= 28) {
                pm.getPackageArchiveInfo(file.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES)
            } else {
                pm.getPackageArchiveInfo(file.absolutePath, PackageManager.GET_SIGNATURES)
            } ?: return false
            @Suppress("DEPRECATION")
            val signatures = if (Build.VERSION.SDK_INT >= 28) {
                info.signingInfo?.apkContentsSigners
            } else {
                info.signatures
            }
            val cert = signatures?.firstOrNull() ?: return false
            val digest = MessageDigest.getInstance("SHA-256").digest(cert.toByteArray())
            digest.joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') } ==
                EXPECTED_CERT_SHA256
        }.getOrDefault(false)
    }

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
}