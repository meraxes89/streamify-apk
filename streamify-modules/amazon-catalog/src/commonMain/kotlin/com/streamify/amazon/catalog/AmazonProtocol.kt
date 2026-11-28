package com.streamify.amazon.catalog

import kotlinx.serialization.Serializable

/**
 * Decoupled protocol descriptor (1:1 port of `amazon-catalog-engine/protocol.json`).
 */
@Serializable
data class AmazonProtocol(
    val version: String = "2026.11",
    val userAgent: String = DEFAULT_USER_AGENT,
    val hosts: Map<String, String> = DEFAULT_HOSTS,
    val regions: Map<String, String> = DEFAULT_REGIONS,
    val configPath: String = "/config.json?skipToken=false&clientApplication=skyfire",
    val authenticatedConfigPath: String = "/config.json?clientApplication=hornet&cookieauth=true",
    val commonHeaders: Map<String, String> = DEFAULT_COMMON_HEADERS,
    val targets: Targets = Targets(),
    val endpoints: Endpoints = Endpoints(),
    val firefly: FireflyConfig = FireflyConfig()
) {
    @Serializable
    data class Targets(
        val search: String = "com.amazon.tenzing.textsearch.v1_1.TenzingTextSearchServiceExternalV1_1.search",
        val instantSearch: String = "com.amazon.tenzing.textsearch.v1_1.TenzingTextSearchServiceExternalV1_1.instantSearch",
        val clientActions: String = "com.amazon.cirrus.libraryservice.v3.CirrusLibraryServiceExternalV3.reportClientActions",
        val subscriptionOffers: String = "com.amazon.musicsubscriptionofferservice.MusicSubscriptionOfferServiceExternal."
    )

    @Serializable
    data class Endpoints(
        val textsearch: String = "/{region}/api/textsearch/{type}/v1_1/",
        val msos: String = "/{region}/api/msos/"
    )

    @Serializable
    data class FireflyConfig(
        val endpoint: String = "https://gql.music.amazon.com",
        val anonymousApiKey: String = "amzn1.application.5d9d979e3a5f4e8ea83bc8536b4fde0b"
    )

    fun hostFor(territory: String): String =
        hosts[territory.uppercase()] ?: hosts.getValue("US")

    fun regionFor(territory: String): String =
        regions[territory.uppercase()] ?: "NA"

    companion object {
        const val DEFAULT_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

        val DEFAULT_HOSTS: Map<String, String> = mapOf(
            "US" to "https://music.amazon.com",
            "CA" to "https://music.amazon.ca",
            "MX" to "https://music.amazon.com.mx",
            "BR" to "https://music.amazon.com.br",
            "GB" to "https://music.amazon.co.uk",
            "DE" to "https://music.amazon.de",
            "FR" to "https://music.amazon.fr",
            "IT" to "https://music.amazon.it",
            "ES" to "https://music.amazon.es",
            "IN" to "https://music.amazon.in",
            "JP" to "https://music.amazon.co.jp",
            "AU" to "https://music.amazon.com.au"
        )

        val DEFAULT_REGIONS: Map<String, String> = mapOf(
            "US" to "NA",
            "CA" to "NA",
            "MX" to "NA",
            "BR" to "NA",
            "GB" to "ZAZ",
            "DE" to "ZAZ",
            "FR" to "ZAZ",
            "IT" to "ZAZ",
            "ES" to "ZAZ",
            "IN" to "ZAZ",
            "JP" to "FE",
            "AU" to "FE"
        )

        val DEFAULT_COMMON_HEADERS: Map<String, String> = mapOf(
            "Content-Encoding" to "amz-1.0",
            "Content-Type" to "application/json; charset=UTF-8",
            "Accept" to "application/json"
        )
    }
}
