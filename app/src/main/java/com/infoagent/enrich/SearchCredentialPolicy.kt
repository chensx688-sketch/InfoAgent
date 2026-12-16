package com.infoagent.enrich

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal object SearchCredentialPolicy {
    fun endpoint(value: String): HttpUrl? {
        val raw = value.trim()
        if (!raw.startsWith("https://", ignoreCase = true) || raw.contains(92.toChar()) ||
            raw.any { it.isISOControl() } ||
            raw.substringAfter("://").takeWhile { it !in "/?#" }.contains('@')) return null
        return raw.toHttpUrlOrNull()?.takeIf {
            it.isHttps && it.username.isEmpty() && it.password.isEmpty() && it.fragment == null
        }
    }

    fun origin(url: HttpUrl): String = url.newBuilder().encodedPath("/")
        .query(null).fragment(null).build().toString()

    fun bind(saved: EnrichConfig, endpoint: String, newKey: String?): EnrichConfig? {
        val url = this.endpoint(endpoint) ?: return null
        val owner = origin(url)
        val key = newKey?.trim().orEmpty()
        if (key.isNotEmpty()) return EnrichConfig(key, url.toString(), owner)
        if (saved.searchKey.isNotBlank() && saved.searchKeyOrigin != owner) return null
        return EnrichConfig(saved.searchKey, url.toString(), saved.searchKeyOrigin)
    }

    fun authorized(config: EnrichConfig, url: HttpUrl): Boolean =
        config.searchKey.isNotBlank() && config.searchKeyOrigin == origin(url)
}
