package com.infoagent.data.export

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream

class BackupExportStageTest {
    @get:Rule val directory = TemporaryFolder()

    @Test fun byteLimitMatchesImportAndOversizeNeverReachesDocument() = runBlocking {
        val bytes = ByteArray(MAX_BACKUP_BYTES) { 97 }
        for (size in listOf(MAX_BACKUP_BYTES - 1, MAX_BACKUP_BYTES)) {
            val staged = BackupExportStage.prepare(directory.root) { it.write(bytes, 0, size) }
            assertEquals(staged, BackupExportStage.file(directory.root, staged.name))
            assertEquals(size.toLong(), staged.length())
            assertEquals(size, staged.inputStream().use { ImportService.readBackup(it) }.length)
            staged.delete()
        }
        val failure = runCatching {
            BackupExportStage.prepare(directory.root) {
                it.write(bytes)
                it.write(97)
            }
        }.exceptionOrNull()
        assertTrue(failure is ImportService.TooLarge)
        assertTrue(runCatching {
            ImportService.readBackup(ByteArrayInputStream(ByteArray(MAX_BACKUP_BYTES + 1)))
        }.exceptionOrNull() is ImportService.TooLarge)
        assertTrue(directory.root.listFiles().orEmpty().isEmpty())
        assertNull(BackupExportStage.file(directory.root, "../existing.json"))
    }

    @Test fun exactCopyVerifiedAndShortOrChangedDocumentFails() = runBlocking {
        val fixture = "{\"tables\":{},\"note\":\"备份\"}".toByteArray()
        val staged = BackupExportStage.prepare(directory.root) { it.write(fixture) }
        val received = ByteArrayOutputStream()
        BackupExportStage.publish(staged, { received }, { ByteArrayInputStream(received.toByteArray()) })
        assertTrue(fixture.contentEquals(received.toByteArray()))

        val short = object : OutputStream() {
            override fun write(value: Int) {}
        }
        assertTrue(runCatching {
            BackupExportStage.publish(staged, { short }, { ByteArrayInputStream(fixture.copyOf(fixture.size - 1)) })
        }.exceptionOrNull() is IOException)
        assertTrue(runCatching {
            BackupExportStage.publish(staged, { received }, { ByteArrayInputStream(fixture.clone().apply { this[0] = 0 }) })
        }.exceptionOrNull() is IOException)
        assertTrue(staged.delete())
    }

    @Test fun cancellationAndWriterFailureCleanUpPrivateStaging() = runBlocking {
        assertTrue(runCatching {
            BackupExportStage.prepare(directory.root) { it.write(1); throw CancellationException("cancel") }
        }.exceptionOrNull() is CancellationException)
        assertTrue(runCatching {
            BackupExportStage.prepare(directory.root) { it.write(1); throw IOException("disk full") }
        }.exceptionOrNull() is IOException)
        assertFalse(directory.root.listFiles().orEmpty().any())
    }
}
