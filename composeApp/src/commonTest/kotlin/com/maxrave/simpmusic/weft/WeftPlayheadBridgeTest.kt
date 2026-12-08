package com.maxrave.simpmusic.weft

import dev.weft.playhead.WeftPlayheadChannel
import dev.weft.playhead.WeftPlayheadConfig
import dev.weft.playhead.WeftPlayheadExtrapolator
import dev.weft.playhead.WeftPlayheadLayout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WeftPlayheadBridgeTest {
    @Test
    fun sweepExtrapolatorAdvancesMonotonicallyAndCapsOnStall() {
        val extrap = WeftPlayheadExtrapolator(WeftPlayheadConfig.Sweep)
        var frameNs = 1_000_000_000L

        assertTrue(
            extrap.ingestValues(
                reportedPositionMs = 1_000L,
                reportedDurationMs = 180_000L,
                reportedSpeed = 1.0f,
                playing = true,
                buffering = false,
                epoch = 0,
                prodTsNs = frameNs,
                frameTimeNanos = frameNs,
            ),
        )

        var prev = extrap.positionExactMs
        for (tick in 1..25) {
            frameNs += 16_670_000L
            extrap.stepIntermediateFrame(frameNs)
            assertTrue(extrap.positionExactMs >= prev, "Playhead stepped backward at tick=$tick")
            prev = extrap.positionExactMs
        }

        // Advancing past maxExtrapolationMs (250 ms) caps cleanly and stops drawing
        frameNs += 500_000_000L
        extrap.stepIntermediateFrame(frameNs)
        assertTrue(extrap.isExtrapolationCapped)
        assertTrue(extrap.positionExactMs <= 1_000.0 + WeftPlayheadConfig.Sweep.maxExtrapolationMs + 1e-3)
    }

    @Test
    fun steadyExtrapolatorSnapsOnSeekAndFreezesWhenPaused() {
        val extrap = WeftPlayheadExtrapolator(WeftPlayheadConfig.Steady)
        val t0 = 5_000_000_000L
        extrap.ingestValues(
            reportedPositionMs = 20_000L,
            reportedDurationMs = 240_000L,
            reportedSpeed = 1.0f,
            playing = true,
            epoch = 0,
            prodTsNs = t0,
            frameTimeNanos = t0,
        )

        // User seek backward (> snapThreshold / new seekEpoch) snaps immediately
        val t1 = t0 + 50_000_000L
        assertTrue(
            extrap.ingestValues(
                reportedPositionMs = 3_500L,
                reportedDurationMs = 240_000L,
                reportedSpeed = 1.0f,
                playing = false,
                epoch = 1,
                prodTsNs = t1,
                frameTimeNanos = t1,
            ),
        )
        assertEquals(3_500L, extrap.positionMs)
        assertFalse(extrap.stepIntermediateFrame(t1 + 16_670_000L))
    }

    @Test
    fun playheadChannelHandlesUnsetDurationAndDiscontinuity() {
        val channel = WeftPlayheadChannel(maxReaders = 2)
        val reader = channel.createReader()
        try {
            // ExoPlayer C.TIME_UNSET (< 0) during initial buffering
            channel.publish(
                positionMs = 0L,
                durationMs = -9_223_372_036_854_775_807L,
                speed = 1.0f,
                isPlaying = false,
                isBuffering = true,
                prodTsNs = 100_000L,
            )
            val s0 = reader.claimNext(-1)
            assertTrue(s0 >= 0)
            val buf0 = reader.byteView(s0)
            assertEquals(0L, WeftPlayheadLayout.readPositionMs(buf0))
            assertTrue(WeftPlayheadLayout.isBuffering(WeftPlayheadLayout.readFlags(buf0)))
            assertFalse(WeftPlayheadLayout.isPlaying(WeftPlayheadLayout.readFlags(buf0)))

            channel.publishSeek(
                positionMs = 45_000L,
                durationMs = 200_000L,
                speed = 1.25f,
                isPlaying = true,
                prodTsNs = 200_000L,
            )
            val s1 = reader.claimNext(s0)
            assertTrue(s1 >= 0)
            val buf1 = reader.byteView(s1)
            assertEquals(45_000L, WeftPlayheadLayout.readPositionMs(buf1))
            assertEquals(200_000L, WeftPlayheadLayout.readDurationMs(buf1))
            assertEquals(1.25f, WeftPlayheadLayout.readSpeed(buf1))
            assertEquals(1, WeftPlayheadLayout.readSeekEpoch(buf1))
            assertTrue(WeftPlayheadLayout.isPlaying(WeftPlayheadLayout.readFlags(buf1)))
            reader.releaseSlot(s1)
        } finally {
            (reader as? AutoCloseable)?.close()
            channel.close()
        }
    }
}