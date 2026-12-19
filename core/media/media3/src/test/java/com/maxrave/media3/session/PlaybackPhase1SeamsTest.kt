package com.maxrave.media3.session

import com.maxrave.domain.data.player.PlayerConstants
import com.maxrave.domain.manager.DataStoreManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackPhase1SeamsTest {
    @Test
    fun gainMixerComposesMasterDuckSleepAndTransitionChannelsMultiplicatively() {
        val applied = mutableMapOf<PlayerSlot, Float>()
        val mixer = GainMixer { slot, volume -> applied[slot] = volume }

        mixer.setTransition(PlayerSlot.PRIMARY, 0.6f)
        mixer.setTransition(PlayerSlot.SECONDARY, 0.4f)
        mixer.setMaster(0.8f)
        mixer.setSleepFade(0.5f)
        mixer.setDuck(0.2f)

        assertEquals(0.048f, applied.getValue(PlayerSlot.PRIMARY), 1e-5f)
        assertEquals(0.032f, applied.getValue(PlayerSlot.SECONDARY), 1e-5f)
        assertEquals(0.048f, mixer.effectiveGain(PlayerSlot.PRIMARY), 1e-5f)
        assertEquals(0.032f, mixer.effectiveGain(PlayerSlot.SECONDARY), 1e-5f)

        // Unduck restores full duck channel without clobbering sleepFade or masterGain.
        mixer.setDuck(1.0f)
        assertEquals(0.24f, applied.getValue(PlayerSlot.PRIMARY), 1e-5f)
        assertEquals(0.16f, applied.getValue(PlayerSlot.SECONDARY), 1e-5f)
    }

    @Test
    fun gainMixerClampsOutOfRangeAndNonFiniteInputs() {
        val applied = mutableMapOf<PlayerSlot, Float>()
        val mixer = GainMixer { slot, volume -> applied[slot] = volume }

        mixer.setMaster(2.5f)
        assertEquals(1f, mixer.master, 0f)
        assertEquals(1f, applied.getValue(PlayerSlot.PRIMARY), 0f)

        mixer.setMaster(-0.5f)
        assertEquals(0f, mixer.master, 0f)
        assertEquals(0f, applied.getValue(PlayerSlot.PRIMARY), 0f)

        mixer.setMaster(Float.NaN)
        assertEquals(0f, mixer.master, 0f)
        assertEquals(0f, applied.getValue(PlayerSlot.PRIMARY), 0f)

        mixer.setMaster(Float.POSITIVE_INFINITY)
        assertEquals(0f, mixer.master, 0f)

        mixer.setMaster(Float.NEGATIVE_INFINITY)
        assertEquals(0f, mixer.master, 0f)
    }

    @Test
    fun gainMixerResetForStopResetsTransientChannelsAndPreservesMasterAndDuck() {
        val applied = mutableMapOf<PlayerSlot, Float>()
        val mixer = GainMixer { slot, volume -> applied[slot] = volume }

        mixer.setMaster(0.75f)
        mixer.setDuck(0.2f)
        mixer.setSleepFade(0.4f)
        mixer.setTransition(PlayerSlot.PRIMARY, 0.3f)
        mixer.setTransition(PlayerSlot.SECONDARY, 0.7f)

        mixer.resetForStop()

        assertEquals(0.75f, mixer.master, 0f)
        assertEquals(0.2f, mixer.duck, 0f)
        assertEquals(1f, mixer.sleepFade, 0f)
        assertEquals(1f, mixer.transition(PlayerSlot.PRIMARY), 0f)
        assertEquals(0f, mixer.transition(PlayerSlot.SECONDARY), 0f)
        assertEquals(0.15f, applied.getValue(PlayerSlot.PRIMARY), 1e-5f)
        assertEquals(0f, applied.getValue(PlayerSlot.SECONDARY), 0f)
    }

    @Test
    fun h1GainMixerHandoffGateNeverMutatesMasterAndResetsOnStop() {
        val applied = mutableMapOf<PlayerSlot, Float>()
        val mixer = GainMixer { slot, volume -> applied[slot] = volume }

        mixer.setMaster(0.8f)
        assertEquals(0.8f, applied.getValue(PlayerSlot.PRIMARY), 1e-5f)

        // Swap A -> B (epoch 1): muteForHandoff leaves master at 0.8f
        mixer.muteForHandoff(handoffEpoch = 1L)
        assertEquals(0.8f, mixer.master, 0f)
        assertEquals(0f, mixer.handoff, 0f)
        assertEquals(0f, applied.getValue(PlayerSlot.PRIMARY), 0f)

        // Stale release (epoch 0) is ignored
        mixer.releaseHandoffMute(expectedEpoch = 0L)
        assertEquals(0f, mixer.handoff, 0f)

        // Yield / swap back (unconditional release) restores exact master gain
        mixer.releaseHandoffMute(expectedEpoch = null)
        assertEquals(1f, mixer.handoff, 0f)
        assertEquals(0.8f, applied.getValue(PlayerSlot.PRIMARY), 1e-5f)

        // Swap back B -> A (epoch 2), then commit (epoch 2)
        mixer.muteForHandoff(handoffEpoch = 2L)
        assertEquals(0f, applied.getValue(PlayerSlot.PRIMARY), 0f)
        mixer.releaseHandoffMute(expectedEpoch = 2L)
        assertEquals(0.8f, applied.getValue(PlayerSlot.PRIMARY), 1e-5f)

        // Fail-safe: resetForStop() always resets handoffGate back to 1f
        mixer.muteForHandoff(handoffEpoch = 3L)
        mixer.resetForStop()
        assertEquals(1f, mixer.handoff, 0f)
        assertEquals(-1L, mixer.handoffEpoch)
        assertEquals(0.8f, applied.getValue(PlayerSlot.PRIMARY), 1e-5f)
    }

    @Test
    fun h3PendingLoadTargetCoalescesMidResolveSeekAndPlayIntent() {
        val tracker = PendingLoadTargetTracker()

        val e1 = tracker.begin(startPositionMs = 92_000L, playWhenReady = false)
        tracker.updateStartPosition(94_500L)
        tracker.updatePlayWhenReady(true)

        val consumed = tracker.consumeIfCurrent(e1)
        assertEquals(94_500L, consumed?.startPositionMs)
        assertEquals(true, consumed?.playWhenReady)

        // Second consume returns null (consumed once)
        assertEquals(null, tracker.consumeIfCurrent(e1))

        // Superseding load fences out stale epoch
        val stale = tracker.begin(startPositionMs = 10_000L, playWhenReady = false)
        val fresh = tracker.begin(startPositionMs = 60_000L, playWhenReady = true)
        assertEquals(null, tracker.consumeIfCurrent(stale))
        assertEquals(60_000L, tracker.consumeIfCurrent(fresh)?.startPositionMs)

        // peekIfCurrent stays live during URL resolution so mid-resolve updates keep coalescing
        val eResolve = tracker.begin(startPositionMs = 30_000L, playWhenReady = false)
        assertEquals(30_000L, tracker.peekIfCurrent(eResolve)?.startPositionMs)
        tracker.updateStartPosition(33_500L)
        tracker.updatePlayWhenReady(true)
        assertEquals(33_500L, tracker.peekIfCurrent(eResolve)?.startPositionMs)
        assertEquals(true, tracker.peekIfCurrent(eResolve)?.playWhenReady)
        tracker.clearIfCurrent(eResolve)
        assertEquals(null, tracker.peekIfCurrent(eResolve))
    }

    @Test
    fun preferencesCacheDefaultsSafelyBeforeUpstreamEmitsAndUpdatesHotValues() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val killFlow = MutableSharedFlow<String>(replay = 0, extraBufferCapacity = 1)
            val crossfadeEnabledFlow = MutableSharedFlow<String>(replay = 0, extraBufferCapacity = 1)
            val crossfadeDurationFlow = MutableSharedFlow<Int>(replay = 0, extraBufferCapacity = 1)
            val crossfadeDjFlow = MutableSharedFlow<String>(replay = 0, extraBufferCapacity = 1)
            val watchVideoFlow = MutableSharedFlow<String>(replay = 0, extraBufferCapacity = 1)
            val skipAlbumFlow = MutableSharedFlow<String>(replay = 0, extraBufferCapacity = 1)

            val cache =
                PlaybackPreferencesCache(
                    killServiceOnExitFlow = killFlow,
                    crossfadeEnabledFlow = crossfadeEnabledFlow,
                    crossfadeDurationMsFlow = crossfadeDurationFlow,
                    crossfadeDjModeFlow = crossfadeDjFlow,
                    watchVideoInsteadOfPlayingAudioFlow = watchVideoFlow,
                    crossfadeSkipAlbumFlow = skipAlbumFlow,
                    scope = scope,
                    collectionDispatcher = Dispatchers.Unconfined,
                )

            // Safe defaults before any DataStore emission arrives (never blocks Main Looper).
            assertTrue(cache.killServiceOnExit)
            assertTrue(cache.killServiceOnExitState.value)
            assertEquals(CrossfadePreferencesSnapshot(), cache.crossfade)

            assertTrue(killFlow.tryEmit(DataStoreManager.FALSE))
            assertFalse(cache.killServiceOnExit)
            assertFalse(cache.killServiceOnExitState.value)

            assertTrue(crossfadeEnabledFlow.tryEmit(DataStoreManager.TRUE))
            assertTrue(crossfadeDurationFlow.tryEmit(4_000))
            assertTrue(crossfadeDjFlow.tryEmit(DataStoreManager.TRUE))
            assertTrue(watchVideoFlow.tryEmit(DataStoreManager.FALSE))
            assertTrue(skipAlbumFlow.tryEmit(DataStoreManager.TRUE))

            assertEquals(
                CrossfadePreferencesSnapshot(
                    crossfadeEnabled = true,
                    crossfadeDurationMs = 4_000,
                    djCrossfadeEnabled = true,
                    watchVideoEnabled = false,
                    skipCrossfadeInAlbum = true,
                ),
                cache.crossfade,
            )
            assertEquals(cache.crossfade, cache.crossfadeState.value)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun preferencesCacheTracksSubsequentUpdates() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val killFlow = MutableStateFlow(DataStoreManager.TRUE)
            val cache =
                PlaybackPreferencesCache(
                    killServiceOnExitFlow = killFlow,
                    crossfadeEnabledFlow = MutableStateFlow(DataStoreManager.FALSE),
                    crossfadeDurationMsFlow = MutableStateFlow(0),
                    crossfadeDjModeFlow = MutableStateFlow(DataStoreManager.FALSE),
                    watchVideoInsteadOfPlayingAudioFlow = MutableStateFlow(DataStoreManager.FALSE),
                    crossfadeSkipAlbumFlow = MutableStateFlow(DataStoreManager.FALSE),
                    scope = scope,
                    collectionDispatcher = Dispatchers.Unconfined,
                )

            assertTrue(cache.killServiceOnExit)
            killFlow.value = DataStoreManager.FALSE
            assertFalse(cache.killServiceOnExit)
            killFlow.value = DataStoreManager.TRUE
            assertTrue(cache.killServiceOnExit)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun preferencesCacheReportsKillPrefOriginAcrossHydration() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val killFlow = MutableSharedFlow<String>(replay = 0, extraBufferCapacity = 1)
            val cache =
                PlaybackPreferencesCache(
                    killServiceOnExitFlow = killFlow,
                    crossfadeEnabledFlow = MutableSharedFlow(),
                    crossfadeDurationMsFlow = MutableSharedFlow(),
                    crossfadeDjModeFlow = MutableSharedFlow(),
                    watchVideoInsteadOfPlayingAudioFlow = MutableSharedFlow(),
                    crossfadeSkipAlbumFlow = MutableSharedFlow(),
                    scope = scope,
                    collectionDispatcher = Dispatchers.Unconfined,
                )

            // Before the first emission the safe TRUE default is unhydrated, never explicit.
            assertFalse(cache.killServiceOnExitHydrated)
            assertEquals(KillPrefOrigin.UNHYDRATED_DEFAULT, cache.killServiceOnExitOrigin)
            assertTrue(cache.killServiceOnExit)

            assertTrue(killFlow.tryEmit(DataStoreManager.FALSE))
            assertTrue(cache.killServiceOnExitHydrated)
            assertFalse(cache.killServiceOnExit)
            assertEquals(KillPrefOrigin.DATASTORE_EXPLICIT_FALSE, cache.killServiceOnExitOrigin)

            assertTrue(killFlow.tryEmit(DataStoreManager.TRUE))
            assertTrue(cache.killServiceOnExit)
            assertEquals(KillPrefOrigin.DATASTORE_TRUE, cache.killServiceOnExitOrigin)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun preferencesCacheMirrorsNormalizeVolumeAndEndlessQueueWithoutBlocking() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val normalizeFlow = MutableSharedFlow<String>(replay = 0, extraBufferCapacity = 1)
            val endlessFlow = MutableSharedFlow<String>(replay = 0, extraBufferCapacity = 1)
            val cache =
                PlaybackPreferencesCache(
                    killServiceOnExitFlow = MutableSharedFlow(),
                    crossfadeEnabledFlow = MutableSharedFlow(),
                    crossfadeDurationMsFlow = MutableSharedFlow(),
                    crossfadeDjModeFlow = MutableSharedFlow(),
                    watchVideoInsteadOfPlayingAudioFlow = MutableSharedFlow(),
                    crossfadeSkipAlbumFlow = MutableSharedFlow(),
                    scope = scope,
                    collectionDispatcher = Dispatchers.Unconfined,
                    normalizeVolumeFlow = normalizeFlow,
                    endlessQueueFlow = endlessFlow,
                )

            assertFalse(cache.normalizeVolume)
            assertFalse(cache.normalizeVolumeState.value)
            assertFalse(cache.endlessQueue)
            assertFalse(cache.endlessQueueState.value)

            assertTrue(normalizeFlow.tryEmit(DataStoreManager.TRUE))
            assertTrue(endlessFlow.tryEmit(DataStoreManager.TRUE))
            assertTrue(cache.normalizeVolume)
            assertTrue(cache.normalizeVolumeState.value)
            assertTrue(cache.endlessQueue)
            assertTrue(cache.endlessQueueState.value)

            assertTrue(normalizeFlow.tryEmit(DataStoreManager.FALSE))
            assertTrue(endlessFlow.tryEmit(DataStoreManager.FALSE))
            assertFalse(cache.normalizeVolume)
            assertFalse(cache.endlessQueue)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun fakeTransportRecordsFifoCallsAndInjectsReleaseFault() {
        val factory =
            FakePlayerTransportFactory { slotId ->
                if (slotId == "primary") IllegalStateException("boom") else null
            }
        val primary = factory.create("primary", audioSessionId = 42) as FakePlayerTransport
        val secondary = factory.create("secondary", audioSessionId = 42) as FakePlayerTransport

        primary.play()
        primary.seekTo(10_000L)
        primary.seekTo(25_000L)
        primary.pause()
        primary.play()

        assertTrue(primary.playWhenReady)
        assertEquals(PlayerConstants.STATE_READY, primary.playbackState)
        assertEquals(25_000L, primary.currentPositionMs)
        assertEquals(
            listOf("play()", "seekTo(10000)", "seekTo(25000)", "pause()", "play()"),
            primary.calls,
        )

        val result = runCatching { primary.release() }
        assertTrue(result.exceptionOrNull() is IllegalStateException)
        assertEquals(1, primary.releaseCount)

        secondary.release()
        assertEquals(1, secondary.releaseCount)
        assertEquals(2, factory.created.size)
    }

    @Test
    fun fakeAudioFocusPortModelsGrantModesAndEvents() {
        val focus = FakeAudioFocusPort(nextGrant = FocusGrant.DELAYED)
        val received = mutableListOf<FocusEvent>()

        assertEquals(FocusGrant.DELAYED, focus.requestFocus { received.add(it) })
        assertFalse(focus.hasFocus)
        assertEquals(1, focus.requestCount)

        focus.emit(FocusEvent.GAIN)
        assertTrue(focus.hasFocus)
        focus.emit(FocusEvent.LOSS_TRANSIENT_CAN_DUCK)
        focus.emit(FocusEvent.LOSS)
        assertFalse(focus.hasFocus)
        assertEquals(
            listOf(FocusEvent.GAIN, FocusEvent.LOSS_TRANSIENT_CAN_DUCK, FocusEvent.LOSS),
            received,
        )

        focus.abandonFocus()
        assertEquals(1, focus.abandonCount)
        // Second abandon is a no-op once listener/focus cleared.
        focus.abandonFocus()
        assertEquals(1, focus.abandonCount)
    }

    @Test
    fun fakePlaybackClockAdvancesMonotonically() {
        val clock = FakePlaybackClock(nowMs = 1_000L)
        assertEquals(1_000L, clock.monotonicMillis())
        clock.advanceBy(250L)
        assertEquals(1_250L, clock.monotonicMillis())
    }
}
