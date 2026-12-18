package com.maxrave.media3.session

/**
 * Single-writer multiplicative gain mixer for [PlayerSlot.PRIMARY] and [PlayerSlot.SECONDARY].
 *
 * Every gain contributor owns one scalar channel in `0f..1f`. Whenever any channel changes,
 * the mixer recomputes the product and invokes [applyVolume] synchronously for both slots
 * so user volume, focus ducking, sleep timer fades, and crossfade transitions never overwrite
 * each other.
 *
 * Must be called on the session's Main Looper.
 */
internal class GainMixer(
    private val applyVolume: (slot: PlayerSlot, volume: Float) -> Unit,
) {
    private var masterGain: Float = 1f
    private var duckGain: Float = 1f
    private var sleepFadeGain: Float = 1f
    private val transitionGain = floatArrayOf(1f, 0f)

    val master: Float
        get() = masterGain

    val duck: Float
        get() = duckGain

    val sleepFade: Float
        get() = sleepFadeGain

    fun transition(slot: PlayerSlot): Float = transitionGain[slot.ordinal]

    fun effectiveGain(slot: PlayerSlot): Float =
        sanitizeGain(masterGain * duckGain * sleepFadeGain * transitionGain[slot.ordinal])

    fun setMaster(gain: Float) {
        masterGain = sanitizeGain(gain)
        flush()
    }

    fun setDuck(gain: Float) {
        duckGain = sanitizeGain(gain)
        flush()
    }

    fun setSleepFade(gain: Float) {
        sleepFadeGain = sanitizeGain(gain)
        flush()
    }

    fun setTransition(
        slot: PlayerSlot,
        gain: Float,
    ) {
        transitionGain[slot.ordinal] = sanitizeGain(gain)
        flush()
    }

    /** Atomically updates both transition slots in a single volume flush. */
    fun setTransitions(
        primary: Float,
        secondary: Float,
    ) {
        transitionGain[PlayerSlot.PRIMARY.ordinal] = sanitizeGain(primary)
        transitionGain[PlayerSlot.SECONDARY.ordinal] = sanitizeGain(secondary)
        flush()
    }

    /**
     * Resets transient transition and sleep-fade channels for stop/teardown while preserving
     * the user's [master] volume and current [duck] state.
     */
    fun resetForStop() {
        sleepFadeGain = 1f
        transitionGain[PlayerSlot.PRIMARY.ordinal] = 1f
        transitionGain[PlayerSlot.SECONDARY.ordinal] = 0f
        flush()
    }

    private fun flush() {
        val shared = masterGain * duckGain * sleepFadeGain
        applyVolume(PlayerSlot.PRIMARY, sanitizeGain(shared * transitionGain[PlayerSlot.PRIMARY.ordinal]))
        applyVolume(PlayerSlot.SECONDARY, sanitizeGain(shared * transitionGain[PlayerSlot.SECONDARY.ordinal]))
    }

    private fun sanitizeGain(gain: Float): Float = if (gain.isFinite()) gain.coerceIn(0f, 1f) else 0f
}
