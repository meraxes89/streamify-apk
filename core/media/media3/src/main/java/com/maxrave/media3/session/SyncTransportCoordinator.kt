package com.maxrave.media3.session

/**
 * Pure-JVM synchronous transport & focus coordinator implementing the S06 Part 1 contract.
 *
 * Enforces:
 * - Synchronous Main-Looper execution of [play], [pause], [stop], [seekTo], and [release].
 * - Monotonic [commandEpoch] incremented on every transport mutation so async fade/transition
 *   ticks drop stale work immediately via [isEpochCurrent].
 * - Single-writer multiplicative [gainMixer] shared by user volume, ducking, sleep fade,
 *   and crossfade/hot-swap transitions.
 * - Explicit user pause abandons focus immediately; [FocusEvent.LOSS_TRANSIENT] pauses
 *   without abandoning focus and remembers auto-resume for [FocusEvent.GAIN].
 */
internal class SyncTransportCoordinator(
    private val primary: PlayerTransport,
    private val audioFocusPort: AudioFocusPort,
    private val duckVolumeFactor: Float = DEFAULT_DUCK_VOLUME_FACTOR,
    private val secondaryProvider: () -> PlayerTransport? = { null },
) {
    val gainMixer: GainMixer =
        GainMixer { slot, volume ->
            when (slot) {
                PlayerSlot.PRIMARY -> primary.setVolume(volume)
                PlayerSlot.SECONDARY -> secondaryProvider()?.setVolume(volume)
            }
        }

    var lifecycle: SessionLifecycle = SessionLifecycle.ACTIVE
        private set

    var commandEpoch: Long = 0L
        private set

    var playWhenReady: Boolean = false
        private set

    var state: TransportState = TransportState.IDLE
        private set

    var resumeOnFocusGain: Boolean = false
        private set

    var hasAudioFocus: Boolean = false
        private set

    private val focusListener: (FocusEvent) -> Unit = { event -> handleFocusEvent(event) }

    fun isEpochCurrent(capturedEpoch: Long): Boolean =
        lifecycle == SessionLifecycle.ACTIVE && commandEpoch == capturedEpoch

    fun play() {
        if (lifecycle != SessionLifecycle.ACTIVE) return
        commandEpoch++
        when (audioFocusPort.requestFocus(focusListener)) {
            FocusGrant.GRANTED -> {
                hasAudioFocus = true
                playWhenReady = true
                primary.play()
                state = TransportState.PLAYING
            }

            FocusGrant.DELAYED -> {
                hasAudioFocus = false
                playWhenReady = true
                resumeOnFocusGain = true
                state = TransportState.WAITING_FOR_FOCUS
            }

            FocusGrant.FAILED -> {
                hasAudioFocus = false
                playWhenReady = false
                state = TransportState.PAUSED
            }
        }
    }

    fun pause() {
        if (lifecycle != SessionLifecycle.ACTIVE) return
        commandEpoch++
        pauseInternal(abandonFocus = true)
    }

    fun stop() {
        if (lifecycle != SessionLifecycle.ACTIVE) return
        commandEpoch++
        gainMixer.resetForStop()
        primary.stop()
        secondaryProvider()?.stop()
        playWhenReady = false
        resumeOnFocusGain = false
        abandonFocusInternal()
        state = TransportState.IDLE
    }

    fun seekTo(positionMs: Long) {
        if (lifecycle != SessionLifecycle.ACTIVE) return
        commandEpoch++
        primary.seekTo(positionMs)
    }

    /**
     * Applies a sleep-fade gain tick only if [capturedEpoch] is still the active command epoch.
     * Returns `true` if applied, `false` if dropped as stale.
     */
    fun applySleepFadeTick(
        capturedEpoch: Long,
        gain: Float,
    ): Boolean {
        if (!isEpochCurrent(capturedEpoch)) return false
        gainMixer.setSleepFade(gain)
        return true
    }

    /**
     * Applies a crossfade transition tick only if [capturedEpoch] is still the active command epoch.
     * Returns `true` if applied, `false` if dropped as stale.
     */
    fun applyTransitionTick(
        capturedEpoch: Long,
        primaryGain: Float,
        secondaryGain: Float,
    ): Boolean {
        if (!isEpochCurrent(capturedEpoch)) return false
        gainMixer.setTransitions(primary = primaryGain, secondary = secondaryGain)
        return true
    }

    /**
     * Injects a system audio-focus event (used directly by tests and by platform focus callbacks).
     */
    fun handleFocusEvent(event: FocusEvent) {
        if (lifecycle != SessionLifecycle.ACTIVE) return
        when (event) {
            FocusEvent.GAIN -> {
                hasAudioFocus = true
                gainMixer.setDuck(1f)
                if (resumeOnFocusGain) {
                    resumeOnFocusGain = false
                    playWhenReady = true
                    primary.play()
                    state = TransportState.PLAYING
                }
            }

            FocusEvent.LOSS -> {
                hasAudioFocus = false
                resumeOnFocusGain = false
                pauseInternal(abandonFocus = true)
            }

            FocusEvent.LOSS_TRANSIENT -> {
                resumeOnFocusGain = (state == TransportState.PLAYING)
                pauseInternal(abandonFocus = false)
            }

            FocusEvent.LOSS_TRANSIENT_CAN_DUCK -> {
                gainMixer.setDuck(duckVolumeFactor)
            }
        }
    }

    /**
     * Idempotent, fault-isolated teardown: fences commands, resets transient gain,
     * releases every player in isolated `runCatching` blocks, and always abandons focus.
     */
    fun release() {
        if (lifecycle == SessionLifecycle.RELEASING || lifecycle == SessionLifecycle.RELEASED) return
        lifecycle = SessionLifecycle.RELEASING
        commandEpoch++
        gainMixer.resetForStop()
        playWhenReady = false
        resumeOnFocusGain = false
        runCatching { secondaryProvider()?.release() }
        runCatching { primary.release() }
        runCatching { abandonFocusInternal() }
        state = TransportState.RELEASED
        lifecycle = SessionLifecycle.RELEASED
    }

    private fun pauseInternal(abandonFocus: Boolean) {
        gainMixer.setSleepFade(1f)
        playWhenReady = false
        primary.pause()
        if (abandonFocus) {
            resumeOnFocusGain = false
            abandonFocusInternal()
        }
        state = TransportState.PAUSED
    }

    private fun abandonFocusInternal() {
        audioFocusPort.abandonFocus()
        hasAudioFocus = false
    }

    internal enum class TransportState {
        IDLE,
        WAITING_FOR_FOCUS,
        PLAYING,
        PAUSED,
        RELEASED,
    }

    companion object {
        const val DEFAULT_DUCK_VOLUME_FACTOR: Float = 0.2f
    }
}
