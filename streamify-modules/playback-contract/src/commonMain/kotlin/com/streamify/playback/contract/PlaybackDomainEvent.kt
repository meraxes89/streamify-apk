package com.streamify.playback.contract

/**
 * Reason a logical track transition occurred in [PlaybackDomainEvent.LogicalTrackChanged].
 */
enum class TrackChangeReason {
    USER_SELECT,
    AUTO_ADVANCE,
    QUEUE_MUTATION,
    REPEAT,
    RECOVERY_REVERT,
}

/**
 * High-level playback domain events emitted by S06 for downstream observers
 * (`PlaybackSessionTracker`, UI state, telemetry).
 *
 * Separating [LogicalTrackChanged] from [StreamQualityUpgraded] guarantees that
 * mid-playback hot-swaps never trigger duplicate scrobble, history, or Discord RPC events.
 */
sealed interface PlaybackDomainEvent {
    val epoch: EpochId
    val mediaId: String

    data class LogicalTrackChanged(
        override val epoch: EpochId,
        override val mediaId: String,
        val queueIndex: Int,
        val reason: TrackChangeReason,
    ) : PlaybackDomainEvent

    data class StreamQualityUpgraded(
        override val epoch: EpochId,
        override val mediaId: String,
        val previousKey: ContentKey,
        val newKey: ContentKey,
        val verifiedBitrateBps: Int?,
    ) : PlaybackDomainEvent

    data class PlaybackProgress(
        override val epoch: EpochId,
        override val mediaId: String,
        val positionMs: Long,
        val durationMs: Long,
        val isPlaying: Boolean,
    ) : PlaybackDomainEvent
}
