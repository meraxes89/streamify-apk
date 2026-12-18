package com.maxrave.media3.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM acceptance suite for S06 Part 1 Phase 2 (T4–T7) plus fault-isolated teardown
 * and delayed/failed audio-focus grant transitions against [SyncTransportCoordinator].
 */
class PlaybackPhase2SyncTransportTest {
    @Test
    fun t4_playUpdatesPlayWhenReadyAndStateSynchronouslyWithZeroDispatchHops() {
        val primary = FakePlayerTransport(slotId = "primary")
        val focus = FakeAudioFocusPort(nextGrant = FocusGrant.GRANTED)
        val coordinator = SyncTransportCoordinator(primary = primary, audioFocusPort = focus)

        coordinator.play()

        assertTrue(coordinator.playWhenReady)
        assertEquals(SyncTransportCoordinator.TransportState.PLAYING, coordinator.state)
        assertTrue(coordinator.hasAudioFocus)
        assertTrue(primary.playWhenReady)
        assertEquals(1L, coordinator.commandEpoch)
        assertEquals(listOf("play()"), primary.calls)
    }

    @Test
    fun t4_playHandlesDelayedAndFailedFocusGrantsSynchronously() {
        val primary = FakePlayerTransport(slotId = "primary")
        val focus = FakeAudioFocusPort(nextGrant = FocusGrant.DELAYED)
        val coordinator = SyncTransportCoordinator(primary = primary, audioFocusPort = focus)

        coordinator.play()
        assertTrue(coordinator.playWhenReady)
        assertFalse(coordinator.hasAudioFocus)
        assertTrue(coordinator.resumeOnFocusGain)
        assertEquals(SyncTransportCoordinator.TransportState.WAITING_FOR_FOCUS, coordinator.state)
        assertTrue(primary.calls.isEmpty())

        coordinator.handleFocusEvent(FocusEvent.GAIN)
        assertTrue(coordinator.hasAudioFocus)
        assertFalse(coordinator.resumeOnFocusGain)
        assertEquals(SyncTransportCoordinator.TransportState.PLAYING, coordinator.state)
        assertEquals(listOf("setVolume(1.0)", "play()"), primary.calls)

        val failedFocus = FakeAudioFocusPort(nextGrant = FocusGrant.FAILED)
        val failedPrimary = FakePlayerTransport(slotId = "primary-2")
        val failedCoordinator = SyncTransportCoordinator(primary = failedPrimary, audioFocusPort = failedFocus)
        failedCoordinator.play()
        assertFalse(failedCoordinator.playWhenReady)
        assertEquals(SyncTransportCoordinator.TransportState.PAUSED, failedCoordinator.state)
        assertTrue(failedPrimary.calls.isEmpty())
    }

    @Test
    fun t5_pauseThenReleaseInSameFrameCancelsStaleFadeAndTransitionTicks() {
        val primary = FakePlayerTransport(slotId = "primary")
        val secondary = FakePlayerTransport(slotId = "secondary")
        val focus = FakeAudioFocusPort(nextGrant = FocusGrant.GRANTED)
        val coordinator =
            SyncTransportCoordinator(
                primary = primary,
                audioFocusPort = focus,
                secondaryProvider = { secondary },
            )

        coordinator.play()
        val fadeEpoch = coordinator.commandEpoch
        assertTrue(coordinator.applySleepFadeTick(fadeEpoch, 0.5f))
        assertTrue(coordinator.applyTransitionTick(fadeEpoch, primaryGain = 0.6f, secondaryGain = 0.4f))

        coordinator.pause()
        assertEquals(1f, coordinator.gainMixer.sleepFade, 0f)
        assertEquals(SyncTransportCoordinator.TransportState.PAUSED, coordinator.state)
        assertFalse(coordinator.hasAudioFocus)
        assertEquals(1, focus.abandonCount)

        // Stale ticks from the pre-pause epoch must be dropped immediately.
        assertFalse(coordinator.applySleepFadeTick(fadeEpoch, 0.1f))
        assertFalse(coordinator.applyTransitionTick(fadeEpoch, primaryGain = 0.2f, secondaryGain = 0.8f))
        assertEquals(1f, coordinator.gainMixer.sleepFade, 0f)

        val callsAfterPause = primary.calls.size
        coordinator.release()
        coordinator.release() // Idempotent second call

        assertEquals(SessionLifecycle.RELEASED, coordinator.lifecycle)
        assertEquals(SyncTransportCoordinator.TransportState.RELEASED, coordinator.state)
        assertEquals(1, primary.releaseCount)
        assertEquals(1, secondary.releaseCount)
        assertFalse(coordinator.applySleepFadeTick(coordinator.commandEpoch, 0.3f))
        // Second release and post-release transport calls are no-ops.
        coordinator.play()
        coordinator.seekTo(5_000L)
        assertEquals(
            listOf("setVolume(1.0)", "release()"),
            primary.calls.subList(callsAfterPause, primary.calls.size),
        )
    }

    @Test
    fun t6_rapidTransportBurstExecutesInExactFifoOrder() {
        val primary = FakePlayerTransport(slotId = "primary")
        val focus = FakeAudioFocusPort(nextGrant = FocusGrant.GRANTED)
        val coordinator = SyncTransportCoordinator(primary = primary, audioFocusPort = focus)

        coordinator.play()
        coordinator.seekTo(10_000L)
        coordinator.seekTo(25_000L)
        coordinator.pause()
        coordinator.play()

        assertEquals(5L, coordinator.commandEpoch)
        assertEquals(25_000L, primary.currentPositionMs)
        assertEquals(SyncTransportCoordinator.TransportState.PLAYING, coordinator.state)
        assertTrue(coordinator.playWhenReady)
        assertEquals(
            listOf("play()", "seekTo(10000)", "seekTo(25000)", "setVolume(1.0)", "pause()", "play()"),
            primary.calls,
        )
    }

    @Test
    fun t7_audioFocusDuckingComposesWithCrossfadeSleepFadeAndMasterVolume() {
        val primary = FakePlayerTransport(slotId = "primary")
        val secondary = FakePlayerTransport(slotId = "secondary")
        val focus = FakeAudioFocusPort(nextGrant = FocusGrant.GRANTED)
        val coordinator =
            SyncTransportCoordinator(
                primary = primary,
                audioFocusPort = focus,
                secondaryProvider = { secondary },
            )

        coordinator.play()
        val epoch = coordinator.commandEpoch
        coordinator.gainMixer.setMaster(0.8f)
        assertTrue(coordinator.applySleepFadeTick(epoch, 0.5f))
        assertTrue(coordinator.applyTransitionTick(epoch, primaryGain = 0.6f, secondaryGain = 0.4f))

        coordinator.handleFocusEvent(FocusEvent.LOSS_TRANSIENT_CAN_DUCK)
        assertEquals(0.048f, primary.volume, 1e-5f)
        assertEquals(0.032f, secondary.volume, 1e-5f)

        coordinator.handleFocusEvent(FocusEvent.GAIN)
        assertEquals(0.24f, primary.volume, 1e-5f)
        assertEquals(0.16f, secondary.volume, 1e-5f)

        // Transient loss holds focus and auto-resumes on GAIN.
        coordinator.handleFocusEvent(FocusEvent.LOSS_TRANSIENT)
        assertEquals(SyncTransportCoordinator.TransportState.PAUSED, coordinator.state)
        assertTrue(coordinator.hasAudioFocus)
        assertTrue(coordinator.resumeOnFocusGain)
        assertEquals(0, focus.abandonCount)

        coordinator.handleFocusEvent(FocusEvent.GAIN)
        assertEquals(SyncTransportCoordinator.TransportState.PLAYING, coordinator.state)
        assertFalse(coordinator.resumeOnFocusGain)

        // Explicit user pause abandons focus and clears auto-resume.
        coordinator.pause()
        assertFalse(coordinator.hasAudioFocus)
        assertFalse(coordinator.resumeOnFocusGain)
        assertEquals(1, focus.abandonCount)

        coordinator.handleFocusEvent(FocusEvent.GAIN)
        assertEquals(SyncTransportCoordinator.TransportState.PAUSED, coordinator.state)
    }

    @Test
    fun releaseContinuesAcrossThrowingPlayerAndStillAbandonsFocus() {
        val primary = FakePlayerTransport(slotId = "primary", throwOnRelease = IllegalStateException("primary boom"))
        val secondary = FakePlayerTransport(slotId = "secondary", throwOnRelease = IllegalStateException("secondary boom"))
        val focus = FakeAudioFocusPort(nextGrant = FocusGrant.GRANTED)
        val coordinator =
            SyncTransportCoordinator(
                primary = primary,
                audioFocusPort = focus,
                secondaryProvider = { secondary },
            )

        coordinator.play()
        coordinator.release()

        assertEquals(1, primary.releaseCount)
        assertEquals(1, secondary.releaseCount)
        assertEquals(1, focus.abandonCount)
        assertFalse(coordinator.hasAudioFocus)
        assertEquals(SessionLifecycle.RELEASED, coordinator.lifecycle)
    }

    @Test
    fun atomicSetTransitionsFlushesBothSlotsOnce() {
        val events = mutableListOf<Pair<PlayerSlot, Float>>()
        val mixer = GainMixer { slot, volume -> events.add(slot to volume) }

        mixer.setTransitions(primary = 0.7f, secondary = 0.3f)

        assertEquals(
            listOf(PlayerSlot.PRIMARY to 0.7f, PlayerSlot.SECONDARY to 0.3f),
            events,
        )
    }
}
