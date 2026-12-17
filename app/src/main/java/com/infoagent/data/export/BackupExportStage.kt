package com.infoagent.data.export

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal const val MAX_BACKUP_BYTES = 12 * 1024 * 1024

/** App-private staging: never hand an oversized file to a document provider. */
internal object BackupExportStage {
    private val namePattern = Regex("infoagent-backup-[0-9]+\\.json")

    fun file(cacheDir: File, name: String?): File? =
        name?.takeIf(namePattern::matches)?.let { File(cacheDir, it) }

    class PrivacyChanged : IOException("Backup changed before publication")

    /** Check the size/serialization before showing SAF, without retaining a document to publish. */
    suspend fun preflight(write: suspend (OutputStream) -> Unit) {
        val discard = object : OutputStream() {
            override fun write(value: Int) = Unit
            override fun write(bytes: ByteArray, offset: Int, length: Int) = Unit
        }
        write(bounded(discard))
    }

    private suspend fun bounded(output: OutputStream): OutputStream {
        val job = currentCoroutineContext()
        return object : OutputStream() {
            var count = 0
            override fun write(value: Int) {
                job.ensureActive()
                if (count == MAX_BACKUP_BYTES) throw ImportService.TooLarge()
                output.write(value)
                count++
            }

            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                job.ensureActive()
                if (length > MAX_BACKUP_BYTES - count) throw ImportService.TooLarge()
                output.write(bytes, offset, length)
                count += length
            }
        }
    }

    suspend fun prepare(cacheDir: File, write: suspend (OutputStream) -> Unit): File {
        val file = File.createTempFile("infoagent-backup-", ".json", cacheDir)
        try {
            file.outputStream().use { output -> write(bounded(output)) }
            currentCoroutineContext().ensureActive()
            return file
        } catch (e: Throwable) {
            file.delete()
            throw e
        }
    }

    /** Call only after the chooser grants a URI. No bytes or provider write handle on a stale stage. */
    suspend fun <T> publishFresh(
        cacheDir: File,
        snapshot: suspend () -> T,
        write: suspend (OutputStream) -> Unit,
        openOutput: () -> OutputStream,
        openInput: () -> InputStream,
    ) {
        val initial = snapshot()
        val file = prepare(cacheDir, write)
        try {
            publish(file, openOutput, openInput, checkPrivacy = {
                if (snapshot() != initial) throw PrivacyChanged()
            })
        } finally {
            file.delete()
        }
    }

    /** Use only with a new ACTION_CREATE_DOCUMENT URI. Confirm provider readback before reporting success. */
    internal suspend fun publish(
        file: File,
        openOutput: () -> OutputStream,
        openInput: () -> InputStream,
        checkPrivacy: suspend () -> Unit = {},
    ) {
        val bytes = file.length()
        if (!file.isFile || bytes == 0L) throw IOException("Staged backup missing")
        if (bytes > MAX_BACKUP_BYTES) throw ImportService.TooLarge()
        val digest = MessageDigest.getInstance("SHA-256")
        val job = currentCoroutineContext()
        job.ensureActive()
        file.inputStream().use { input ->
            checkPrivacy()
            job.ensureActive()
            openOutput().use { output ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                var total = 0L
                while (true) {
                    job.ensureActive()
                    val n = input.read(buffer)
                    if (n < 0) break
                    // Opening a SAF document may block on another process. Recheck
                    // after the handle returns and immediately before the first payload write.
                    if (total == 0L) {
                        checkPrivacy()
                        job.ensureActive()
                    }
                    total += n
                    if (total > bytes) throw IOException("Staged backup changed")
                    output.write(buffer, 0, n)
                    digest.update(buffer, 0, n)
                }
                if (total != bytes) throw IOException("Staged backup incomplete")
            }
        }
        val actual = MessageDigest.getInstance("SHA-256")
        var stored = 0L
        openInput().use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                job.ensureActive()
                val n = input.read(buffer)
                if (n < 0) break
                stored += n
                if (stored > bytes) throw IOException("Backup readback length mismatch")
                actual.update(buffer, 0, n)
            }
        }
        if (stored != bytes || !MessageDigest.isEqual(digest.digest(), actual.digest())) {
            throw IOException("Backup readback mismatch")
        }
    }
}
