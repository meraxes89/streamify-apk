package com.streamify.brain

import com.streamify.brain.adapter.PlaybackBrainObserver
import com.streamify.brain.api.AnchorArtist
import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.CandidateItem
import com.streamify.brain.api.ExitReason
import com.streamify.brain.api.GenreId
import com.streamify.brain.api.HomeBrain
import com.streamify.brain.api.HomeEvent
import com.streamify.brain.api.HomeFeedSnapshot
import com.streamify.brain.api.InitiationSource
import com.streamify.brain.api.OriginTag
import com.streamify.brain.api.PlaylistId
import com.streamify.brain.api.RankedTrackItem
import com.streamify.brain.api.Reason
import com.streamify.brain.api.ScoreBreakdown
import com.streamify.brain.api.Signal
import com.streamify.brain.api.SlotPool
import com.streamify.brain.api.TasteCore
import com.streamify.brain.api.TasteSnapshot
import com.streamify.brain.api.TrackKey
import com.streamify.brain.config.HomeBrainConfig
import com.streamify.brain.spi.BrainClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class PlaybackBrainObserverTest {
    private class FakeClock(var nowMs: Long = 1_000_000L) : BrainClock {
        override fun nowEpochMs(): Long = nowMs
        override fun localHourOfDay(): Int = 14
        override fun regionCode(): String = "US"
    }

    private class RecordingHomeBrain : HomeBrain {
        val events = ArrayList<HomeEvent>()
        override val feed: StateFlow<HomeFeedSnapshot> = MutableStateFlow(HomeFeedSnapshot.Empty)
        override val tasteCore: TasteCore = object : TasteCore {
            override val snapshot: StateFlow<TasteSnapshot> = MutableStateFlow(TasteSnapshot())
            override fun scoreArtist(id: ArtistId): Double = 0.0
            override fun scoreGenre(id: GenreId): Double = 0.0
            override fun relatedArtists(limit: Int): List<ArtistId> = emptyList()
            override fun circadianBoost(artistIds: List<ArtistId>, genres: List<GenreId>, hourOfDay: Int): Double = 0.0
            override suspend fun ingest(signal: Signal) = Unit
            override suspend fun syncFromLog() = Unit
            override suspend fun rebuild() = Unit
        }
        override fun currentConfig(): HomeBrainConfig = HomeBrainConfig()
        override fun onEvent(event: HomeEvent) {
            events.add(event)
        }
        override suspend fun refresh(forceRemote: Boolean) = Unit
        override suspend fun applyStagedRefresh() = Unit
        override suspend fun saveCalibration(artists: List<AnchorArtist>, genres: List<GenreId>) = Unit
        override fun updateConfig(transform: (HomeBrainConfig) -> HomeBrainConfig) = Unit
    }

    @Test
    fun emitsPlayFinishedWhenAccumulatedTimeReachesThresholdAndCapsSeekJumps() {
        val clock = FakeClock()
        val brain = RecordingHomeBrain()
        val observer = PlaybackBrainObserver(brain, clock)

        observer.onTrackChanged("vid_1", listOf("art_1"), "alb_1", durationSeconds = 100)
        // Simulate 45 seconds of 1s ticks
        repeat(45) {
            clock.nowMs += 1_000L
            observer.onProgressTick("vid_1", listOf("art_1"), "alb_1", durationSeconds = 100)
        }
        // Simulate a 60s wall-clock jump (seek or sleep) -> capped at 2_000 ms
        clock.nowMs += 60_000L
        observer.onProgressTick("vid_1", listOf("art_1"), "alb_1", durationSeconds = 100)
        // Continue another 35 seconds -> total = 45 + 2 + 35 = 82s >= 75s
        repeat(35) {
            clock.nowMs += 1_000L
            observer.onProgressTick("vid_1", listOf("art_1"), "alb_1", durationSeconds = 100)
        }

        observer.onPlaybackEnded()

        assertEquals(1, brain.events.size)
        val finished = assertIs<HomeEvent.PlayFinished>(brain.events.first())
        assertEquals(TrackKey("vid_1"), finished.trackKey)
        assertEquals(82_000L, finished.playedMs)
        assertEquals(100_000L, finished.durationMs)
    }

    @Test
    fun emitsTrackSkippedForEarlySkipAndIgnoresMicroGlitches() {
        val clock = FakeClock()
        val brain = RecordingHomeBrain()
        val observer = PlaybackBrainObserver(brain, clock)

        // Sub-1.5s glitch -> ignored
        observer.onTrackChanged("vid_glitch", listOf("a0"), null, durationSeconds = 200)
        clock.nowMs += 800L
        observer.onProgressTick("vid_glitch", listOf("a0"), null, durationSeconds = 200)

        // Transition to real track skipped after 10s
        observer.onTrackChanged("vid_skip", listOf("a1"), null, durationSeconds = 200)
        assertTrue(brain.events.isEmpty())

        repeat(10) {
            clock.nowMs += 1_000L
            observer.onProgressTick("vid_skip", listOf("a1"), null, durationSeconds = 200)
        }
        observer.onTrackChanged("vid_next", listOf("a2"), null, durationSeconds = 200)

        assertEquals(1, brain.events.size)
        val skipped = assertIs<HomeEvent.TrackSkipped>(brain.events.first())
        assertEquals(TrackKey("vid_skip"), skipped.trackKey)
        assertEquals(10_000L, skipped.playedMs)
    }

    @Test
    fun forwardsTrackLikedEvents() {
        val brain = RecordingHomeBrain()
        val observer = PlaybackBrainObserver(brain, FakeClock())

        observer.onTrackLiked("vid_like", listOf("art_1"), isLiked = true)

        assertEquals(1, brain.events.size)
        val liked = assertIs<HomeEvent.TrackLiked>(brain.events.first())
        assertEquals(TrackKey("vid_like"), liked.trackKey)
        assertTrue(liked.isLiked)
    }

    @Test
    fun flushesCompletedLoopReplayWhenSameTrackStartsAgain() {
        val clock = FakeClock()
        val brain = RecordingHomeBrain()
        val observer = PlaybackBrainObserver(brain, clock)

        observer.onTrackChanged("vid_loop", listOf("art_1"), null, durationSeconds = 40)
        repeat(35) {
            clock.nowMs += 1_000L
            observer.onProgressTick("vid_loop", listOf("art_1"), null, durationSeconds = 40)
        }

        // Track loops/re-triggers without explicit Ended callback -> flushes first play
        observer.onTrackChanged("vid_loop", listOf("art_1"), null, durationSeconds = 40)
        assertEquals(1, brain.events.size)
        assertIs<HomeEvent.PlayFinished>(brain.events.first())
    }

    @Test
    fun rememberTrackContextsForwardsGenresAndOriginToPlaybackAndPlaylistEvents() {
        val clock = FakeClock()
        val brain = RecordingHomeBrain()
        val observer = PlaybackBrainObserver(brain, clock)

        observer.rememberTrackContexts(
            listOf(
                RankedTrackItem(
                    candidate = CandidateItem(
                        trackKey = TrackKey("vid_ctx"),
                        videoId = "vid_ctx",
                        title = "Context Song",
                        artistIds = listOf(ArtistId("art_ctx")),
                        genres = listOf(GenreId("synthwave"), GenreId("electronic")),
                        sourcePool = SlotPool.FRESHNESS,
                        originTag = OriginTag.NEW_RELEASE,
                    ),
                    score = 1.0,
                    breakdown = ScoreBreakdown(
                        total = 1.0,
                        components = emptyMap(),
                        fatigueMultiplier = 1.0,
                        dominantReason = Reason.RecommendedForYou,
                    ),
                    reason = Reason.RecommendedForYou,
                    originTags = setOf(OriginTag.NEW_RELEASE),
                ),
            ),
        )

        observer.onTrackChanged("vid_ctx", listOf("art_ctx"), null, durationSeconds = 60)
        repeat(50) {
            clock.nowMs += 1_000L
            observer.onProgressTick("vid_ctx", listOf("art_ctx"), null, durationSeconds = 60)
        }
        observer.onPlaybackEnded()
        observer.onTrackAddedToPlaylist("vid_ctx", listOf("art_ctx"), playlistId = 99L)

        assertEquals(2, brain.events.size)
        val finished = assertIs<HomeEvent.PlayFinished>(brain.events[0])
        assertEquals(listOf(GenreId("synthwave"), GenreId("electronic")), finished.genres)
        assertEquals(OriginTag.NEW_RELEASE, finished.sourceOrigin)

        val added = assertIs<HomeEvent.PlaylistAdded>(brain.events[1])
        assertEquals(TrackKey("vid_ctx"), added.trackKey)
        assertEquals(PlaylistId("99"), added.playlistId)
        assertEquals(listOf(GenreId("synthwave"), GenreId("electronic")), added.genres)
    }

    @Test
    fun capturesSeekBacksLyricsGateImmediateRepeatQueueAndErrorSuppression() {
        val clock = FakeClock()
        val brain = RecordingHomeBrain()
        val observer = PlaybackBrainObserver(brain, clock)

        observer.rememberTrackInitiation("vid_1", InitiationSource.SEARCH)
        observer.onTrackChanged("vid_1", listOf("a1"), null, durationSeconds = 100)

        // Sub-8s lyrics dwell without scrub is ignored; >= 8s sets engagedLyrics
        observer.onLyricsInteracted("vid_1", dwellMs = 3_000L, scrubbed = false)
        observer.onLyricsInteracted("vid_1", dwellMs = 9_000L, scrubbed = false)
        observer.onSeekBackward("vid_1")

        repeat(80) {
            clock.nowMs += 1_000L
            observer.onProgressTick("vid_1", listOf("a1"), null, durationSeconds = 100)
        }
        observer.onPlaybackEnded()

        // Immediate repeat within 5s
        clock.nowMs += 2_000L
        observer.onTrackChanged("vid_1", listOf("a1"), null, durationSeconds = 100)
        repeat(80) {
            clock.nowMs += 1_000L
            observer.onProgressTick("vid_1", listOf("a1"), null, durationSeconds = 100)
        }
        observer.onPlaybackEnded()

        // Queue promotion & eviction
        observer.onQueuePromoted("vid_q", listOf("a2"), isPlayNext = true)
        observer.onQueueEvicted("vid_drop", listOf("a3"))

        // Paused track replaced by a different track -> REPLACED_FROM_PAUSE
        observer.onTrackChanged("vid_pause", listOf("a4"), null, durationSeconds = 200)
        repeat(10) {
            clock.nowMs += 1_000L
            observer.onProgressTick("vid_pause", listOf("a4"), null, durationSeconds = 200)
        }
        observer.onPlaybackPaused()
        observer.onTrackChanged("vid_err", listOf("a5"), null, durationSeconds = 200)

        // Playback error on vid_err -> must NOT emit TrackSkipped
        clock.nowMs += 2_000L
        observer.onProgressTick("vid_err", listOf("a5"), null, durationSeconds = 200)
        observer.onPlaybackError("vid_err")

        val plays = brain.events.filterIsInstance<HomeEvent.PlayFinished>()
        assertEquals(2, plays.size)
        assertEquals(InitiationSource.SEARCH, plays[0].initiationSource)
        assertEquals(1, plays[0].seekBackCount)
        assertTrue(plays[0].engagedLyrics)
        assertEquals(InitiationSource.REPEAT, plays[1].initiationSource)

        assertTrue(brain.events.any { it is HomeEvent.QueuePromoted && it.isPlayNext })
        assertTrue(brain.events.any { it is HomeEvent.QueueEvicted && it.trackKey == TrackKey("vid_drop") })

        val skipped = brain.events.filterIsInstance<HomeEvent.TrackSkipped>()
        assertEquals(1, skipped.size)
        assertEquals(TrackKey("vid_pause"), skipped[0].trackKey)
        assertEquals(ExitReason.REPLACED_FROM_PAUSE, skipped[0].exitReason)
    }

    @Test
    fun privateSessionSuppressesAllTasteLearningSignals() {
        val clock = FakeClock()
        val brain = RecordingHomeBrain()
        val observer = PlaybackBrainObserver(brain, clock)

        observer.setPrivateSession(true)
        observer.onTrackChanged("vid_priv", listOf("a1"), null, durationSeconds = 100)
        repeat(80) {
            clock.nowMs += 1_000L
            observer.onProgressTick("vid_priv", listOf("a1"), null, durationSeconds = 100)
        }
        observer.onPlaybackEnded()
        observer.onTrackLiked("vid_priv", listOf("a1"), isLiked = true)
        observer.onQueuePromoted("vid_priv", listOf("a1"), isPlayNext = true)

        assertTrue(brain.events.isEmpty(), "Private session must not emit taste-learning events")
    }

    @Test
    fun progressAccumulationUsesInjectedMonotonicClockRatherThanWallTime() {
        val monoClock =
            object : BrainClock {
                var epochMs = 1_700_000_000_000L
                var monoMs = 5_000L

                override fun nowEpochMs(): Long = epochMs

                override fun monotonicNowMs(): Long = monoMs

                override fun localHourOfDay(): Int = 12

                override fun regionCode(): String = "US"
            }
        val brain = RecordingHomeBrain()
        val observer = PlaybackBrainObserver(brain, monoClock)

        observer.onTrackChanged("vid_mono", listOf("art_1"), null, durationSeconds = 100)
        // Even if wall epoch jumps by 10s (NTP/DST), accumulated play follows monotonicNowMs().
        repeat(80) {
            monoClock.epochMs += 10_000L
            monoClock.monoMs += 1_000L
            observer.onProgressTick("vid_mono", listOf("art_1"), null, durationSeconds = 100)
        }
        observer.onPlaybackEnded()

        val finished = assertIs<HomeEvent.PlayFinished>(brain.events.single())
        assertEquals(80_000L, finished.playedMs)
    }
}
