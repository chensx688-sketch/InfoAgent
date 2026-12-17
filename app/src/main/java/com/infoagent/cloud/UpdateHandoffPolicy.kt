package com.infoagent.cloud

internal data class UpdatePackageIdentity(
    val name: String,
    val code: Long,
    val signers: Set<String>,
)

internal enum class UpdatePackageIssue { HASH, UNKNOWN_IDENTITY, PACKAGE, VERSION, SIGNER }

internal fun updatePackageIssue(
    runningPackage: String,
    expectedCode: Int,
    hashMatches: Boolean,
    installed: UpdatePackageIdentity?,
    incoming: UpdatePackageIdentity?,
): UpdatePackageIssue? {
    if (!hashMatches) return UpdatePackageIssue.HASH
    if (installed == null || incoming == null || installed.signers.isEmpty() || incoming.signers.isEmpty())
        return UpdatePackageIssue.UNKNOWN_IDENTITY
    if (installed.name != runningPackage || incoming.name != runningPackage) return UpdatePackageIssue.PACKAGE
    if (incoming.code != expectedCode.toLong() || incoming.code <= installed.code) return UpdatePackageIssue.VERSION
    // Compare all current content signers; don't infer a lineage or accept an unknown local signer.
    if (installed.signers != incoming.signers) return UpdatePackageIssue.SIGNER
    return null
}
