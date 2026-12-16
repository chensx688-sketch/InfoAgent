package com.infoagent.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ModelCredentialStoreTest {
    @get:Rule val folder = TemporaryFolder()
    private val old = "https://old.invalid"
    private val next = "https://next.invalid"

    @Test fun beforeFailureAfterCommitCancellationAndReopen() = runBlocking {
        val slotDir = folder.newFolder("synthetic-slots")
        val file = folder.root.resolve("settings.preferences_pb")
        fun pointer() = CredentialPointer(
            read = { slotDir.resolve(it.replace(':', '_')).takeIf { f -> f.isFile }?.readText() },
            stage = { id, origin, key ->
                slotDir.resolve(CredentialPointer.origin(id).replace(':', '_')).writeText(origin)
                slotDir.resolve(CredentialPointer.key(id).replace(':', '_')).writeText(key)
                true
            },
        )
        val first = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val disk = PreferenceDataStoreFactory.create(scope = first) { file }
        try {
            val real = ModelCredentialStore(disk, pointer())
            assertNull(real.saveApi(old, "/a", "old-model", 0.2, 100, "old-fixture"))
            val previous = real.config()
            var failBeforeCommit = true
            val trapped = object : DataStore<Preferences> by disk {
                override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
                    if (failBeforeCommit) throw IOException("injected precommit failure")
                    disk.updateData(transform)
                    throw CancellationException("injected after actual commit")
                }
            }
            val transaction = ModelCredentialStore(trapped, pointer())
            assertTrue(runCatching { transaction.saveApi(next, "/b", "new-model", 0.4, 200, "new-fixture") }
                .exceptionOrNull() is IOException)
            assertEquals(previous, real.config())
            assertNull(real.storedKeyFor(next))

            failBeforeCommit = false
            assertTrue(runCatching { transaction.saveApi(next, "/b", "new-model", 0.4, 200, "new-fixture") }
                .exceptionOrNull() is CancellationException)
            assertEquals("new-model", real.config()?.model)
            assertNull(real.storedKeyFor(old))
        } finally {
            first.coroutineContext.job.cancelAndJoin()
        }

        val reopened = CoroutineScope(Dispatchers.IO + SupervisorJob())
        try {
            val real = ModelCredentialStore(PreferenceDataStoreFactory.create(scope = reopened) { file }, pointer())
            assertEquals(next, real.config()?.baseUrl)
            assertEquals("new-fixture", real.storedKeyFor(next))
            assertNull(real.storedKeyFor(old))
        } finally {
            reopened.coroutineContext.job.cancelAndJoin()
        }
    }

    @Test fun olderReaderNeverUsesNewOriginKeyAfterConcurrentCommit() = runBlocking {
        val file = folder.root.resolve("concurrent.preferences_pb")
        val owner = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val slots = java.util.concurrent.ConcurrentHashMap<String, String>()
        val disk = PreferenceDataStoreFactory.create(scope = owner) { file }
        val stage: (String, String, String) -> Boolean = { id, origin, key ->
            slots[CredentialPointer.origin(id)] = origin
            slots[CredentialPointer.key(id)] = key
            true
        }
        try {
            val writer = ModelCredentialStore(disk, CredentialPointer(slots::get, stage))
            assertNull(writer.saveApi(old, "", "old-model", 0.2, 100, "old-fixture"))
            val reader = ModelCredentialStore(disk, CredentialPointer({ key ->
                if (key.startsWith("api_origin_v2:")) {
                    entered.countDown()
                    check(release.await(5, TimeUnit.SECONDS))
                }
                slots[key]
            }, stage))
            val stale = async(Dispatchers.IO) { reader.storedKeyFor(old) }
            try {
                assertTrue(withContext(Dispatchers.IO) { entered.await(5, TimeUnit.SECONDS) })
                assertNull(writer.saveApi(next, "", "new-model", 0.4, 200, "new-fixture"))
                assertNull(writer.storedKeyFor(old))
                assertEquals("new-fixture", writer.storedKeyFor(next))
            } finally {
                release.countDown()
            }
            assertEquals("old-fixture", stale.await())
        } finally {
            release.countDown()
            owner.coroutineContext.job.cancelAndJoin()
        }
    }
}
