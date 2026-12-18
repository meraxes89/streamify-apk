package com.maxrave.media3.session

import com.maxrave.domain.data.player.PlayerConstants

/** Pure-JVM fake [PlayerTransport] recording FIFO calls and supporting fault injection. */
internal class FakePlayerTransport(
    override val slotId: String,
    val audioSessionId: Int = 0,
    private val throwOnRelease: Throwable? = null,
) : PlayerTransport {
    override var playWhenReady: Boolean = false
    override var playbackState: Int = PlayerConstants.STATE_IDLE
    override var currentPositionMs: Long = 0L

    var volume: Float = 1f
        private set
    var releaseCount: Int = 0
        private set
    val isReleased: Boolean
        get() = releaseCount > 0

    val calls: MutableList<String> = mutableListOf()

    override fun setVolume(volume: Float) {
        this.volume = volume
        calls.add("setVolume($volume)")
    }

    override fun play() {
        playWhenReady = true
        playbackState = PlayerConstants.STATE_READY
        calls.add("play()")
    }

    override fun pause() {
        playWhenReady = false
        calls.add("pause()")
    }

    override fun stop() {
        playWhenReady = false
        playbackState = PlayerConstants.STATE_IDLE
        calls.add("stop()")
    }

    override fun seekTo(positionMs: Long) {
        currentPositionMs = positionMs
        calls.add("seekTo($positionMs)")
    }

    override fun release() {
        releaseCount++
        calls.add("release()")
        throwOnRelease?.let { throw it }
    }
}

/** Pure-JVM fake [PlayerTransportFactory] tracking created transports. */
internal class FakePlayerTransportFactory(
    private val faultForSlot: (String) -> Throwable? = { null },
) : PlayerTransportFactory {
    val created: MutableList<FakePlayerTransport> = mutableListOf()

    override fun create(
        slotId: String,
        audioSessionId: Int,
    ): PlayerTransport =
        FakePlayerTransport(
            slotId = slotId,
            audioSessionId = audioSessionId,
            throwOnRelease = faultForSlot(slotId),
        ).also { created.add(it) }
}

/** Pure-JVM fake [AudioFocusPort] with programmable grant results and event injection. */
internal class FakeAudioFocusPort(
    var nextGrant: FocusGrant = FocusGrant.GRANTED,
) : AudioFocusPort {
    var requestCount: Int = 0
        private set
    var abandonCount: Int = 0
        private set
    var hasFocus: Boolean = false
        private set

    private var activeListener: ((FocusEvent) -> Unit)? = null

    override fun requestFocus(listener: (FocusEvent) -> Unit): FocusGrant {
        requestCount++
        activeListener = listener
        val grant = nextGrant
        hasFocus = (grant == FocusGrant.GRANTED)
        return grant
    }

    override fun abandonFocus() {
        if (!hasFocus && activeListener == null) return
        abandonCount++
        hasFocus = false
        activeListener = null
    }

    fun emit(event: FocusEvent) {
        if (event == FocusEvent.GAIN) {
            hasFocus = true
        } else if (event == FocusEvent.LOSS) {
            hasFocus = false
        }
        activeListener?.invoke(event)
    }
}

/** Deterministic monotonic clock for pure-JVM tests. */
internal class FakePlaybackClock(
    private var nowMs: Long = 0L,
) : PlaybackClock {
    override fun monotonicMillis(): Long = nowMs

    fun advanceBy(deltaMs: Long) {
        require(deltaMs >= 0L) { "Monotonic clock cannot move backwards: $deltaMs" }
        nowMs += deltaMs
    }
}
