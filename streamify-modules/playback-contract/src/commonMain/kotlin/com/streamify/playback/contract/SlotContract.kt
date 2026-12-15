package com.streamify.playback.contract

/**
 * Stable identifier for a physical player slot in the driver pool (`0..N`).
 */
data class SlotId(
    val index: Int,
) {
    init {
        require(index >= 0) { "SlotId.index must be non-negative, got $index" }
    }
}

/**
 * Mutually exclusive logical role assigned to a physical player slot at any state frame.
 */
enum class SlotRole {
    IDLE,
    PRIMARY,
    PRECACHE,
    CROSSFADE_INCOMING,
    HOT_SWAP_STAGING,
    OUTGOING_WATCH,
}

/**
 * Explicit hardware audio-session / DSP-sink ownership lease held by at most one
 * active slot topology at a time.
 */
data class AudioOutputLease(
    val ownerSlot: SlotId,
    val audioSessionId: Int,
    val ownsDspSink: Boolean,
)

/**
 * Declarative target state for a single physical player slot reconciled by
 * platform drivers (`Media3SlotDriver`, `LibMpvSlotDriver`).
 */
data class SlotTargetSpec(
    val slotId: SlotId,
    val role: SlotRole,
    val lease: StreamLease?,
    val playWhenReady: Boolean,
    val volume: Float,
    val ownsDspSink: Boolean,
) {
    init {
        require(volume in 0f..1f) { "SlotTargetSpec.volume must be in 0f..1f, got $volume" }
        if (role == SlotRole.IDLE) {
            require(!playWhenReady) { "IDLE slot cannot have playWhenReady=true" }
            require(!ownsDspSink) { "IDLE slot cannot own DSP sink" }
        }
    }
}
