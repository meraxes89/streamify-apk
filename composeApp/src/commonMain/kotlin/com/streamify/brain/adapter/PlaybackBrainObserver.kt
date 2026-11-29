package com.streamify.brain.adapter

import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.HomeBrain
import com.streamify.brain.api.HomeEvent
import com.streamify.brain.api.TrackKey
import com.streamify.brain.spi.BrainClock

/**
 * Observes active playback transitions and accumulated active listening time (immune to seeks)
 * from `SharedViewModel`, forwarding [HomeEvent.PlayFinished], [HomeEvent.TrackSkipped], and
 * [HomeEvent.TrackLiked] into [HomeBrain].
 */
class PlaybackBrainObserver(
    private val homeBrain: HomeBrain,
    private val clock: BrainClock,
) {
    private data class ActiveSession(
        val videoId: String,
        val artistIds: List<ArtistId>,
        val albumId: String?,
        var durationMs: Long,
        var lastTickMs: Long,
        var accumulatedMs: Long = 0L,
    )

    private var active: ActiveSession? = null

    fun onTrackChanged(
        videoId: String,
        artistIds: List<String>,
        albumId: String?,
        durationSeconds: Int,
    ) {
        if (active?.videoId == videoId) {
            if (durationSeconds > 0 && (active?.durationMs ?: 0L) <= 0L) {
                active?.durationMs = durationSeconds.toLong() * 1000L
            }
            return
        }
        flushActiveSession()
        openSession(videoId, artistIds, albumId, durationSeconds)
    }

    fun onProgressTick(
        videoId: String,
        artistIds: List<String>,
        albumId: String?,
        durationSeconds: Int,
    ) {
        val now = clock.nowEpochMs()
        val current = active
        if (current == null || current.videoId != videoId) {
            flushActiveSession()
            openSession(videoId, artistIds, albumId, durationSeconds, now)
            return
        }
        if (current.durationMs <= 0L && durationSeconds > 0) {
            current.durationMs = durationSeconds.toLong() * 1000L
        }
        val delta = (now - current.lastTickMs).coerceIn(0L, MAX_TICK_DELTA_MS)
        current.lastTickMs = now
        current.accumulatedMs += delta
    }

    fun onPlaybackEnded() {
        flushActiveSession()
    }

    fun onTrackLiked(
        videoId: String,
        artistIds: List<String>,
        isLiked: Boolean,
    ) {
        if (videoId.isBlank() || videoId.startsWith("trk_")) return
        homeBrain.onEvent(
            HomeEvent.TrackLiked(
                trackKey = TrackKey(videoId),
                artistIds = artistIds.filter { it.isNotBlank() }.map { ArtistId(it) },
                isLiked = isLiked,
            ),
        )
    }

    private fun openSession(
        videoId: String,
        artistIds: List<String>,
        albumId: String?,
        durationSeconds: Int,
        now: Long = clock.nowEpochMs(),
    ) {
        if (videoId.isBlank() || videoId.startsWith("trk_")) {
            active = null
            return
        }
        active = ActiveSession(
            videoId = videoId,
            artistIds = artistIds.filter { it.isNotBlank() }.map { ArtistId(it) },
            albumId = albumId?.takeIf { it.isNotBlank() },
            durationMs = durationSeconds.coerceAtLeast(0).toLong() * 1000L,
            lastTickMs = now,
        )
    }

    private fun flushActiveSession() {
        val session = active ?: return
        active = null
        val playedMs = session.accumulatedMs
        if (playedMs < MIN_SIGNIFICANT_PLAY_MS) return

        val durationMs = session.durationMs
        val isFinished = if (durationMs > 0L) {
            (playedMs.toDouble() / durationMs.toDouble()) >= PLAY_FINISHED_RATIO
        } else {
            playedMs >= FALLBACK_FULL_PLAY_MS
        }

        if (isFinished) {
            homeBrain.onEvent(
                HomeEvent.PlayFinished(
                    trackKey = TrackKey(session.videoId),
                    artistIds = session.artistIds,
                    albumId = session.albumId,
                    playedMs = playedMs,
                    durationMs = durationMs,
                ),
            )
        } else {
            homeBrain.onEvent(
                HomeEvent.TrackSkipped(
                    trackKey = TrackKey(session.videoId),
                    artistIds = session.artistIds,
                    playedMs = playedMs,
                    durationMs = durationMs,
                ),
            )
        }
    }

    companion object {
        private const val MAX_TICK_DELTA_MS = 2_000L
        private const val MIN_SIGNIFICANT_PLAY_MS = 1_500L
        private const val FALLBACK_FULL_PLAY_MS = 30_000L
        private const val PLAY_FINISHED_RATIO = 0.75
    }
}
