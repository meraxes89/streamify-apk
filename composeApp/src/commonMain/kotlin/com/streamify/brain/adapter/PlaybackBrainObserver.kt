package com.streamify.brain.adapter

import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.HomeBrain
import com.streamify.brain.api.HomeEvent
import com.streamify.brain.api.TrackKey
import com.streamify.brain.spi.BrainClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update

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
        val durationMs: Long,
        val lastTickMs: Long,
        val accumulatedMs: Long = 0L,
    ) {
        fun isReplayCompleted(): Boolean {
            if (accumulatedMs < MIN_SIGNIFICANT_PLAY_MS) return false
            return if (durationMs > 0L) {
                (accumulatedMs.toDouble() / durationMs.toDouble()) >= PLAY_FINISHED_RATIO
            } else {
                accumulatedMs >= FALLBACK_FULL_PLAY_MS
            }
        }
    }

    private val active = MutableStateFlow<ActiveSession?>(null)

    fun onTrackChanged(
        videoId: String,
        artistIds: List<String>,
        albumId: String?,
        durationSeconds: Int,
    ) {
        val current = active.value
        if (current?.videoId == videoId && !current.isReplayCompleted()) {
            if (durationSeconds > 0 && current.durationMs <= 0L) {
                active.update { s ->
                    if (s != null && s.videoId == videoId && s.durationMs <= 0L) {
                        s.copy(durationMs = durationSeconds.toLong() * 1000L)
                    } else {
                        s
                    }
                }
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
        val current = active.value
        if (current == null || current.videoId != videoId) {
            flushActiveSession()
            openSession(videoId, artistIds, albumId, durationSeconds, now)
            return
        }
        active.update { s ->
            if (s == null || s.videoId != videoId) {
                s
            } else {
                val updatedDuration = if (s.durationMs <= 0L && durationSeconds > 0) {
                    durationSeconds.toLong() * 1000L
                } else {
                    s.durationMs
                }
                val delta = (now - s.lastTickMs).coerceIn(0L, MAX_TICK_DELTA_MS)
                s.copy(
                    durationMs = updatedDuration,
                    lastTickMs = now,
                    accumulatedMs = s.accumulatedMs + delta,
                )
            }
        }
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
            active.value = null
            return
        }
        active.value = ActiveSession(
            videoId = videoId,
            artistIds = artistIds.filter { it.isNotBlank() }.map { ArtistId(it) },
            albumId = albumId?.takeIf { it.isNotBlank() },
            durationMs = durationSeconds.coerceAtLeast(0).toLong() * 1000L,
            lastTickMs = now,
        )
    }

    private fun flushActiveSession() {
        val session = active.getAndUpdate { null } ?: return
        val playedMs = session.accumulatedMs
        if (playedMs < MIN_SIGNIFICANT_PLAY_MS) return

        val durationMs = session.durationMs
        val isFinished = session.isReplayCompleted()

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
