package com.infoagent.data.settings

import com.infoagent.cloud.ManifestSources
import com.infoagent.cloud.ReportMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class CloudSeparationTest {
    @Test fun privateCredentialOnlyGoesToOfficialRawManifest() {
        val token = "synthetic-read-token"
        assertEquals(ManifestSources.forPrivateRepo() to token, updateRequest(ManifestSources.defaults, token))
        assertEquals(ManifestSources.defaults to "", updateRequest(ManifestSources.defaults, ""))
        for (custom in listOf("https://example.invalid/cloud/update.json",
            "https://raw.githubusercontent.com/other/repo/main/cloud/update.json",
            "https://raw.githubusercontent.com.evil.invalid/cloud/update.json")) {
            assertEquals(listOf(custom) to "", updateRequest(listOf(custom), token))
        }
    }

    @Test fun reportDestinationChangesOnModeHostPortOrPath() {
        val original = reportDestination(ReportMode.WEBHOOK, "https://health.example.invalid/one", "")
        assertEquals(original, reportDestination(ReportMode.WEBHOOK, "https://HEALTH.example.invalid:443/one", ""))
        for (other in listOf("https://health.example.invalid/two", "https://other.example.invalid/one",
            "https://health.example.invalid:9443/one")) {
            assertNotEquals(original, reportDestination(ReportMode.WEBHOOK, other, ""))
        }
        assertNotEquals(original, reportDestination(ReportMode.GIST, "", "abc123"))
        assertThrows(IllegalArgumentException::class.java) {
            reportDestination(ReportMode.WEBHOOK, "http://health.example.invalid/one", "")
        }
        assertThrows(IllegalArgumentException::class.java) {
            reportDestination(ReportMode.WEBHOOK, "https://user:pass@health.example.invalid/one", "")
        }
    }
}
