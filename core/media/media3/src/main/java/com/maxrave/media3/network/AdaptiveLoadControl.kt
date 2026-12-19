package com.maxrave.media3.network

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.Allocator
import androidx.media3.exoplayer.upstream.DefaultAllocator
import com.maxrave.domain.data.model.network.NetworkTier
import com.maxrave.domain.data.model.network.PlayerRole
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToLong

/** Buffer timing tuple (in milliseconds) produced by [LoadControlPolicy]. */
data class LoadControlDurations(
    val minBufferMs: Long,
    val maxBufferMs: Long,
    val bufferForPlaybackMs: Long,
    val bufferForPlaybackAfterRebufferMs: Long,
) {
    init {
        require(minBufferMs > 0L) { "minBufferMs must be > 0" }
        require(maxBufferMs > minBufferMs) { "maxBufferMs ($maxBufferMs) must be strictly > minBufferMs ($minBufferMs) for hysteresis" }
        require(bufferForPlaybackMs >= 0L) { "bufferForPlaybackMs must be >= 0" }
        require(bufferForPlaybackAfterRebufferMs > 0L) {
            "bufferForPlaybackAfterRebufferMs must be > 0 to prevent stutter loops"
        }
    }
}

/**
 * Pure policy for [NetworkTier] classification (S12 P0-2).
 *
 * Uses three signals and takes the most conservative tier:
 * 1. OS unmetered/metered hint
 * 2. Observed EWMA throughput from Media3 `BandwidthMeter`
 * 3. Recent rebuffer fault memory (last 90 s)
 */
object NetworkTierClassifier {
    const val FAST_BITRATE_THRESHOLD_BPS = 5_000_000L
    const val DEGRADED_BITRATE_THRESHOLD_BPS = 1_500_000L
    const val RECENT_REBUFFER_WINDOW_MS = 90_000L

    fun classify(
        isUnmetered: Boolean,
        estimatedBitrateBps: Long,
        rebufferedWithin90s: Boolean,
    ): NetworkTier {
        val base =
            when {
                estimatedBitrateBps in 1L until DEGRADED_BITRATE_THRESHOLD_BPS -> NetworkTier.DEGRADED
                isUnmetered && (estimatedBitrateBps <= 0L || estimatedBitrateBps >= FAST_BITRATE_THRESHOLD_BPS) ->
                    NetworkTier.FAST_UNMETERED
                else -> NetworkTier.STANDARD
            }
        return if (rebufferedWithin90s) {
            when (base) {
                NetworkTier.FAST_UNMETERED -> NetworkTier.STANDARD
                NetworkTier.STANDARD -> NetworkTier.DEGRADED
                NetworkTier.DEGRADED -> NetworkTier.DEGRADED
            }
        } else {
            base
        }
    }
}

/**
 * Pure role-scoped and network-aware buffer sizing policy (S12 P0-2).
 *
 * Eliminates the legacy `min == max == 200_000 ms` amplification and `0 ms`
 * after-rebuffer stutter loop while keeping fast Wi-Fi startup instant.
 */
object LoadControlPolicy {
    const val REBUFFER_ESCALATION_WINDOW_MS = 60_000L
    const val REBUFFER_RESET_CLEAN_MS = 30_000L
    const val MAX_REBUFFER_RUNWAY_MS = 8_000L

    fun durationsFor(
        role: PlayerRole,
        tier: NetworkTier,
        consecutiveRebuffers: Int = 0,
    ): LoadControlDurations {
        if (role == PlayerRole.HOT_SWAP_OR_CROSSFADE) {
            return LoadControlDurations(
                minBufferMs = 8_000L,
                maxBufferMs = 15_000L,
                bufferForPlaybackMs = 0L,
                bufferForPlaybackAfterRebufferMs = 1_000L,
            )
        }
        if (role == PlayerRole.PRECACHE) {
            return LoadControlDurations(
                minBufferMs = 12_000L,
                maxBufferMs = 20_000L,
                bufferForPlaybackMs = 0L,
                bufferForPlaybackAfterRebufferMs = 1_000L,
            )
        }
        val base =
            when (tier) {
                NetworkTier.FAST_UNMETERED ->
                    LoadControlDurations(
                        minBufferMs = 30_000L,
                        maxBufferMs = 120_000L,
                        bufferForPlaybackMs = 0L,
                        bufferForPlaybackAfterRebufferMs = 1_000L,
                    )
                NetworkTier.STANDARD ->
                    LoadControlDurations(
                        minBufferMs = 25_000L,
                        maxBufferMs = 75_000L,
                        bufferForPlaybackMs = 500L,
                        bufferForPlaybackAfterRebufferMs = 2_500L,
                    )
                NetworkTier.DEGRADED ->
                    LoadControlDurations(
                        minBufferMs = 20_000L,
                        maxBufferMs = 50_000L,
                        bufferForPlaybackMs = 1_250L,
                        bufferForPlaybackAfterRebufferMs = 4_500L,
                    )
            }
        val multiplier =
            when {
                consecutiveRebuffers <= 0 -> 1.0
                consecutiveRebuffers == 1 -> 1.5
                else -> 2.0
            }
        val escalatedAfterRebuffer =
            (base.bufferForPlaybackAfterRebufferMs * multiplier)
                .roundToLong()
                .coerceAtMost(MAX_REBUFFER_RUNWAY_MS)
        return base.copy(bufferForPlaybackAfterRebufferMs = escalatedAfterRebuffer)
    }
}

/**
 * Dynamic, role-scoped Media3 [LoadControl] that reads [NetworkTier] without
 * rebuilding ExoPlayer on connectivity changes (S12 P0-2).
 */
@UnstableApi
class AdaptiveLoadControl(
    val role: PlayerRole,
    private val tierProvider: () -> NetworkTier = { NetworkTier.STANDARD },
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val allocator: DefaultAllocator = DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE),
) : LoadControl {
    // Lazily populated so tierProvider() is not invoked during <init>, avoiding
    // Kotlin property initialization-order NPEs when callers capture sibling fields.
    private val currentTier = AtomicReference<NetworkTier?>(null)
    private val consecutiveRebuffers = AtomicInteger(0)
    private val lastRebufferAtMs = AtomicLong(-1L)
    private var isBufferingHysteresisActive = false

    fun refreshTier(): NetworkTier {
        val next = tierProvider()
        currentTier.set(next)
        return next
    }

    fun recordRebuffer() {
        val now = nowMs()
        val prev = lastRebufferAtMs.getAndSet(now)
        if (prev >= 0L && (now - prev) in 0L..LoadControlPolicy.REBUFFER_ESCALATION_WINDOW_MS) {
            consecutiveRebuffers.updateAndGet { (it + 1).coerceAtMost(2) }
        } else {
            consecutiveRebuffers.set(1)
        }
        refreshTier()
    }

    fun recordCleanPlaybackTick() {
        val prev = lastRebufferAtMs.get()
        if (prev >= 0L && (nowMs() - prev) >= LoadControlPolicy.REBUFFER_RESET_CLEAN_MS) {
            consecutiveRebuffers.set(0)
        }
    }

    fun currentDurations(): LoadControlDurations =
        LoadControlPolicy.durationsFor(
            role = role,
            tier = currentTier.get() ?: refreshTier(),
            consecutiveRebuffers = consecutiveRebuffers.get(),
        )

    override fun onPrepared(playerId: PlayerId) {
        allocator.reset()
        isBufferingHysteresisActive = false
        refreshTier()
    }

    override fun onTracksSelected(
        parameters: LoadControl.Parameters,
        trackGroups: TrackGroupArray,
        trackSelections: Array<out ExoTrackSelection>,
    ) = Unit

    override fun onStopped(playerId: PlayerId) {
        isBufferingHysteresisActive = false
        allocator.reset()
    }

    override fun onReleased(playerId: PlayerId) {
        isBufferingHysteresisActive = false
        allocator.reset()
    }

    override fun getAllocator(playerId: PlayerId): Allocator = allocator

    override fun getBackBufferDurationUs(playerId: PlayerId): Long = 0L

    override fun retainBackBufferFromKeyframe(playerId: PlayerId): Boolean = false

    override fun shouldContinueLoading(parameters: LoadControl.Parameters): Boolean {
        val durations =
            LoadControlPolicy.durationsFor(
                role = role,
                tier = refreshTier(),
                consecutiveRebuffers = consecutiveRebuffers.get(),
            )
        val bufferedMs = parameters.bufferedDurationUs / 1_000L
        val playbackSpeed = parameters.playbackSpeed.coerceAtLeast(1f)
        val minMs = (durations.minBufferMs / playbackSpeed).toLong()
        val maxMs = (durations.maxBufferMs / playbackSpeed).toLong()

        isBufferingHysteresisActive =
            when {
                bufferedMs < minMs -> true
                bufferedMs > maxMs -> false
                else -> isBufferingHysteresisActive
            }
        return isBufferingHysteresisActive
    }

    override fun shouldStartPlayback(parameters: LoadControl.Parameters): Boolean {
        val durations =
            LoadControlPolicy.durationsFor(
                role = role,
                tier = refreshTier(),
                consecutiveRebuffers = consecutiveRebuffers.get(),
            )
        val bufferedMs = parameters.bufferedDurationUs / 1_000L
        val minRunwayMs =
            if (parameters.rebuffering) {
                durations.bufferForPlaybackAfterRebufferMs
            } else {
                durations.bufferForPlaybackMs
            }
        val adjustedRunwayMs = (minRunwayMs * parameters.playbackSpeed.coerceAtLeast(1f)).toLong()
        return adjustedRunwayMs <= 0L || bufferedMs >= adjustedRunwayMs
    }
}
