package com.infoagent.enrich

/** Explicit lookup configuration, loaded only when opening settings or starting a lookup. */
data class EnrichConfig(
    val searchKey: String = "",
    val searchEndpoint: String = "https://api.tavily.com/search",
) {
    val searchEnabled: Boolean get() = searchKey.isNotBlank() && searchEndpoint.isNotBlank()
}
