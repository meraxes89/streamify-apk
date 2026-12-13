package com.streamify.wrapped.audio

import com.streamify.wrapped.WrappedAudioCue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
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

/**
 * Phase 8 (#626): coordinator-level edge cases for the Wrapped soundtrack engine beyond the
 * happy-path G4 coverage — stream-URL caching, prefetch warming, no-op guards, the desktop
 * excerpt cycle's dedup/cap, mid-session mute, and backgrounding. The main player is faked
 * via [MainPlaybackBridge] (the "FakePlaybackPort") so nothing touches a real player.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WrappedSoundtrackCoordinatorTest {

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
        val preparedSlots = mutableListOf<Pair<Int, String>>()
        val stoppedSlots = mutableListOf<Int>()
        val volumes = mutableMapOf<Int, Float>()
        var pausedAll = false
        var released = false

        override suspend fun requestTransientFocus(onFocusLost: () -> Unit): Boolean {
            focusRequested = true
            return true
        }

        override fun abandonFocus() {}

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
            cacheSizeBytes = 0L
        }
    }

    @Test
    fun `resolved stream urls are cached per videoId and warmed by prefetch`() = runTest {
        val backend = FakeBackend()
        var resolveCalls = 0
        val coordinator = WrappedSoundtrackCoordinator(
            backend = backend,
            mainPlayback = FakeMainPlayback(initialPlaying = false),
            resolveStreamUrl = { videoId ->
                resolveCalls++
                "https://cdn.example/$videoId.m4a"
            },
        )
        coordinator.enterWrappedSession()

        // A null prefetch is a no-op.
        coordinator.prefetchNextCue(null)
        assertEquals(0, resolveCalls)

        // Prefetch warms the URL cache without preparing a slot.
        coordinator.prefetchNextCue(WrappedAudioCue("TOP_TRACKS", "vid-a"))
        assertEquals(1, resolveCalls)
        assertTrue(backend.preparedSlots.isEmpty())

        // Playing the prefetched cue reuses the cached URL…
        coordinator.playChapterCue(WrappedAudioCue("TOP_TRACKS", "vid-a"), crossfadeMs = 0L)
        assertEquals(1, resolveCalls)
        assertEquals("https://cdn.example/vid-a.m4a", backend.preparedSlots.single().second)

        // …and a different chapter on the SAME video reuses it too.
        coordinator.playChapterCue(WrappedAudioCue("TOP_ARTISTS", "vid-a"), crossfadeMs = 0L)
        assertEquals(1, resolveCalls)
        assertEquals(2, backend.preparedSlots.size)

        coordinator.exitWrappedSession()
    }

    @Test
    fun `cue playback guards against pre-session calls and same-cue replays`() = runTest {
        val backend = FakeBackend()
        val coordinator = WrappedSoundtrackCoordinator(
            backend = backend,
            mainPlayback = FakeMainPlayback(initialPlaying = false),
            resolveStreamUrl = { "https://cdn.example/$it.m4a" },
        )

        // Before a session: a stray cue must be dropped, not crash.
        coordinator.playChapterCue(WrappedAudioCue("OPENING", "vid-1"), crossfadeMs = 0L)
        assertTrue(backend.preparedSlots.isEmpty())

        coordinator.enterWrappedSession()
        val opening = WrappedAudioCue("OPENING", "vid-1")
        coordinator.playChapterCue(opening, crossfadeMs = 0L)
        assertEquals(1, backend.preparedSlots.size)

        // Replaying the exact same (chapter, video) cue is a no-op — no re-prepare, no slot churn.
        coordinator.playChapterCue(opening, crossfadeMs = 0L)
        assertEquals(1, backend.preparedSlots.size)
        assertEquals("OPENING", coordinator.activeCueId.value)

        // A different chapter on the same video IS a new cue: the slot alternates.
        coordinator.playChapterCue(WrappedAudioCue("MINUTES", "vid-1"), crossfadeMs = 0L)
        assertEquals(2, backend.preparedSlots.size)
        assertEquals(listOf(1, 0), backend.preparedSlots.map { it.first }, "Slots alternate for crossfades")
        assertTrue(0 in backend.stoppedSlots, "The old slot is stopped after the handoff")

        coordinator.exitWrappedSession()
    }

    @Test
    fun `desktop excerpt cycle dedupes by video, caps at four cues, and stops on exit`() = runTest {
        val backend = FakeBackend()
        val coordinator = WrappedSoundtrackCoordinator(
            backend = backend,
            mainPlayback = FakeMainPlayback(initialPlaying = false),
            resolveStreamUrl = { "https://cdn.example/$it.m4a" },
        )
        coordinator.enterWrappedSession()

        // 6 cues over 5 distinct videos; the cycle must dedupe by videoId and cap at 4,
        // so vid-e is never resolved or prepared.
        val cues = listOf(
            WrappedAudioCue("OPENING", "vid-a"),
            WrappedAudioCue("TOP_TRACKS", "vid-b"),
            WrappedAudioCue("TOP_ARTISTS", "vid-c"),
            WrappedAudioCue("TOP_ALBUMS", "vid-d"),
            WrappedAudioCue("CLOCK", "vid-e"),
            WrappedAudioCue("BIGGEST_DAY", "vid-a"), // duplicate video, different chapter
        )
        coordinator.startDesktopExcerptCycle(cues)

        // ~7 full excerpt iterations of virtual time: 15s excerpt + 650ms crossfade each.
        advanceTimeBy(120_000L)
        coordinator.exitWrappedSession()

        val preparedUrls = backend.preparedSlots.map { it.second }
        assertTrue(preparedUrls.isNotEmpty(), "The cycle must have played at least one excerpt")
        assertTrue("https://cdn.example/vid-e.m4a" !in preparedUrls, "Cues beyond the 4-video cap must never play")
        assertEquals(
            setOf(
                "https://cdn.example/vid-a.m4a",
                "https://cdn.example/vid-b.m4a",
                "https://cdn.example/vid-c.m4a",
                "https://cdn.example/vid-d.m4a",
            ),
            preparedUrls.toSet(),
            "The cycle rotates through at most the 4 deduped excerpt videos",
        )
        assertFalse(coordinator.isSessionActive.value)
        assertNull(coordinator.activeCueId.value)
        assertTrue(backend.released)
    }

    @Test
    fun `muting mid-session zeroes the active slot volume without stopping playback`() = runTest {
        val backend = FakeBackend()
        val coordinator = WrappedSoundtrackCoordinator(
            backend = backend,
            mainPlayback = FakeMainPlayback(initialPlaying = false),
            resolveStreamUrl = { "https://cdn.example/$it.m4a" },
        )
        coordinator.enterWrappedSession()
        coordinator.playChapterCue(WrappedAudioCue("OPENING", "vid-1"), crossfadeMs = 0L)
        // The first cue always prepares the alternating slot (1 - initial activeSlot 0) = 1.
        assertEquals(1f, backend.volumes[1])

        coordinator.setMuted(true)
        assertTrue(coordinator.isMuted.value)
        assertEquals(0f, backend.volumes[1], "Muting must fade the active slot to silence")
        assertTrue(backend.stoppedSlots.isEmpty(), "Muting must not stop the cue — the reel keeps rolling silently")

        coordinator.setMuted(false)
        assertEquals(1f, backend.volumes[1])

        coordinator.exitWrappedSession()
    }

    @Test
    fun `backgrounding pauses every slot but keeps the session alive until exit`() = runTest {
        val backend = FakeBackend()
        val coordinator = WrappedSoundtrackCoordinator(
            backend = backend,
            mainPlayback = FakeMainPlayback(initialPlaying = true),
            resolveStreamUrl = { "https://cdn.example/$it.m4a" },
        )
        coordinator.enterWrappedSession()
        assertEquals(1, backend.focusRequested)

        coordinator.playChapterCue(WrappedAudioCue("OPENING", "vid-1"), crossfadeMs = 0L)
        coordinator.onAppBackground()

        assertTrue(backend.pausedAll, "Backgrounding must pause the audio backend immediately")
        assertTrue(coordinator.isSessionActive.value, "The session survives a background to allow resume-on-return")

        coordinator.exitWrappedSession()
        assertFalse(coordinator.isSessionActive.value)
        assertTrue(backend.released)
    }
}
