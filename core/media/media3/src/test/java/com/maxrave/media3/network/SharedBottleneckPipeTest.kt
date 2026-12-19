package com.maxrave.media3.network

import com.maxrave.domain.data.model.network.DefaultNetworkArbitrator
import com.maxrave.domain.data.model.network.NetworkTier
import com.maxrave.domain.data.model.network.PlaybackPressure
import com.maxrave.domain.data.model.network.PlayerRole
import com.maxrave.domain.data.model.network.TrafficClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Deterministic shared-pipe harness verifying S12 P0-2 arbitration scenarios
 * without requiring real radio links or `tc netem`.
 */
class SharedBottleneckPipeTest {
    private class SharedBottleneckPipe(
        private val arbitrator: DefaultNetworkArbitrator,
        var bandwidthBps: Long,
    ) {
        fun tryTransfer(
            trafficClass: TrafficClass,
            requestedBytes: Int,
        ): Int {
            if (bandwidthBps <= 0L && !trafficClass.isExemptFromThrottling) return 0
            if (!arbitrator.shouldAdmit(trafficClass)) return 0
            val allowed = arbitrator.pacedByteAllowance(trafficClass, requestedBytes)
            if (allowed > 0) {
                arbitrator.recordBytes(trafficClass, allowed.toLong())
            }
            return allowed
        }
    }

    @Test
    fun scenario1_fastWifiAllowsAllClassesWithoutThrottling() {
        val arb = DefaultNetworkArbitrator()
        val pipe = SharedBottleneckPipe(arb, bandwidthBps = 20_000_000L)
        arb.reportActivePlayback(bufferedMs = 25_000L, isPlaying = true, isRebuffering = false, nowMs = 0L)

        assertEquals(65_536, pipe.tryTransfer(TrafficClass.P0_ACTIVE_MEDIA, 65_536))
        assertEquals(16_384, pipe.tryTransfer(TrafficClass.P0_SAAVN_SEARCH, 16_384))
        assertEquals(65_536, pipe.tryTransfer(TrafficClass.P3_PRECACHE, 65_536))
        assertEquals(65_536, pipe.tryTransfer(TrafficClass.P4_BACKGROUND, 65_536))
        assertEquals(0L, arb.telemetry.snapshot().nonP0BytesDuringCritical)
    }

    @Test
    fun scenario2_congestedLteStormProtectsActiveAndSaavnWhileSheddingBackground() {
        val arb = DefaultNetworkArbitrator()
        val pipe = SharedBottleneckPipe(arb, bandwidthBps = 350_000L)
        arb.reportActivePlayback(bufferedMs = 1_500L, isPlaying = true, isRebuffering = false, nowMs = 0L)
        assertEquals(PlaybackPressure.CRITICAL, arb.pressure.value)

        // Active playback and JioSaavn search pass straight through.
        assertEquals(32_768, pipe.tryTransfer(TrafficClass.P0_ACTIVE_MEDIA, 32_768))
        assertEquals(8_192, pipe.tryTransfer(TrafficClass.P0_SAAVN_SEARCH, 8_192))

        // Speculative non-Saavn probe, precache, and artwork yield 0 bytes.
        assertEquals(0, pipe.tryTransfer(TrafficClass.P2_SPECULATIVE, 1_024))
        assertEquals(0, pipe.tryTransfer(TrafficClass.P3_PRECACHE, 65_536))
        assertEquals(0, pipe.tryTransfer(TrafficClass.P4_BACKGROUND, 150_000))

        val snap = arb.telemetry.snapshot()
        assertEquals(0L, snap.nonP0BytesDuringCritical)
        assertEquals(0L, snap.p0GateWaitMs)
        assertEquals(1L, snap.shedCountByClass[TrafficClass.P2_SPECULATIVE])
    }

    @Test
    fun scenario3_tunnelBlackoutHoldsPrecacheUntilRunwayRecovers() {
        val arb = DefaultNetworkArbitrator()
        val pipe = SharedBottleneckPipe(arb, bandwidthBps = 0L)
        arb.reportActivePlayback(bufferedMs = 0L, isPlaying = true, isRebuffering = true, nowMs = 0L)
        assertTrue(arb.shouldPreemptRead(TrafficClass.P3_PRECACHE))

        // Signal returns at 400 kbps, buffer climbs past 4 s, still inside hysteresis.
        pipe.bandwidthBps = 400_000L
        arb.reportActivePlayback(bufferedMs = 5_000L, isPlaying = true, isRebuffering = false, nowMs = 1_000L)
        assertTrue(arb.shouldPreemptRead(TrafficClass.P3_PRECACHE))

        // Past 1.5 s hysteresis -> ELEVATED, precache resumes paced.
        arb.reportActivePlayback(bufferedMs = 5_000L, isPlaying = true, isRebuffering = false, nowMs = 2_600L)
        assertFalse(arb.shouldPreemptRead(TrafficClass.P3_PRECACHE))
        assertEquals(
            DefaultNetworkArbitrator.ELEVATED_P3_CHUNK_CAP_BYTES,
            pipe.tryTransfer(TrafficClass.P3_PRECACHE, 128 * 1024),
        )
    }

    @Test
    fun scenario4_hotSwapUnderLoadKeepsP1ExemptWhileP4Yields() {
        val arb = DefaultNetworkArbitrator()
        val pipe = SharedBottleneckPipe(arb, bandwidthBps = 500_000L)
        arb.reportActivePlayback(bufferedMs = 2_500L, isPlaying = true, isRebuffering = false, nowMs = 0L)

        // Hot-swap secondary (P1) stays exempt; P4 yields immediately.
        assertEquals(32_768, pipe.tryTransfer(TrafficClass.P1_TRANSITION_MEDIA, 32_768))
        assertEquals(0, pipe.tryTransfer(TrafficClass.P4_BACKGROUND, 65_536))

        // Secondary player LoadControl stays capped to 15 s instead of 200 s.
        val swapDurations = LoadControlPolicy.durationsFor(PlayerRole.HOT_SWAP_OR_CROSSFADE, NetworkTier.DEGRADED)
        assertEquals(15_000L, swapDurations.maxBufferMs)
    }
}
