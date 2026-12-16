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
        // The cacheKey doubles as a cache file key: separators, whitespace and
        // control characters would fragment segments or collide namespaces.
        require(trackId.none { it == ':' || it == '/' || it == '\\' || it.isWhitespace() || it.code < 0x20 }) {
            "ContentKey.trackId contains an illegal character: $trackId"
        }
        require(variant.none { it == ':' || it == '/' || it == '\\' || it.isWhitespace() || it.code < 0x20 }) {
            "ContentKey.variant contains an illegal character: $variant"
        }
        // Per-provider variant shape (S12 hardening): YouTube is a positive itag
        // (or the single "video" stream slot), JioSaavn a positive bitrate in
        // bps (or the explicit unknown slot) — lookalikes like "0320000" or a
        // YouTube itag 0 must never alias a real rendition's slot.
        if (provider == StreamProvider.YOUTUBE) {
            require(variant == "video" || variant.isCanonicalPositiveInt()) {
                "ContentKey YouTube variant must be a positive itag or \"video\": $variant"
            }
        }
        if (provider == StreamProvider.SAAVN) {
            require(variant == ContentKeys.UNKNOWN_VARIANT || variant.isCanonicalPositiveInt()) {
                "ContentKey JioSaavn variant must be a positive bitrate or \"${ContentKeys.UNKNOWN_VARIANT}\": $variant"
            }
        }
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
            // Malformed per-provider variants parse as null, never throw.
            return runCatching { ContentKey(provider = provider, trackId = trackId, variant = variant) }.getOrNull()
        }
    }
}

/** Digits only, positive, and already in canonical form (no leading zeros / signs). */
private fun String.isCanonicalPositiveInt(): Boolean =
    isNotEmpty() && all { it.isDigit() } && toIntOrNull()?.let { it > 0 && it.toString() == this } == true
