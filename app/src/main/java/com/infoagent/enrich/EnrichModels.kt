package com.infoagent.enrich

/** Explicit lookup configuration, loaded only when opening settings or starting a lookup. */
data class EnrichConfig(
    val searchKey: String = "",
    val searchEndpoint: String = "https://api.tavily.com/search",
    val searchKeyOrigin: String? = null,
) {
    val searchEnabled: Boolean get() = SearchCredentialPolicy.endpoint(searchEndpoint)
        ?.let { SearchCredentialPolicy.authorized(this, it) } == true
}
