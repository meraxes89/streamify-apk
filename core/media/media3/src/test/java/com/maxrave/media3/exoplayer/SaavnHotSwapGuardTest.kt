package com.maxrave.media3.exoplayer

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Pins the level-triggered guard classification (ADR-027): transient
 * ineligibility HOLDS the pending swap armed; only terminal conditions
 * abort it. The >=1500ms post-transition settle grace stays a delay inside
 * performSaavnHotSwap, never an admission abort (review #576).
 */
class SaavnHotSwapGuardTest {
    private fun evaluate(
        isCurrentTrack: Boolean = true,
        isCastActive: Boolean = false,
        isCrossfading: Boolean = false,
        alreadySwapping: Boolean = false,
        remainingMs: Long = 60_000L,
        durationKnown: Boolean = true,
        alreadySaavnPinned: Boolean = false,
        isLive: Boolean = false,
        isVideo: Boolean = false,
        playWhenReady: Boolean = true,
        hasDownloadBytes: Boolean = false,
        playerReady: Boolean = true,
    ): SwapGuardDecision =
        SaavnHotSwapGuard.evaluate(
            isCurrentTrack = isCurrentTrack,
            isCastActive = isCastActive,
            isCrossfading = isCrossfading,
            alreadySwapping = alreadySwapping,
            remainingMs = remainingMs,
            durationKnown = durationKnown,
            alreadySaavnPinned = alreadySaavnPinned,
            isLive = isLive,
            isVideo = isVideo,
            playWhenReady = playWhenReady,
            hasDownloadBytes = hasDownloadBytes,
            playerReady = playerReady,
        )

    @Test
    fun allGuardsPassingIsReady() {
        assertEquals(SwapGuardDecision.Ready, evaluate())
    }

    @Test
    fun transientIneligibilityHoldsInsteadOfDropping() {
        assertEquals(
            SwapGuardDecision.HoldTransient(TransientHoldReason.PLAYER_NOT_READY),
            evaluate(playerReady = false),
        )
        assertEquals(
            SwapGuardDecision.HoldTransient(TransientHoldReason.NOT_PLAYING),
            evaluate(playWhenReady = false),
        )
        assertEquals(
            SwapGuardDecision.HoldTransient(TransientHoldReason.CROSSFADING),
            evaluate(isCrossfading = true),
        )
        assertEquals(
            SwapGuardDecision.HoldTransient(TransientHoldReason.NOT_YET_CURRENT),
            evaluate(isCurrentTrack = false),
        )
        assertEquals(
            SwapGuardDecision.HoldTransient(TransientHoldReason.SWAP_IN_PROGRESS),
            evaluate(alreadySwapping = true),
        )
    }

    @Test
    fun terminalConditionsAbort() {
        assertEquals(
            SwapGuardDecision.AbortTerminal(TerminalAbortReason.CAST_ACTIVE),
            evaluate(isCastActive = true),
        )
        assertEquals(
            SwapGuardDecision.AbortTerminal(TerminalAbortReason.DOWNLOADED_TRACK),
            evaluate(hasDownloadBytes = true),
        )
        assertEquals(
            SwapGuardDecision.AbortTerminal(TerminalAbortReason.LIVE_OR_VIDEO),
            evaluate(isLive = true),
        )
        assertEquals(
            SwapGuardDecision.AbortTerminal(TerminalAbortReason.LIVE_OR_VIDEO),
            evaluate(isVideo = true),
        )
        assertEquals(
            SwapGuardDecision.AbortTerminal(TerminalAbortReason.ALREADY_SAAVN),
            evaluate(alreadySaavnPinned = true),
        )
    }

    @Test
    fun remainingBoundaryIsInclusiveAndUnknownDurationSkipsAbort() {
        // Never disrupt the tail of a song (#575): 9999ms aborts, 10000ms swaps.
        assertEquals(
            SwapGuardDecision.AbortTerminal(TerminalAbortReason.REMAINING_TOO_SHORT),
            evaluate(remainingMs = 9_999L),
        )
        assertEquals(SwapGuardDecision.Ready, evaluate(remainingMs = 10_000L))
        // Duration not yet known: the remaining check is skipped entirely
        // (in practice playerReady=false holds first in this window).
        assertEquals(
            SwapGuardDecision.Ready,
            evaluate(remainingMs = 0L, durationKnown = false),
        )
    }

    @Test
    fun crossfadingHoldsBeforeRemainingIsJudged() {
        // ADR-029 review: mid-fade remaining comes from the outgoing player;
        // it must never terminally abort the incoming track's ticket.
        assertEquals(
            SwapGuardDecision.HoldTransient(TransientHoldReason.CROSSFADING),
            evaluate(isCrossfading = true, remainingMs = 0L),
        )
    }

    @Test
    fun downloadCheckRevalidationRequiresUnchangedWorld() {
        // ADR-030 review #1: the async download check must re-prove every
        // input the synchronous guard admitted, after the suspension point.
        fun check(
            epochUnchanged: Boolean = true,
            playerUnchanged: Boolean = true,
            ticketStillArmed: Boolean = true,
            playWhenReady: Boolean = true,
            isCrossfading: Boolean = false,
            isCastActive: Boolean = false,
            playerReady: Boolean = true,
            alreadySwapping: Boolean = false,
        ) = shouldStartSwapAfterDownloadCheck(
            epochUnchanged = epochUnchanged,
            playerUnchanged = playerUnchanged,
            ticketStillArmed = ticketStillArmed,
            playWhenReady = playWhenReady,
            isCrossfading = isCrossfading,
            isCastActive = isCastActive,
            playerReady = playerReady,
            alreadySwapping = alreadySwapping,
        )

        org.junit.Assert.assertTrue(check())
        org.junit.Assert.assertFalse(check(epochUnchanged = false))
        org.junit.Assert.assertFalse(check(playerUnchanged = false))
        org.junit.Assert.assertFalse(check(ticketStillArmed = false))
        org.junit.Assert.assertFalse(check(playWhenReady = false))
        org.junit.Assert.assertFalse(check(isCrossfading = true))
        org.junit.Assert.assertFalse(check(isCastActive = true))
        org.junit.Assert.assertFalse(check(playerReady = false))
        org.junit.Assert.assertFalse(check(alreadySwapping = true))
    }

    @Test
    fun terminalBeatsTransientWhenBothApply() {
        // A downloaded track that is also paused aborts now instead of
        // holding a ticket that can never execute.
        assertEquals(
            SwapGuardDecision.AbortTerminal(TerminalAbortReason.DOWNLOADED_TRACK),
            evaluate(hasDownloadBytes = true, playWhenReady = false, playerReady = false),
        )
    }
}
