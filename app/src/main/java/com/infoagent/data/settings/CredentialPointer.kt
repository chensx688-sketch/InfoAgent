package com.infoagent.data.settings

import java.net.URI
import java.util.UUID

/** The encrypted slots are immutable; only the configuration store can make one active. */
internal class CredentialPointer(
    private val read: (String) -> String?,
    private val stage: (String, String, String) -> Boolean,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {
    fun resolve(ref: String?, saved: String, requested: String): String? {
        if (!sameServer(saved, requested)) return null
        return runCatching {
            val binding = if (ref == null) read(LEGACY_ORIGIN) ?: saved
                else read(origin(ref)) ?: return null
            if (!sameServer(binding, requested)) return null
            read(if (ref == null) LEGACY_KEY else key(ref))?.takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    suspend fun replace(address: String, secret: String, publish: suspend (String) -> Unit): Boolean {
        val ref = newId()
        // Do not delete an orphan on exceptions/cancellation: publish may already be durable.
        if (!stage(ref, address, secret)) return false
        publish(ref)
        return true
    }

    companion object {
        const val LEGACY_KEY = "api_key"
        const val LEGACY_ORIGIN = "base_url_display"
        fun key(ref: String) = "api_key_v2:$ref"
        fun origin(ref: String) = "api_origin_v2:$ref"

        fun sameServer(first: String, second: String): Boolean = runCatching {
            val a = URI(first.trim())
            val b = URI(second.trim())
            fun port(uri: URI): Int = if (uri.port >= 0) uri.port else when (uri.scheme?.lowercase()) {
                "https" -> 443
                "http" -> 80
                else -> -1
            }
            a.host != null && a.scheme != null && a.host.equals(b.host, true) &&
                a.scheme.equals(b.scheme, true) && port(a) == port(b)
        }.getOrDefault(false)
    }
}
