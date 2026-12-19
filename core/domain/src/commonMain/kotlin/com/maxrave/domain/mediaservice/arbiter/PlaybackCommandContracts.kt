package com.maxrave.domain.mediaservice.arbiter

import com.maxrave.domain.data.player.GenericMediaItem
import com.maxrave.domain.mediaservice.version.MediaVersionMode

/** Identifies the writer family originating a local playback mutation. */
enum class CommandSource {
    UI,
    MEDIA_SESSION,
    CONNECT,
    VAULT,
    WRAPPED,
    LISTEN_TOGETHER,
    WIDGET,
    SYSTEM_INTERNAL,
}

/**
 * Connect visibility policy attached exhaustively to every [PlaybackLease].
 * Any new lease must declare whether Connect may observe and control it.
 */
enum class ConnectVisibility {
    SHARED,
    QUARANTINED_LOCAL,
}

/** Exclusive ownership lease governing which writers may mutate local playback. */
enum class PlaybackLease(
    val connectVisibility: ConnectVisibility,
) {
    NONE(ConnectVisibility.SHARED),
    VAULT_QUARANTINE(ConnectVisibility.QUARANTINED_LOCAL),
    WRAPPED_SOUNDTRACK(ConnectVisibility.QUARANTINED_LOCAL),
    LISTEN_TOGETHER_GUEST(ConnectVisibility.QUARANTINED_LOCAL),
    CONNECT_REMOTE_CONTROLLER(ConnectVisibility.SHARED),
}

/**
 * Sealed command vocabulary routed synchronously through [PlaybackCommandArbiter].
 *
 * Every mutation carries causal metadata via [CommandEnvelope] so lease enforcement,
 * `queueEpoch` CAS fencing, and forensic audit logging stay centralized in one place.
 */
sealed interface PlaybackCommand {
    val name: String
    val isQueueMutation: Boolean get() = false
    val isIndexSensitiveQueueMutation: Boolean get() = false

    // Transport
    data object Play : PlaybackCommand {
        override val name: String = "Play"
    }

    data object Pause : PlaybackCommand {
        override val name: String = "Pause"
    }

    data object Stop : PlaybackCommand {
        override val name: String = "Stop"
    }

    data class SeekTo(
        val positionMs: Long,
    ) : PlaybackCommand {
        override val name: String = "SeekTo"
    }

    data object SkipNext : PlaybackCommand {
        override val name: String = "SkipNext"
    }

    data object SkipPrevious : PlaybackCommand {
        override val name: String = "SkipPrevious"
    }

    data class SetRepeatMode(
        val repeatMode: Int,
    ) : PlaybackCommand {
        override val name: String = "SetRepeatMode"
    }

    data class SetShuffleMode(
        val enabled: Boolean,
    ) : PlaybackCommand {
        override val name: String = "SetShuffleMode"
    }

    data class SetPlaybackSpeed(
        val speed: Float,
        val pitch: Float = 1.0f,
    ) : PlaybackCommand {
        override val name: String = "SetPlaybackSpeed"
    }

    data class SetVolume(
        val volume: Float,
    ) : PlaybackCommand {
        override val name: String = "SetVolume"
    }

    data class SwapMediaVersion(
        val queueItemId: String,
        val mediaItem: GenericMediaItem,
        val startPositionMs: Long,
        val playWhenReady: Boolean,
        val targetMode: MediaVersionMode,
    ) : PlaybackCommand {
        override val name: String = "SwapMediaVersion($targetMode)"
    }

    // Queue
    data class ReplaceQueue(
        val items: List<GenericMediaItem>,
        val startIndex: Int = 0,
        val playWhenReady: Boolean = true,
    ) : PlaybackCommand {
        override val name: String = "ReplaceQueue"
        override val isQueueMutation: Boolean = true
    }

    data class AddItems(
        val items: List<GenericMediaItem>,
        val playWhenReady: Boolean = false,
    ) : PlaybackCommand {
        override val name: String = "AddItems"
        override val isQueueMutation: Boolean = true
    }

    data class RemoveItem(
        val index: Int,
    ) : PlaybackCommand {
        override val name: String = "RemoveItem"
        override val isQueueMutation: Boolean = true
        override val isIndexSensitiveQueueMutation: Boolean = true
    }

    data class MoveItem(
        val fromIndex: Int,
        val toIndex: Int,
    ) : PlaybackCommand {
        override val name: String = "MoveItem"
        override val isQueueMutation: Boolean = true
        override val isIndexSensitiveQueueMutation: Boolean = true
    }

    data class PlayIndex(
        val index: Int,
    ) : PlaybackCommand {
        override val name: String = "PlayIndex"
        override val isIndexSensitiveQueueMutation: Boolean = true
    }

    data object ClearQueue : PlaybackCommand {
        override val name: String = "ClearQueue"
        override val isQueueMutation: Boolean = true
    }

    // Lease management
    data class AcquireLease(
        val lease: PlaybackLease,
    ) : PlaybackCommand {
        override val name: String = "AcquireLease($lease)"
    }

    data class ReleaseLease(
        val lease: PlaybackLease,
    ) : PlaybackCommand {
        override val name: String = "ReleaseLease($lease)"
    }

    data object TransferToLocal : PlaybackCommand {
        override val name: String = "TransferToLocal"
    }
}

/** Envelope wrapping a [PlaybackCommand] with writer identity, CAS epoch, and idempotency key. */
data class CommandEnvelope(
    val source: CommandSource,
    val command: PlaybackCommand,
    val expectedQueueEpoch: Long? = null,
    val idempotencyKey: String? = null,
)

enum class RejectReason {
    LEASE_CONFLICT,
    STALE_QUEUE_EPOCH,
    DUPLICATE_IDEMPOTENCY_KEY,
    SESSION_INACTIVE,
}

sealed interface CommandResult {
    data class Accepted(
        val commandSeq: Long,
        val queueEpoch: Long,
    ) : CommandResult

    data class Rejected(
        val reason: RejectReason,
        val activeLease: PlaybackLease,
        val currentQueueEpoch: Long,
    ) : CommandResult
}
