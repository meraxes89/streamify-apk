package com.streamify.wrapped.audio

import com.streamify.wrapped.WrappedAudioCue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class WrappedSoundtrackEngineTest {

    private val testDispatcher = UnconfinedTestDispatcher()

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private class FakeMainPlayback(
        initialPlaying: Boolean,
    ) : MainPlaybackBridge {
        var playing = initialPlaying
        var pauseCalls = 0
        var resumeCalls = 0

        override fun isPlaying(): Boolean = playing

        override suspend fun pause() {
            pauseCalls++
            playing = false
        }

        override suspend fun resume() {
            resumeCalls++
            playing = true
        }
    }

    private class FakeBackend : WrappedSoundtrackBackend {
        override var cacheSizeBytes: Long = 4L * 1024 * 1024
        var focusRequested = false
        var focusAbandoned = false
        var released = false
        var purged = false
        var pausedAll = false
        val preparedSlots = mutableListOf<Pair<Int, String>>()
        val stoppedSlots = mutableListOf<Int>()
        val volumes = mutableMapOf<Int, Float>()

        override suspend fun requestTransientFocus(onFocusLost: () -> Unit): Boolean {
            focusRequested = true
            return true
        }

        override fun abandonFocus() {
            focusAbandoned = true
        }

        override suspend fun prepareAndPlay(
            slot: Int,
            streamUrl: String,
            startOffsetMs: Long,
            initialVolume: Float,
        ): Boolean {
            preparedSlots += slot to streamUrl
            volumes[slot] = initialVolume
            return true
        }

        override suspend fun setVolume(slot: Int, volume: Float) {
            volumes[slot] = volume
        }

        override suspend fun stopSlot(slot: Int) {
            stoppedSlots += slot
        }

        override suspend fun pauseAll() {
            pausedAll = true
        }

        override suspend fun releaseAll() {
            released = true
        }

        override suspend fun purgeCache() {
            purged = true
            cacheSizeBytes = 0L
        }
    }

    @Test
    fun `G4 pauses main player on entry, crossfades 3 cues within 32 MiB, and restores cleanly on exit`() = runTest {
        val main = FakeMainPlayback(initialPlaying = true)
        val backend = FakeBackend()
        val coordinator = WrappedSoundtrackCoordinator(
            backend = backend,
            mainPlayback = main,
            resolveStreamUrl = { vid -> "https://cdn.example/$vid.m4a" },
        )

        coordinator.enterWrappedSession()
        assertTrue(coordinator.isSessionActive.value)
        assertFalse(main.playing)
        assertEquals(1, main.pauseCalls)
        assertTrue(backend.focusRequested)
        assertTrue(backend.cacheSizeBytes <= WrappedSoundtrackEngine.MAX_CACHE_BYTES)

        coordinator.playChapterCue(WrappedAudioCue("OPENING", "vid-1"), crossfadeMs = 0L)
        assertEquals("OPENING", coordinator.activeCueId.value)

        coordinator.playChapterCue(WrappedAudioCue("TOP_TRACKS", "vid-2"), crossfadeMs = 50L)
        assertEquals("TOP_TRACKS", coordinator.activeCueId.value)

        coordinator.playChapterCue(WrappedAudioCue("TOP_ARTISTS", "vid-3"), crossfadeMs = 50L)
        assertEquals("TOP_ARTISTS", coordinator.activeCueId.value)
        assertEquals(3, backend.preparedSlots.size)

        coordinator.onAppBackground()
        assertTrue(backend.pausedAll)

        coordinator.exitWrappedSession()
        assertFalse(coordinator.isSessionActive.value)
        assertNull(coordinator.activeCueId.value)
        assertTrue(backend.released)
        assertTrue(backend.focusAbandoned)
        assertTrue(backend.purged)
        assertEquals(0L, backend.cacheSizeBytes)
        assertTrue(main.playing)
        assertEquals(1, main.resumeCalls)
    }

    @Test
    fun `G4 degrades silently on stream resolution failure and respects explicit mute on exit`() = runTest {
        val main = FakeMainPlayback(initialPlaying = true)
        val backend = FakeBackend()
        val coordinator = WrappedSoundtrackCoordinator(
            backend = backend,
            mainPlayback = main,
            resolveStreamUrl = { null },
        )

        coordinator.enterWrappedSession()
        coordinator.playChapterCue(WrappedAudioCue("OPENING", "missing-vid"), crossfadeMs = 0L)
        assertNull(coordinator.activeCueId.value)
        assertTrue(backend.preparedSlots.isEmpty())

        coordinator.setMuted(true)
        assertTrue(coordinator.isMuted.value)

        coordinator.exitWrappedSession()
        // User explicitly muted, so main player stays paused rather than surprising them with audio.
        assertFalse(main.playing)
        assertEquals(0, main.resumeCalls)
        assertTrue(backend.purged)
    }
}
