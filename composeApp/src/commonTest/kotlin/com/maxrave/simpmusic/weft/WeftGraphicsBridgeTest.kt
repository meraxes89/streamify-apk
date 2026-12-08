package com.maxrave.simpmusic.weft

import androidx.compose.ui.graphics.TileMode
import com.streamify.graphics.api.packFftBinsLittleEndian
import com.streamify.graphics.visualizer.FftDataTexture
import dev.weft.WeftSlotChannel
import dev.weft.compose.WeftBlurCache
import dev.weft.compose.pacer.WeftClaimGate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WeftGraphicsBridgeTest {
    @Test
    fun blurCacheEnforcesMinVisibleRadiusAndQuantizedBuckets() {
        val cache =
            WeftBlurCache(
                maxRadiusPx = 24f,
                stepPx = 0.5f,
                minVisibleRadiusPx = 0.5f,
                edgeTreatment = TileMode.Clamp,
            )
        assertNull(cache.getOrNull(0f))
        assertNull(cache.getOrNull(0.25f))
        // Prewarm is safe on all platforms (no-op below Android API 31, warm pool elsewhere)
        cache.prewarm()
        cache.clear()
    }

    @Test
    fun packFftBinsLittleEndianEncodesAABBGGRRAndResamples() {
        val channel = WeftSlotChannel(slotBytes = FftDataTexture.FFT_BIN_COUNT * 4, maxReaders = 1)
        val reader = channel.createReader()
        try {
            val wSlot = channel.acquireWriteSlot()
            packFftBinsLittleEndian(
                source = floatArrayOf(0f, 1f),
                ints = channel.intView(wSlot),
                intOffset = 0,
                binCount = FftDataTexture.FFT_BIN_COUNT,
            )
            channel.publishAndNext(prodTsNs = 1_000L, payloadBytes = FftDataTexture.FFT_BIN_COUNT * 4)

            val rSlot = reader.claimNext(-1)
            assertTrue(rSlot >= 0)
            val ints = reader.intView(rSlot)
            assertEquals((0xFF shl 24) or 0, ints.get(0))
            assertEquals((0xFF shl 24) or 255, ints.get(FftDataTexture.FFT_BIN_COUNT - 1))
            val midR = ints.get(FftDataTexture.FFT_BIN_COUNT / 2) and 0xFF
            assertTrue(midR in 126..129, "Expected resampled mid bin near 128, got $midR")
            reader.releaseSlot(rSlot)
        } finally {
            (reader as? AutoCloseable)?.close()
            channel.close()
        }
    }

    @Test
    fun claimGatePacesByMonotonicEpochAndAdaptsUnderGpuPressure() {
        val gate =
            WeftClaimGate(
                minIntervalNanos = 16_666_667L,
                cadenceDivisor = 2,
                frameBudgetNanos = 6_000_000L,
                maxAdaptiveDivisor = 4,
            )
        assertTrue(gate.shouldRecord(1L, 0L))
        gate.markRecorded(1L, 0L)

        // Epoch delta < 2 blocked
        assertFalse(gate.shouldRecord(2L, 20_000_000L))
        // Epoch delta == 2 and interval >= 16.6ms allowed
        assertTrue(gate.shouldRecord(3L, 20_000_000L))
        gate.markRecorded(3L, 20_000_000L)

        // 3 consecutive hot frames (> 80% of 6ms = 4.8ms) step cadence 2x -> 4x
        gate.reportFrameDurationNanos(5_500_000L)
        gate.reportFrameDurationNanos(5_500_000L)
        gate.reportFrameDurationNanos(5_500_000L)

        assertFalse(gate.shouldRecord(5L, 60_000_000L))
        assertTrue(gate.shouldRecord(7L, 60_000_000L))
        gate.invalidate()
        assertTrue(gate.shouldRecord(7L, 61_000_000L))
    }
}