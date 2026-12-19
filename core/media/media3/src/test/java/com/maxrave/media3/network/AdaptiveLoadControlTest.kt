package com.maxrave.media3.network

import com.maxrave.domain.data.model.network.NetworkTier
import com.maxrave.domain.data.model.network.PlayerRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptiveLoadControlTest {
    @Test
    fun tierClassifierUsesMostConservativeSignal() {
        assertEquals(
            NetworkTier.FAST_UNMETERED,
            NetworkTierClassifier.classify(isUnmetered = true, estimatedBitrateBps = 10_000_000L, rebufferedWithin90s = false),
        )
        // Recent rebuffer demotes FAST_UNMETERED -> STANDARD.
        assertEquals(
            NetworkTier.STANDARD,
            NetworkTierClassifier.classify(isUnmetered = true, estimatedBitrateBps = 10_000_000L, rebufferedWithin90s = true),
        )
        // Slow observed EWMA overrides unmetered Wi-Fi claim.
        assertEquals(
            NetworkTier.DEGRADED,
            NetworkTierClassifier.classify(isUnmetered = true, estimatedBitrateBps = 800_000L, rebufferedWithin90s = false),
        )
        // Metered + recent rebuffer -> DEGRADED.
        assertEquals(
            NetworkTier.DEGRADED,
            NetworkTierClassifier.classify(isUnmetered = false, estimatedBitrateBps = 3_000_000L, rebufferedWithin90s = true),
        )
        // Moderate observed EWMA on unmetered Wi-Fi -> STANDARD (not FAST_UNMETERED).
        assertEquals(
            NetworkTier.STANDARD,
            NetworkTierClassifier.classify(isUnmetered = true, estimatedBitrateBps = 3_000_000L, rebufferedWithin90s = false),
        )
        // Slow observed EWMA on metered cellular -> DEGRADED proactively (before rebuffer).
        assertEquals(
            NetworkTier.DEGRADED,
            NetworkTierClassifier.classify(isUnmetered = false, estimatedBitrateBps = 800_000L, rebufferedWithin90s = false),
        )
    }

    @Test
    fun allRolesMaintainHysteresisAndNonZeroRebufferRunway() {
        PlayerRole.entries.forEach { role ->
            NetworkTier.entries.forEach { tier ->
                val d = LoadControlPolicy.durationsFor(role, tier)
                assertTrue("$role/$tier min must be < max", d.minBufferMs < d.maxBufferMs)
                assertTrue(
                    "$role/$tier after-rebuffer runway must be > 0",
                    d.bufferForPlaybackAfterRebufferMs > 0L,
                )
            }
        }
    }

    @Test
    fun consecutiveRebuffersEscalateAndCapAtEightSeconds() {
        val base = LoadControlPolicy.durationsFor(PlayerRole.ACTIVE, NetworkTier.DEGRADED, consecutiveRebuffers = 0)
        val one = LoadControlPolicy.durationsFor(PlayerRole.ACTIVE, NetworkTier.DEGRADED, consecutiveRebuffers = 1)
        val two = LoadControlPolicy.durationsFor(PlayerRole.ACTIVE, NetworkTier.DEGRADED, consecutiveRebuffers = 2)

        assertEquals(4_500L, base.bufferForPlaybackAfterRebufferMs)
        assertEquals(6_750L, one.bufferForPlaybackAfterRebufferMs)
        assertEquals(LoadControlPolicy.MAX_REBUFFER_RUNWAY_MS, two.bufferForPlaybackAfterRebufferMs)
    }

    @Test
    fun secondaryRolesAreStrictlySmallerThanActiveBuffers() {
        val active = LoadControlPolicy.durationsFor(PlayerRole.ACTIVE, NetworkTier.FAST_UNMETERED)
        val swap = LoadControlPolicy.durationsFor(PlayerRole.HOT_SWAP_OR_CROSSFADE, NetworkTier.FAST_UNMETERED)
        val precache = LoadControlPolicy.durationsFor(PlayerRole.PRECACHE, NetworkTier.FAST_UNMETERED)

        assertEquals(8_000L, swap.minBufferMs)
        assertEquals(15_000L, swap.maxBufferMs)
        assertTrue(swap.maxBufferMs < active.maxBufferMs)

        assertEquals(12_000L, precache.minBufferMs)
        assertEquals(20_000L, precache.maxBufferMs)
        assertTrue(precache.maxBufferMs < active.maxBufferMs)
    }

    @Test
    fun adaptiveLoadControlEscalatesAndResetsWithClock() {
        var now = 1_000L
        val control =
            AdaptiveLoadControl(
                role = PlayerRole.ACTIVE,
                tierProvider = { NetworkTier.STANDARD },
                nowMs = { now },
            )
        assertEquals(2_500L, control.currentDurations().bufferForPlaybackAfterRebufferMs)

        control.recordRebuffer()
        assertEquals(3_750L, control.currentDurations().bufferForPlaybackAfterRebufferMs)

        now += 10_000L
        control.recordRebuffer()
        assertEquals(5_000L, control.currentDurations().bufferForPlaybackAfterRebufferMs)

        // After 30 s of clean playback, multiplier resets to 1.0x.
        now += LoadControlPolicy.REBUFFER_RESET_CLEAN_MS
        control.recordCleanPlaybackTick()
        assertEquals(2_500L, control.currentDurations().bufferForPlaybackAfterRebufferMs)
    }

    @Test
    fun adaptiveLoadControlDoesNotInvokeTierProviderDuringConstruction() {
        var calls = 0
        var lateValue: NetworkTier? = null
        val control =
            AdaptiveLoadControl(
                role = PlayerRole.ACTIVE,
                tierProvider = {
                    calls += 1
                    checkNotNull(lateValue) { "tierProvider invoked before caller finished init" }
                },
            )
        assertEquals(0, calls)

        lateValue = NetworkTier.FAST_UNMETERED
        assertEquals(30_000L, control.currentDurations().minBufferMs)
        assertEquals(1, calls)
    }
}
