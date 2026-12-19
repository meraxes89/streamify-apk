package com.maxrave.domain.data.model.network

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlin.concurrent.Volatile

/**
 * Priority class for client-side network traffic (S12 P0-2).
 *
 * JioSaavn search/upgrade discovery ([P0_SAAVN_SEARCH]) and active/hot-swap
 * playback ([P0_ACTIVE_MEDIA], [P1_TRANSITION_MEDIA]) are never shed, paused,
 * or throttled. Only speculative non-Saavn probes ([P2_SPECULATIVE]) and
 * background/precache traffic ([P3_PRECACHE], [P4_BACKGROUND]) yield under
 * playback pressure.
 */
enum class TrafficClass {
    /** Active player media bytes (YouTube & JioSaavn): zero-overhead passthrough. */
    P0_ACTIVE_MEDIA,

    /** JioSaavn search, by-id lookup, and detached upgrade race: never throttled or shed. */
    P0_SAAVN_SEARCH,

    /** Seek fetch, hot-swap secondary player (including Saavn), and crossfade incoming. */
    P1_TRANSITION_MEDIA,

    /** Non-Saavn speculative work (e.g. inline HEAD health probes): shed under CRITICAL. */
    P2_SPECULATIVE,

    /** Next-track precache, waveform reads, lyrics: paused under CRITICAL, paced under ELEVATED. */
    P3_PRECACHE,

    /** Artwork (Coil), canvas, metadata prefetch, library scan: deferred under CRITICAL. */
    P4_BACKGROUND,
    ;

    /** True for classes that must never be blocked, shed, or byte-paced. */
    val isExemptFromThrottling: Boolean
        get() =
            this == P0_ACTIVE_MEDIA ||
                this == P0_SAAVN_SEARCH ||
                this == P1_TRANSITION_MEDIA
}

/**
 * Pressure state driven by the active player's real buffer runway and state.
 */
enum class PlaybackPressure {
    /** Buffering, cold-starting, or buffered runway below 4 s (with 1.5 s exit hysteresis). */
    CRITICAL,

    /** Playing smoothly with 4 s to 15 s of buffered runway. */
    ELEVATED,

    /** At least 15 s buffered, or idle/paused. */
    CRUISING,
}

/**
 * Conservative network quality classification used by `AdaptiveLoadControl`.
 */
enum class NetworkTier {
    /** Unmetered Wi-Fi, strong observed throughput, no recent rebuffer. */
    FAST_UNMETERED,

    /** Metered cellular or moderate Wi-Fi. */
    STANDARD,

    /** Slow throughput, legacy cellular, or recent rebuffer demotion. */
    DEGRADED,
}

/**
 * Role-scoped buffer sizing profile for ExoPlayer instances.
 */
enum class PlayerRole {
    /** Currently audible main player. */
    ACTIVE,

    /** Hot-swap secondary or crossfade incoming player. */
    HOT_SWAP_OR_CROSSFADE,

    /** Next-track precache player. */
    PRECACHE,
}

/** Immutable snapshot of S12 P0-2 network arbitration & QoE telemetry. */
data class NetworkTelemetrySnapshot(
    val ttffMs: Long = 0L,
    val rebufferCount: Long = 0L,
    val rebufferDurationMs: Long = 0L,
    val chatterRebufferCount: Long = 0L,
    val nonP0BytesDuringCritical: Long = 0L,
    val p0GateWaitMs: Long = 0L,
    val bytesByClass: Map<TrafficClass, Long> = emptyMap(),
    val shedCountByClass: Map<TrafficClass, Long> = emptyMap(),
)

/**
 * Lock-free-style telemetry accumulator backed by [MutableStateFlow.update]
 * so it stays pure `commonMain` across all KMP targets.
 */
class NetworkTelemetry {
    private val state = MutableStateFlow(NetworkTelemetrySnapshot())
    private var lastRebufferAtMs: Long = -1L

    fun recordTtff(ms: Long) {
        if (ms < 0L) return
        state.update { it.copy(ttffMs = ms) }
    }

    fun recordBytes(
        trafficClass: TrafficClass,
        bytes: Long,
        pressure: PlaybackPressure,
    ) {
        if (bytes <= 0L) return
        state.update { cur ->
            val nextBytes = cur.bytesByClass.toMutableMap()
            nextBytes[trafficClass] = (nextBytes[trafficClass] ?: 0L) + bytes
            val leakedDuringCritical =
                if (pressure == PlaybackPressure.CRITICAL && !trafficClass.isExemptFromThrottling) {
                    cur.nonP0BytesDuringCritical + bytes
                } else {
                    cur.nonP0BytesDuringCritical
                }
            cur.copy(
                bytesByClass = nextBytes,
                nonP0BytesDuringCritical = leakedDuringCritical,
            )
        }
    }

    fun recordShed(trafficClass: TrafficClass) {
        state.update { cur ->
            val nextSheds = cur.shedCountByClass.toMutableMap()
            nextSheds[trafficClass] = (nextSheds[trafficClass] ?: 0L) + 1L
            cur.copy(shedCountByClass = nextSheds)
        }
    }

    fun recordRebuffer(
        durationMs: Long,
        nowMs: Long,
    ) {
        val isChatter = lastRebufferAtMs >= 0L && (nowMs - lastRebufferAtMs) in 0L..CHATTER_WINDOW_MS
        lastRebufferAtMs = nowMs
        state.update { cur ->
            cur.copy(
                rebufferCount = cur.rebufferCount + 1L,
                rebufferDurationMs = cur.rebufferDurationMs + durationMs.coerceAtLeast(0L),
                chatterRebufferCount = if (isChatter) cur.chatterRebufferCount + 1L else cur.chatterRebufferCount,
            )
        }
    }

    fun recordP0GateWait(waitMs: Long) {
        if (waitMs <= 0L) return
        state.update { it.copy(p0GateWaitMs = it.p0GateWaitMs + waitMs) }
    }

    fun snapshot(): NetworkTelemetrySnapshot = state.value

    fun reset() {
        lastRebufferAtMs = -1L
        state.value = NetworkTelemetrySnapshot()
    }

    companion object {
        const val CHATTER_WINDOW_MS = 5_000L
    }
}

/**
 * Pure-Kotlin admission and byte-pacing controller for S12 P0-2.
 */
interface NetworkArbitrator {
    val pressure: StateFlow<PlaybackPressure>
    val telemetry: NetworkTelemetry

    /** Updates the current [PlaybackPressure] from active player runway and state. */
    fun reportActivePlayback(
        bufferedMs: Long,
        isPlaying: Boolean,
        isRebuffering: Boolean,
        nowMs: Long = 0L,
    )

    /** Returns true when a request in [trafficClass] may open a socket / start work. */
    fun shouldAdmit(trafficClass: TrafficClass): Boolean

    /**
     * Pure byte-allowance decision for an in-flight read of [requestedBytes].
     * Returns full [requestedBytes] for exempt classes ([TrafficClass.P0_ACTIVE_MEDIA],
     * [TrafficClass.P0_SAAVN_SEARCH], [TrafficClass.P1_TRANSITION_MEDIA]), `0` when the
     * class is paused under [PlaybackPressure.CRITICAL], and a capped chunk size when
     * paced under [PlaybackPressure.ELEVATED].
     */
    fun pacedByteAllowance(
        trafficClass: TrafficClass,
        requestedBytes: Int,
    ): Int

    /** True when an in-flight read loop for [trafficClass] should pause/yield. */
    fun shouldPreemptRead(trafficClass: TrafficClass): Boolean

    /** Records observed bytes for [trafficClass] under the current pressure state. */
    fun recordBytes(
        trafficClass: TrafficClass,
        bytes: Long,
    ) {
        telemetry.recordBytes(trafficClass, bytes, pressure.value)
    }
}

/**
 * Default state-driven [NetworkArbitrator].
 *
 * Invariants:
 * - [TrafficClass.P0_ACTIVE_MEDIA], [TrafficClass.P0_SAAVN_SEARCH], and
 *   [TrafficClass.P1_TRANSITION_MEDIA] are ALWAYS admitted and never byte-capped.
 * - Leaving [PlaybackPressure.CRITICAL] requires staying above
 *   [CRITICAL_THRESHOLD_MS] for at least [CRITICAL_EXIT_HYSTERESIS_MS] to prevent flapping.
 */
class DefaultNetworkArbitrator(
    private val elevatedP3ChunkCapBytes: Int = ELEVATED_P3_CHUNK_CAP_BYTES,
    private val elevatedP4ChunkCapBytes: Int = ELEVATED_P4_CHUNK_CAP_BYTES,
) : NetworkArbitrator {
    private val _pressure = MutableStateFlow(PlaybackPressure.CRUISING)
    override val pressure: StateFlow<PlaybackPressure> = _pressure.asStateFlow()
    override val telemetry: NetworkTelemetry = NetworkTelemetry()

    @Volatile
    private var healthySinceMs: Long = -1L

    override fun reportActivePlayback(
        bufferedMs: Long,
        isPlaying: Boolean,
        isRebuffering: Boolean,
        nowMs: Long,
    ) {
        val current = _pressure.value
        val next =
            when {
                isRebuffering || (isPlaying && bufferedMs < CRITICAL_THRESHOLD_MS) -> {
                    healthySinceMs = -1L
                    PlaybackPressure.CRITICAL
                }
                !isPlaying -> {
                    healthySinceMs = -1L
                    PlaybackPressure.CRUISING
                }
                current == PlaybackPressure.CRITICAL -> {
                    if (healthySinceMs < 0L) {
                        healthySinceMs = nowMs
                        PlaybackPressure.CRITICAL
                    } else if (nowMs - healthySinceMs >= CRITICAL_EXIT_HYSTERESIS_MS) {
                        healthySinceMs = -1L
                        if (bufferedMs >= CRUISING_THRESHOLD_MS) {
                            PlaybackPressure.CRUISING
                        } else {
                            PlaybackPressure.ELEVATED
                        }
                    } else {
                        PlaybackPressure.CRITICAL
                    }
                }
                bufferedMs >= CRUISING_THRESHOLD_MS -> PlaybackPressure.CRUISING
                else -> PlaybackPressure.ELEVATED
            }
        if (next != current) {
            _pressure.value = next
        }
    }

    override fun shouldAdmit(trafficClass: TrafficClass): Boolean {
        if (trafficClass.isExemptFromThrottling) return true
        val admitted =
            when (_pressure.value) {
                PlaybackPressure.CRITICAL -> false
                PlaybackPressure.ELEVATED -> true
                PlaybackPressure.CRUISING -> true
            }
        if (!admitted) {
            telemetry.recordShed(trafficClass)
        }
        return admitted
    }

    override fun pacedByteAllowance(
        trafficClass: TrafficClass,
        requestedBytes: Int,
    ): Int {
        if (requestedBytes <= 0) return 0
        if (trafficClass.isExemptFromThrottling) return requestedBytes
        return when (_pressure.value) {
            PlaybackPressure.CRITICAL -> 0
            PlaybackPressure.ELEVATED ->
                when (trafficClass) {
                    TrafficClass.P3_PRECACHE -> requestedBytes.coerceAtMost(elevatedP3ChunkCapBytes)
                    TrafficClass.P4_BACKGROUND -> requestedBytes.coerceAtMost(elevatedP4ChunkCapBytes)
                    else -> requestedBytes
                }
            PlaybackPressure.CRUISING -> requestedBytes
        }
    }

    override fun shouldPreemptRead(trafficClass: TrafficClass): Boolean =
        !trafficClass.isExemptFromThrottling && _pressure.value == PlaybackPressure.CRITICAL

    companion object {
        const val CRITICAL_THRESHOLD_MS = 4_000L
        const val CRUISING_THRESHOLD_MS = 15_000L
        const val CRITICAL_EXIT_HYSTERESIS_MS = 1_500L
        const val ELEVATED_P3_CHUNK_CAP_BYTES = 32 * 1024
        const val ELEVATED_P4_CHUNK_CAP_BYTES = 16 * 1024
    }
}

/** No-op arbitrator for targets or tests that do not wire active arbitration. */
object PassThroughNetworkArbitrator : NetworkArbitrator {
    private val _pressure = MutableStateFlow(PlaybackPressure.CRUISING)
    override val pressure: StateFlow<PlaybackPressure> = _pressure.asStateFlow()
    override val telemetry: NetworkTelemetry = NetworkTelemetry()

    override fun reportActivePlayback(
        bufferedMs: Long,
        isPlaying: Boolean,
        isRebuffering: Boolean,
        nowMs: Long,
    ) = Unit

    override fun shouldAdmit(trafficClass: TrafficClass): Boolean = true

    override fun pacedByteAllowance(
        trafficClass: TrafficClass,
        requestedBytes: Int,
    ): Int = requestedBytes.coerceAtLeast(0)

    override fun shouldPreemptRead(trafficClass: TrafficClass): Boolean = false
}
