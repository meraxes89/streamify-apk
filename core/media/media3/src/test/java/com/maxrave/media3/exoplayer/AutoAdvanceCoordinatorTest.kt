package com.maxrave.media3.exoplayer

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AutoAdvanceCoordinatorTest {
    @Test
    fun lateAppendWithinTtlResumesAutoAdvanceOnce() {
        var nowMs = 10_000L
        val coordinator = AutoAdvanceCoordinator(clockMs = { nowMs })

        // Track ends while playlist still has only 1 item and user intended continuous play
        coordinator.armLatchIfEligible(playWhenReady = true, hasNext = false, isRepeatOne = false)
        assertTrue(coordinator.awaitingAutoAdvanceAtMs > 0L)

        // 600 ms later, loadMoreCatalog appends track 2
        nowMs += 600L
        assertTrue(
            coordinator.shouldAdvanceOnAppend(
                isEnded = true,
                previousSize = 1,
                newSize = 2,
                hasNext = true,
            ),
        )

        // Latch is one-shot; subsequent appends must not re-trigger
        assertFalse(
            coordinator.shouldAdvanceOnAppend(
                isEnded = true,
                previousSize = 2,
                newSize = 3,
                hasNext = true,
            ),
        )
    }

    @Test
    fun pauseOrExpiredTtlPreventsGhostAutoAdvance() {
        var nowMs = 10_000L
        val coordinator = AutoAdvanceCoordinator(clockMs = { nowMs })

        // Case A: explicit pause clears the latch before append arrives
        coordinator.armLatchIfEligible(playWhenReady = true, hasNext = false, isRepeatOne = false)
        coordinator.clearLatch()
        nowMs += 200L
        assertFalse(
            coordinator.shouldAdvanceOnAppend(
                isEnded = true,
                previousSize = 1,
                newSize = 2,
                hasNext = true,
            ),
        )

        // Case B: append arrives past the 15s TTL
        coordinator.armLatchIfEligible(playWhenReady = true, hasNext = false, isRepeatOne = false)
        nowMs += 20_000L
        assertFalse(
            coordinator.shouldAdvanceOnAppend(
                isEnded = true,
                previousSize = 1,
                newSize = 2,
                hasNext = true,
            ),
        )
    }

    @Test
    fun nearEosStallWatchdogTriggersOnlyNearEndWithoutProgress() {
        var nowMs = 1_000L
        val coordinator = AutoAdvanceCoordinator(clockMs = { nowMs })

        // Mid-track stall at 90s / 180s for 5s must NOT trigger
        repeat(100) {
            nowMs += 50L
            assertFalse(
                coordinator.evaluateNearEosStall(
                    durationMs = 180_000L,
                    positionMs = 90_000L,
                    bufferedMs = 90_000L,
                    playWhenReady = true,
                    isReadyOrBuffering = true,
                ),
            )
        }

        // Near-EOS stall at 179.4s / 180s for >= 2.0s MUST trigger
        var triggered = false
        repeat(45) {
            nowMs += 50L
            if (coordinator.evaluateNearEosStall(
                    durationMs = 180_000L,
                    positionMs = 179_400L,
                    bufferedMs = 180_000L,
                    playWhenReady = true,
                    isReadyOrBuffering = true,
                )
            ) {
                triggered = true
            }
        }
        assertTrue(triggered, "Near-EOS stall watchdog did not trigger after 2.1s")
    }

    @Test
    fun nearEosStallWatchdogTriggersWhenPositionOvershootsDuration() {
        var nowMs = 1_000L
        val coordinator = AutoAdvanceCoordinator(clockMs = { nowMs })

        var triggered = false
        repeat(45) {
            nowMs += 50L
            if (coordinator.evaluateNearEosStall(
                    durationMs = 223_081L,
                    positionMs = 234_798L,
                    bufferedMs = 234_798L,
                    playWhenReady = true,
                    isReadyOrBuffering = true,
                )
            ) {
                triggered = true
            }
        }
        assertTrue(triggered, "Near-EOS stall watchdog should trigger when position overshoots duration")
    }

    @Test
    fun advancingPositionPastDurationTriggersAtOvershootGrace() {
        var nowMs = 1_000L
        val coordinator = AutoAdvanceCoordinator(clockMs = { nowMs })
        val durationMs = 196_261L

        // Advancing within +1.9s of duration must NOT trigger yet
        var posMs = durationMs
        repeat(35) {
            nowMs += 50L
            posMs += 50L
            assertFalse(
                coordinator.evaluateNearEosStall(
                    durationMs = durationMs,
                    positionMs = posMs,
                    bufferedMs = posMs,
                    playWhenReady = true,
                    isReadyOrBuffering = true,
                ),
            )
        }

        // Once advancing position crosses duration + 2.0s, it MUST trigger immediately
        assertTrue(
            coordinator.evaluateNearEosStall(
                durationMs = durationMs,
                positionMs = durationMs + 2_050L,
                bufferedMs = durationMs + 2_050L,
                playWhenReady = true,
                isReadyOrBuffering = true,
            ),
        )
    }

    @Test
    fun nearEosErrorConvergesOnlyWhenNextAvailableAndAtOrPastEos() {
        val coordinator = AutoAdvanceCoordinator(clockMs = { 1_000L })

        assertTrue(
            coordinator.shouldTreatErrorAsEos(
                durationMs = 223_081L,
                positionMs = 222_500L,
                playWhenReady = true,
                hasNext = true,
                isRepeatOne = false,
            ),
        )
        assertTrue(
            coordinator.shouldTreatErrorAsEos(
                durationMs = 223_081L,
                positionMs = 283_146L,
                playWhenReady = true,
                hasNext = true,
                isRepeatOne = false,
            ),
        )
        assertFalse(
            coordinator.shouldTreatErrorAsEos(
                durationMs = 223_081L,
                positionMs = 90_000L,
                playWhenReady = true,
                hasNext = true,
                isRepeatOne = false,
            ),
        )
        assertFalse(
            coordinator.shouldTreatErrorAsEos(
                durationMs = 223_081L,
                positionMs = 222_500L,
                playWhenReady = true,
                hasNext = false,
                isRepeatOne = false,
            ),
        )
        assertFalse(
            coordinator.shouldTreatErrorAsEos(
                durationMs = 223_081L,
                positionMs = 222_500L,
                playWhenReady = true,
                hasNext = true,
                isRepeatOne = true,
            ),
        )
    }
}