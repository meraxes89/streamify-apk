package com.streamify.playback.contract

import kotlinx.coroutines.flow.Flow

/**
 * Monotonic playback-instance fence incremented on every logical track transition,
 * crossfade commit, repeat restart, or recovery revert.
 *
 * Async callbacks tagged with a stale [EpochId] are discarded by the S06 reducer.
 */
data class EpochId(
    val value: Long,
) {
    init {
        require(value >= 0L) { "EpochId must be non-negative, got $value" }
    }

    /** Next fence value; saturates at [Long.MAX_VALUE] instead of overflowing/throwing inside a reducer. */
    fun next(): EpochId = if (value == Long.MAX_VALUE) this else EpochId(value + 1L)

    companion object {
        val INITIAL: EpochId = EpochId(0L)
    }
}

/**
 * Origin of a stream resolution request, governing cache/miss-stamp policy in S12.
 */
enum class ResolutionOrigin {
    FOREGROUND_PLAY,
    NEXT_PREFETCH,
    LIBRARY_SCAN,
}

/**
 * Observable audio format metadata attached to a [StreamLease].
 */
data class AudioFormatDescriptor(
    val mimeType: String,
    val bitrateBps: Int? = null,
    val sampleRateHz: Int? = null,
    val codec: String? = null,
) {
    init {
        require(mimeType.isNotBlank()) { "AudioFormatDescriptor.mimeType must not be blank" }
        if (bitrateBps != null) {
            require(bitrateBps > 0) { "bitrateBps must be positive, got $bitrateBps" }
        }
        if (sampleRateHz != null) {
            require(sampleRateHz > 0) { "sampleRateHz must be positive, got $sampleRateHz" }
        }
    }
}

/**
 * Immutable, epoch-fenced stream lease emitted ahead-of-time by S12 for S06 slot preparation.
 */
data class StreamLease(
    val epoch: EpochId,
    val mediaId: String,
    val contentKey: ContentKey,
    val uri: String,
    val format: AudioFormatDescriptor,
    val headers: Map<String, String> = emptyMap(),
    val expiresAtMs: Long? = null,
    val isDownloadCached: Boolean = false,
) {
    init {
        require(mediaId.isNotBlank()) { "StreamLease.mediaId must not be blank" }
        require(uri.isNotBlank()) { "StreamLease.uri must not be blank" }
    }
}

/**
 * Two-phase resolution stream emitted by S12's [StreamResolutionBroker].
 */
sealed interface StreamPlanEvent {
    val epoch: EpochId
    val mediaId: String

    /** Immediate playable stream (warm cache or bounded race winner). */
    data class InitialLease(
        val lease: StreamLease,
    ) : StreamPlanEvent {
        override val epoch: EpochId get() = lease.epoch
        override val mediaId: String get() = lease.mediaId
    }

    /** Higher-quality upgrade candidate arriving asynchronously for hot-swap evaluation. */
    data class UpgradeCandidateLease(
        val lease: StreamLease,
    ) : StreamPlanEvent {
        override val epoch: EpochId get() = lease.epoch
        override val mediaId: String get() = lease.mediaId
    }

    /** Terminal or transient failure for the requested [epoch] and [mediaId]. */
    data class ResolutionFailed(
        override val epoch: EpochId,
        override val mediaId: String,
        val reason: String,
        val isTransient: Boolean,
    ) : StreamPlanEvent
}

/**
 * S06 <-> S12 ahead-of-time stream resolution contract.
 *
 * Implementations resolve streams before slot preparation so DataSources remain
 * stateless HTTP/cache byte-pipes without provider-switching side effects.
 */
interface StreamResolutionBroker {
    fun resolve(
        mediaId: String,
        epoch: EpochId,
        origin: ResolutionOrigin,
    ): Flow<StreamPlanEvent>

    /**
     * Refreshes an expired signed URL (e.g., HTTP 403) for the exact same [contentKey]
     * and container format—never switching providers.
     */
    suspend fun refreshExpiredUrl(
        contentKey: ContentKey,
        failedUri: String,
    ): Result<String>
}
