package com.streamify.playback.contract

/**
 * Outcome of one resolution candidate ask (S12 Phase 1A, RFC-009):
 * either a playable lease or a classified miss.
 */
sealed interface StreamCandidateOutcome {
    /** A playable lease for the asked candidate. */
    data class Won(
        val lease: StreamLease,
    ) : StreamCandidateOutcome

    /**
     * No playable lease. [isTransient] separates retryable failures (network,
     * timeout, budget expiry) from terminal ones (catalogue miss), mirroring
     * the core attempt-store taxonomy (`TRANSIENT_ERROR` vs `NO_MATCH`).
     */
    data class Missed(
        val reason: String,
        val isTransient: Boolean,
    ) : StreamCandidateOutcome
}

/**
 * The S12 backend seam behind [StreamResolutionBroker] (ADR-034): the broker
 * owns two-phase emission, epoch stamping and miss-policy routing; the source
 * owns the actual candidate work (warm caches, format rows, the bounded race,
 * same-rendition URL refresh). Implementations must be side-effect-free from
 * the broker's perspective: no provider flips, no persistent stamps, no
 * detached launches — those stay owned by the repository/adapter seams.
 */
interface StreamResolutionSource {
    /**
     * The immediately playable lease for [mediaId]: a warm cache hit or the
     * bounded-grace race winner. Suspension past the broker's initial budget
     * is classified as a transient miss by the broker, so implementations may
     * race internally without holding the caller hostage.
     */
    suspend fun initialLease(
        mediaId: String,
        origin: ResolutionOrigin,
    ): StreamCandidateOutcome

    /**
     * The best known higher-quality candidate for [mediaId], racing
     * asynchronously. The broker filters non-upgrades (same key, equal or
     * lower bitrate) before emitting [StreamPlanEvent.UpgradeCandidateLease];
     * the source only reports what it knows.
     */
    suspend fun upgradeCandidate(
        mediaId: String,
        origin: ResolutionOrigin,
    ): StreamCandidateOutcome

    /**
     * Same-rendition URL refresh for an expired signed URL (HTTP 403): the
     * fresh URL must serve the EXACT [contentKey] — same provider, same
     * container, same rendition — or return null so the caller fails the
     * chunk honestly instead of mixing encodings mid-stream.
     */
    suspend fun refreshExpiredUrl(
        contentKey: ContentKey,
        failedUri: String,
    ): String?
}

/**
 * Verdict/miss-stamp routing for failed resolutions (S12 Phase 1A):
 * `FOREGROUND_PLAY` resolutions are authoritative — their misses may stamp
 * the persistent verdict store. `NEXT_PREFETCH` and `LIBRARY_SCAN` are
 * speculation — their misses must route to a short-lived in-memory ledger
 * that foreground plays never consult, and must never persist (ADR-026
 * origin rules, restated at the contract boundary so Phase 1B's
 * `FakeStreamBroker` can pin them without a database).
 */
fun interface ResolutionMissPolicy {
    fun onResolutionMiss(
        mediaId: String,
        origin: ResolutionOrigin,
        isTransient: Boolean,
    )
}

/**
 * Canonical serving-key constructors for the provider-scoped cache isolation
 * (S12 Phase 1A): every `SimpleCache` read/write and range probe is keyed
 * strictly by [ContentKey.cacheKey] — `yt:<id>:<itag>`, `saavn:<id>:<bitrate>`,
 * `local:<id>:<variant>` — so incompatible containers/codecs can never mix
 * under one key.
 */
object ContentKeys {
    /** Variant slot for a rendition whose bitrate is unknown (never guessed, #551). */
    const val UNKNOWN_VARIANT: String = "unknown"

    fun youTube(
        trackId: String,
        itag: Int,
    ): ContentKey = ContentKey(StreamProvider.YOUTUBE, trackId, itag.toString())

    fun saavn(
        trackId: String,
        bitrateBps: Int?,
    ): ContentKey = ContentKey(StreamProvider.SAAVN, trackId, bitrateBps?.toString() ?: UNKNOWN_VARIANT)

    fun localDownload(
        trackId: String,
        variant: String = "download",
    ): ContentKey = ContentKey(StreamProvider.LOCAL_DOWNLOAD, trackId, variant)

    /**
     * True when [key] is a strict provider-scoped [ContentKey.cacheKey].
     * Legacy player-cache keys — the bare `mediaId` (YouTube) and the
     * two-part `saavn:<mediaId>` (#557) — are NOT ContentKeys: they parse
     * as null and are therefore inert for Phase 1A ownership lookups.
     */
    fun isContentCacheKey(key: String): Boolean = ContentKey.parse(key) != null

    /** The parsed [ContentKey] for [key] when it belongs to [trackId], else null. */
    fun forTrack(
        key: String,
        trackId: String,
    ): ContentKey? = ContentKey.parse(key)?.takeIf { it.trackId == trackId }
}
