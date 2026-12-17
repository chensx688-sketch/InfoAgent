package com.infoagent.cloud

import org.junit.Assert.*
import org.junit.Test

class UpdateHandoffPolicyTest {
    private val old = UpdatePackageIdentity("com.infoagent", 60, setOf("A", "B"))
    private val next = UpdatePackageIdentity("com.infoagent", 61, setOf("B", "A"))
    private fun issue(actual: UpdatePackageIdentity? = next, installed: UpdatePackageIdentity? = old,
        code: Int = 61, hashMatches: Boolean = true) =
        updatePackageIssue(old.name, code, hashMatches, installed, actual)

    @Test fun acceptsOnlyExactNewerManifestAndFullMatchingSignerSet() {
        assertNull(issue())
        assertEquals(UpdatePackageIssue.HASH, issue(hashMatches = false))
        assertEquals(UpdatePackageIssue.PACKAGE, issue(next.copy(name = "com.other")))
        assertEquals(UpdatePackageIssue.VERSION, issue(next.copy(code = 62)))
        assertEquals(UpdatePackageIssue.VERSION, issue(installed = old.copy(code = 61)))
        assertEquals(UpdatePackageIssue.VERSION, issue(installed = old.copy(code = 62)))
        assertEquals(UpdatePackageIssue.SIGNER, issue(next.copy(signers = setOf("A"))))
        assertEquals(UpdatePackageIssue.SIGNER, issue(next.copy(signers = setOf("A", "C"))))
        assertEquals(UpdatePackageIssue.UNKNOWN_IDENTITY, issue(null))
        assertEquals(UpdatePackageIssue.UNKNOWN_IDENTITY, issue(installed = null))
        assertEquals(UpdatePackageIssue.UNKNOWN_IDENTITY, issue(installed = old.copy(signers = emptySet())))
    }
}
