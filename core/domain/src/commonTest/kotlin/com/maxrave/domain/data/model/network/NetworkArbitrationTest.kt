package com.maxrave.domain.data.model.network

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NetworkArbitrationTest {
    @Test
    fun jioSaavnSearchAndActiveMediaAreNeverThrottledOrShedUnderCritical() {
        val arbitrator = DefaultNetworkArbitrator()
        arbitrator.reportActivePlayback(bufferedMs = 500L, isPlaying = true, isRebuffering = true, nowMs = 0L)
        assertEquals(PlaybackPressure.CRITICAL, arbitrator.pressure.value)

        // Hard invariant: P0 active playback, JioSaavn search/race, and P1 hot-swap/transition
        // are NEVER shed, preempted, or byte-capped.
        listOf(
            TrafficClass.P0_ACTIVE_MEDIA,
            TrafficClass.P0_SAAVN_SEARCH,
            TrafficClass.P1_TRANSITION_MEDIA,
        ).forEach { exempt ->
            assertTrue(arbitrator.shouldAdmit(exempt), "$exempt must always be admitted")
            assertFalse(arbitrator.shouldPreemptRead(exempt), "$exempt must never be preempted")
            assertEquals(65_536, arbitrator.pacedByteAllowance(exempt, 65_536), "$exempt must never be byte-capped")
        }
        assertEquals(0L, arbitrator.telemetry.snapshot().shedCountByClass.values.sum())
    }

    @Test
    fun nonExemptClassesShedAndPauseUnderCritical() {
        val arbitrator = DefaultNetworkArbitrator()
        arbitrator.reportActivePlayback(bufferedMs = 1_000L, isPlaying = true, isRebuffering = false, nowMs = 100L)
        assertEquals(PlaybackPressure.CRITICAL, arbitrator.pressure.value)

        assertFalse(arbitrator.shouldAdmit(TrafficClass.P2_SPECULATIVE))
        assertFalse(arbitrator.shouldAdmit(TrafficClass.P3_PRECACHE))
        assertFalse(arbitrator.shouldAdmit(TrafficClass.P4_BACKGROUND))

        assertTrue(arbitrator.shouldPreemptRead(TrafficClass.P3_PRECACHE))
        assertTrue(arbitrator.shouldPreemptRead(TrafficClass.P4_BACKGROUND))
        assertEquals(0, arbitrator.pacedByteAllowance(TrafficClass.P3_PRECACHE, 65_536))
        assertEquals(0, arbitrator.pacedByteAllowance(TrafficClass.P4_BACKGROUND, 65_536))

        val snap = arbitrator.telemetry.snapshot()
        assertEquals(1L, snap.shedCountByClass[TrafficClass.P2_SPECULATIVE])
        assertEquals(1L, snap.shedCountByClass[TrafficClass.P3_PRECACHE])
        assertEquals(1L, snap.shedCountByClass[TrafficClass.P4_BACKGROUND])
    }

    @Test
    fun criticalExitUsesHysteresisToPreventFlapping() {
        val arbitrator = DefaultNetworkArbitrator()
        arbitrator.reportActivePlayback(bufferedMs = 2_000L, isPlaying = true, isRebuffering = false, nowMs = 0L)
        assertEquals(PlaybackPressure.CRITICAL, arbitrator.pressure.value)

        // Healthy reading starts hysteresis timer, must remain CRITICAL until 1.5 s elapses.
        arbitrator.reportActivePlayback(bufferedMs = 6_000L, isPlaying = true, isRebuffering = false, nowMs = 1_000L)
        assertEquals(PlaybackPressure.CRITICAL, arbitrator.pressure.value)

        arbitrator.reportActivePlayback(bufferedMs = 6_000L, isPlaying = true, isRebuffering = false, nowMs = 2_499L)
        assertEquals(PlaybackPressure.CRITICAL, arbitrator.pressure.value)

        arbitrator.reportActivePlayback(bufferedMs = 6_000L, isPlaying = true, isRebuffering = false, nowMs = 2_500L)
        assertEquals(PlaybackPressure.ELEVATED, arbitrator.pressure.value)

        // Under ELEVATED, P3/P4 are paced to chunk caps while P0/Saavn stay uncapped.
        assertEquals(DefaultNetworkArbitrator.ELEVATED_P3_CHUNK_CAP_BYTES, arbitrator.pacedByteAllowance(TrafficClass.P3_PRECACHE, 128 * 1024))
        assertEquals(DefaultNetworkArbitrator.ELEVATED_P4_CHUNK_CAP_BYTES, arbitrator.pacedByteAllowance(TrafficClass.P4_BACKGROUND, 128 * 1024))
        assertEquals(128 * 1024, arbitrator.pacedByteAllowance(TrafficClass.P0_SAAVN_SEARCH, 128 * 1024))

        arbitrator.reportActivePlayback(bufferedMs = 20_000L, isPlaying = true, isRebuffering = false, nowMs = 3_000L)
        assertEquals(PlaybackPressure.CRUISING, arbitrator.pressure.value)
        assertEquals(128 * 1024, arbitrator.pacedByteAllowance(TrafficClass.P3_PRECACHE, 128 * 1024))
    }

    @Test
    fun telemetryTracksNonP0CriticalLeaksAndChatterRebuffers() {
        val telemetry = NetworkTelemetry()
        telemetry.recordBytes(TrafficClass.P0_ACTIVE_MEDIA, 50_000L, PlaybackPressure.CRITICAL)
        telemetry.recordBytes(TrafficClass.P0_SAAVN_SEARCH, 12_000L, PlaybackPressure.CRITICAL)
        telemetry.recordBytes(TrafficClass.P3_PRECACHE, 4_096L, PlaybackPressure.CRITICAL)
        telemetry.recordRebuffer(durationMs = 800L, nowMs = 1_000L)
        telemetry.recordRebuffer(durationMs = 900L, nowMs = 3_500L)
        telemetry.recordTtff(ms = 320L)

        val snap = telemetry.snapshot()
        assertEquals(320L, snap.ttffMs)
        assertEquals(4_096L, snap.nonP0BytesDuringCritical)
        assertEquals(2L, snap.rebufferCount)
        assertEquals(1L, snap.chatterRebufferCount)
        assertEquals(1_700L, snap.rebufferDurationMs)
    }
}
