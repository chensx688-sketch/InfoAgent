package com.infoagent.data.settings

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class CredentialPointerTest {
    private val old = "https://old.invalid"
    private val next = "https://new.invalid"
    private val slots = mutableMapOf(CredentialPointer.LEGACY_KEY to "old-fixture")
    private var serial = 0
    private var canStage = true
    private var active: Pair<String, String?> = old to null
    private val pointer = CredentialPointer(slots::get, { ref, address, secret ->
        if (canStage) {
            slots[CredentialPointer.key(ref)] = secret
            slots[CredentialPointer.origin(ref)] = address
        }
        canStage
    }, { (++serial).toString() })

    private fun resolve(snapshot: Pair<String, String?> = active, requested: String = snapshot.first) =
        pointer.resolve(snapshot.second, snapshot.first, requested)

    @Test fun failureOrCancellationBeforePublicationKeepsLegacyReadable() = runBlocking {
        canStage = false
        assertFalse(pointer.replace(next, "new-fixture") { fail("must not publish") })
        canStage = true
        val failure = runCatching {
            pointer.replace(next, "new-fixture") { throw CancellationException("before commit") }
        }
        assertTrue(failure.exceptionOrNull() is CancellationException)
        assertEquals("old-fixture", resolve())
        assertNull(resolve(requested = next))
    }

    @Test fun cancelledAfterPublicationDoesNotRemoveActiveOrPriorSlot() = runBlocking {
        val legacy = active
        pointer.replace(old, "same-host-rotation") { active = old to it }
        val prior = active
        val failure = runCatching {
            pointer.replace(next, "new-fixture") {
                active = next to it
                throw CancellationException("commit already complete")
            }
        }
        assertTrue(failure.exceptionOrNull() is CancellationException)
        assertEquals("new-fixture", resolve())
        assertEquals("same-host-rotation", resolve(prior))
        assertEquals("old-fixture", resolve(legacy))
        assertNull(resolve(prior, next))
        assertNull(resolve(requested = old))
    }

    @Test fun missingV2DoesNotFallBackAndOriginBindingIsMandatory() = runBlocking {
        assertNull(pointer.resolve("unknown", old, old))
        assertEquals("old-fixture", resolve(requested = "https://old.invalid:443/v1"))
        slots[CredentialPointer.LEGACY_ORIGIN] = next
        assertNull(resolve())
        pointer.replace(old, "new-fixture") { active = old to it }
        slots[CredentialPointer.origin(requireNotNull(active.second))] = next
        assertNull(resolve())
    }
}
