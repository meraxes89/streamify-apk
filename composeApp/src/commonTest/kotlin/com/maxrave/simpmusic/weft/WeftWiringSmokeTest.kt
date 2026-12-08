package com.maxrave.simpmusic.weft

import dev.weft.WeftAtomicWakeChannel
import dev.weft.WeftSlotChannel
import dev.weft.playhead.WeftPlayheadChannel
import dev.weft.playhead.WeftPlayheadConfig
import dev.weft.playhead.WeftPlayheadExtrapolator
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class WeftWiringSmokeTest {
    @Test
    fun playheadChannelAndExtrapolatorRoundTripAcrossKmp() {
        val channel = WeftPlayheadChannel(maxReaders = 4)
        val reader = channel.createReader()
        try {
            val extrapolator = WeftPlayheadExtrapolator(WeftPlayheadConfig.Sweep)

            channel.publish(
                positionMs = 12_000L,
                durationMs = 180_000L,
                speed = 1.0f,
                isPlaying = true,
                prodTsNs = 1_000_000_000L,
            )

            val slot = reader.claimNext(-1)
            assertTrue(slot >= 0, "Expected claimed playhead slot >= 0")

            val prodTsNs = reader.slotProdTimestampNs(slot)
            val changed =
                extrapolator.ingestSlot(
                    buf = reader.byteView(slot),
                    prodTsNs = prodTsNs,
                    frameTimeNanos = 1_016_000_000L,
                )
            assertTrue(changed)
            assertTrue(extrapolator.isPlaying)
            assertEquals(180_000L, extrapolator.durationMs)
            assertTrue(extrapolator.positionMs >= 12_000L)

            channel.publishSeek(
                positionMs = 3_000L,
                durationMs = 180_000L,
                speed = 1.0f,
                isPlaying = false,
                prodTsNs = 2_000_000_000L,
            )
            val seekSlot = reader.claimNext(slot)
            assertTrue(seekSlot >= 0)
            extrapolator.ingestSlot(
                buf = reader.byteView(seekSlot),
                prodTsNs = reader.slotProdTimestampNs(seekSlot),
                frameTimeNanos = 2_000_000_000L,
            )
            assertEquals(3_000L, extrapolator.positionMs)
            assertEquals(1, extrapolator.seekEpoch)
            reader.releaseSlot(seekSlot)
        } finally {
            (reader as? AutoCloseable)?.close()
            channel.close()
        }
    }

    @Test
    fun slotChannelAndWakeChannelRoundTripZeroCopyViews() {
        val wake = WeftAtomicWakeChannel()
        val channel = WeftSlotChannel(slotBytes = 16, maxReaders = 2)
        val reader = channel.createReader()
        try {
            val wSlot = channel.acquireWriteSlot()
            channel.floatView(wSlot).put(0, 42.5f)
            channel.intView(wSlot).put(1, 7)
            channel.publishAndNext(prodTsNs = 5_000_000L, payloadBytes = 16)
            wake.wakeIfParked()

            val rSlot = reader.claimNext(-1)
            assertTrue(rSlot >= 0)
            assertEquals(42.5f, reader.floatView(rSlot).get(0))
            assertEquals(7, reader.intView(rSlot).get(1))
            reader.releaseSlot(rSlot)
        } finally {
            (reader as? AutoCloseable)?.close()
            channel.close()
        }
    }
}