package com.streamify.playback.contract

/**
 * Audio stream provider owning the encoded bytes behind a [ContentKey].
 */
enum class StreamProvider(
    val prefix: String,
) {
    YOUTUBE("yt"),
    SAAVN("saavn"),
    LOCAL_DOWNLOAD("local"),
    DIRECT_URL("direct"),
    UNKNOWN("unknown"),
    ;

    companion object {
        fun fromPrefix(prefix: String): StreamProvider? =
            entries.firstOrNull { it.prefix == prefix }
    }
}

/**
 * Immutable, provider-scoped cache & stream identity key (`<provider>:<trackId>:<variant>`).
 *
 * Ensures cache layers (`SimpleCache` / range stores) can never mix bytes from
 * incompatible containers/codecs (e.g., YouTube Opus vs. JioSaavn AAC) under a bare
 * logical track ID.
 */
data class ContentKey(
    val provider: StreamProvider,
    val trackId: String,
    val variant: String,
) {
    init {
        require(trackId.isNotBlank()) { "ContentKey.trackId must not be blank" }
        require(variant.isNotBlank()) { "ContentKey.variant must not be blank" }
        require(':' !in trackId) { "ContentKey.trackId must not contain ':'" }
        require(':' !in variant) { "ContentKey.variant must not contain ':'" }
    }

    /** Canonical string representation safe for cache keys and diagnostics. */
    val cacheKey: String
        get() = "${provider.prefix}:$trackId:$variant"

    companion object {
        /**
         * Parses a canonical [cacheKey] back into a [ContentKey], or returns `null` if malformed.
         */
        fun parse(cacheKey: String): ContentKey? {
            val parts = cacheKey.split(':')
            if (parts.size != 3) return null
            val provider = StreamProvider.fromPrefix(parts[0]) ?: return null
            val trackId = parts[1]
            val variant = parts[2]
            if (trackId.isBlank() || variant.isBlank()) return null
            return ContentKey(provider = provider, trackId = trackId, variant = variant)
        }
    }
}
