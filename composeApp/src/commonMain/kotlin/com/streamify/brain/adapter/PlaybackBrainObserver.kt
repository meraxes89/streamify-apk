package com.streamify.brain.adapter

import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.GenreId
import com.streamify.brain.api.HomeBrain
import com.streamify.brain.api.HomeEvent
import com.streamify.brain.api.InitiationSource
import com.streamify.brain.api.OriginTag
import com.streamify.brain.api.OutputRoute
import com.streamify.brain.api.PlaylistId
import com.streamify.brain.api.RankedTrackItem
import com.streamify.brain.api.TrackKey
import com.streamify.brain.spi.BrainClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update

/**
 * Observes active playback transitions, accumulated active listening time (immune to seeks),
 * likes, and playlist additions from `SharedViewModel` / UI sheets, forwarding enriched
 * [HomeEvent]s (including cached track genres and shelf origin) into [HomeBrain].
 */
class PlaybackBrainObserver(
    private val homeBrain: HomeBrain,
    private val clock: BrainClock,
) {
    private data class TrackContext(
        val genres: List<GenreId>,
        val sourceOrigin: OriginTag?,
    )

    private data class ActiveSession(
        val videoId: String,
        val artistIds: List<ArtistId>,
        val genres: List<GenreId>,
        val albumId: String?,
        val durationMs: Long,
        val sourceOrigin: OriginTag?,
        val initiationSource: InitiationSource,
        val outputRoute: OutputRoute,
        val startedAtMs: Long,
        val lastTickMs: Long,
        val accumulatedMs: Long = 0L,
        val seekBackCount: Int = 0,
        val pausedAtMs: Long? = null,
        val volumeBoostLogged: Boolean = false,
        val lyricsEngagedLogged: Boolean = false,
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
    private val trackContexts = MutableStateFlow<Map<String, TrackContext>>(emptyMap())
    private val pendingInitiations = MutableStateFlow<Map<String, InitiationSource>>(emptyMap())
    private var lastCompletedVideoId: String? = null
    private var lastCompletedAtMs: Long = 0L
    private var lastVolumeRatio: Float? = null

    /**
     * Caches genres and shelf origin for tracks launched from a Home shelf so subsequent
     * playback ticks, completions, skips, likes, and playlist additions carry full context.
     */
    fun rememberTrackContexts(items: List<RankedTrackItem>) {
        if (items.isEmpty()) return
        trackContexts.update { current ->
            val next = LinkedHashMap<String, TrackContext>(current.size + items.size)
            next.putAll(current)
            for (item in items) {
                val id = item.candidate.videoId
                if (id.isBlank()) continue
                val origin = item.originTags.firstOrNull() ?: item.candidate.originTag
                next[id] = TrackContext(
                    genres = item.candidate.genres,
                    sourceOrigin = origin,
                )
            }
            trimContextCache(next)
        }
    }

    fun rememberTrackContext(
        videoId: String,
        genres: List<GenreId>,
        sourceOrigin: OriginTag?,
    ) {
        if (videoId.isBlank()) return
        trackContexts.update { current ->
            val next = LinkedHashMap<String, TrackContext>(current.size + 1)
            next.putAll(current)
            next[videoId] = TrackContext(genres = genres, sourceOrigin = sourceOrigin)
            trimContextCache(next)
        }
    }

    fun rememberTrackInitiation(
        videoId: String,
        initiationSource: InitiationSource,
    ) {
        if (videoId.isBlank()) return
        pendingInitiations.update { current ->
            val next = LinkedHashMap<String, InitiationSource>(current.size + 1)
            next.putAll(current)
            next[videoId] = initiationSource
            if (next.size > MAX_CONTEXT_ENTRIES) {
                val first = next.keys.firstOrNull()
                if (first != null) next.remove(first)
            }
            next
        }
    }

    fun onTrackChanged(
        videoId: String,
        artistIds: List<String>,
        albumId: String?,
        durationSeconds: Int,
        genres: List<String> = emptyList(),
        sourceOrigin: OriginTag? = null,
        initiationSource: InitiationSource = InitiationSource.UNKNOWN,
        outputRoute: OutputRoute = OutputRoute.UNKNOWN,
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
        openSession(
            videoId = videoId,
            artistIds = artistIds,
            albumId = albumId,
            durationSeconds = durationSeconds,
            genres = genres,
            sourceOrigin = sourceOrigin,
            initiationSource = initiationSource,
            outputRoute = outputRoute,
        )
    }

    fun onProgressTick(
        videoId: String,
        artistIds: List<String>,
        albumId: String?,
        durationSeconds: Int,
        genres: List<String> = emptyList(),
        sourceOrigin: OriginTag? = null,
    ) {
        val now = clock.nowEpochMs()
        val current = active.value
        if (current == null || current.videoId != videoId) {
            flushActiveSession()
            openSession(videoId, artistIds, albumId, durationSeconds, genres, sourceOrigin, now)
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
                    pausedAtMs = null,
                )
            }
        }
    }

    fun onPlaybackPaused() {
        val now = clock.nowEpochMs()
        active.update { s -> s?.copy(pausedAtMs = s.pausedAtMs ?: now) }
    }

    fun onSeekBackward(videoId: String) {
        if (videoId.isBlank()) return
        active.update { s ->
            if (s == null || s.videoId != videoId) s
            else s.copy(seekBackCount = s.seekBackCount + 1)
        }
    }

    fun onVolumeChanged(
        videoId: String,
        artistIds: List<String>,
        newVolumeRatio: Float,
        genres: List<String> = emptyList(),
    ) {
        val prev = lastVolumeRatio
        lastVolumeRatio = newVolumeRatio
        if (prev == null || videoId.isBlank() || videoId.startsWith("trk_")) return
        val delta = newVolumeRatio - prev
        if (delta < VOLUME_BOOST_MIN_DELTA) return
        val now = clock.nowEpochMs()
        val session = active.value ?: return
        if (session.videoId != videoId || session.volumeBoostLogged) return
        if ((now - session.startedAtMs) > VOLUME_BOOST_WINDOW_MS) return

        active.update { s ->
            if (s != null && s.videoId == videoId) s.copy(volumeBoostLogged = true) else s
        }
        val parsedArtists = parseArtistIds(artistIds)
        homeBrain.onEvent(
            HomeEvent.VolumeBoosted(
                trackKey = TrackKey(videoId),
                artistIds = parsedArtists,
                genres = resolveGenres(videoId, parsedArtists, genres),
                deltaRatio = delta,
            ),
        )
    }

    fun onQueuePromoted(
        videoId: String,
        artistIds: List<String>,
        isPlayNext: Boolean,
        genres: List<String> = emptyList(),
    ) {
        if (videoId.isBlank() || videoId.startsWith("trk_")) return
        rememberTrackInitiation(videoId, InitiationSource.QUEUE_MANUAL)
        val parsedArtists = parseArtistIds(artistIds)
        homeBrain.onEvent(
            HomeEvent.QueuePromoted(
                trackKey = TrackKey(videoId),
                artistIds = parsedArtists,
                genres = resolveGenres(videoId, parsedArtists, genres),
                isPlayNext = isPlayNext,
            ),
        )
    }

    fun onQueueEvicted(
        videoId: String,
        artistIds: List<String>,
        genres: List<String> = emptyList(),
    ) {
        if (videoId.isBlank() || videoId.startsWith("trk_")) return
        val parsedArtists = parseArtistIds(artistIds)
        homeBrain.onEvent(
            HomeEvent.QueueEvicted(
                trackKey = TrackKey(videoId),
                artistIds = parsedArtists,
                genres = resolveGenres(videoId, parsedArtists, genres),
            ),
        )
    }

    fun onLyricsEngaged(
        videoId: String,
        artistIds: List<String>,
        scrubbed: Boolean = false,
        genres: List<String> = emptyList(),
    ) {
        if (videoId.isBlank() || videoId.startsWith("trk_")) return
        val session = active.value
        if (session != null && session.videoId == videoId && session.lyricsEngagedLogged && !scrubbed) {
            return
        }
        active.update { s ->
            if (s != null && s.videoId == videoId) s.copy(lyricsEngagedLogged = true) else s
        }
        val parsedArtists = parseArtistIds(artistIds)
        homeBrain.onEvent(
            HomeEvent.LyricsEngaged(
                trackKey = TrackKey(videoId),
                artistIds = parsedArtists,
                genres = resolveGenres(videoId, parsedArtists, genres),
                scrubbed = scrubbed,
            ),
        )
    }

    fun onPlaybackEnded() {
        flushActiveSession()
    }

    fun onTrackLiked(
        videoId: String,
        artistIds: List<String>,
        isLiked: Boolean,
        genres: List<String> = emptyList(),
    ) {
        if (videoId.isBlank() || videoId.startsWith("trk_")) return
        val parsedArtists = parseArtistIds(artistIds)
        val resolvedGenres = resolveGenres(videoId, parsedArtists, genres)
        homeBrain.onEvent(
            HomeEvent.TrackLiked(
                trackKey = TrackKey(videoId),
                artistIds = parsedArtists,
                genres = resolvedGenres,
                isLiked = isLiked,
            ),
        )
    }

    fun onTrackAddedToPlaylist(
        videoId: String,
        artistIds: List<String>,
        playlistId: Long,
        genres: List<String> = emptyList(),
    ) {
        if (videoId.isBlank() || videoId.startsWith("trk_")) return
        val parsedArtists = parseArtistIds(artistIds)
        val resolvedGenres = resolveGenres(videoId, parsedArtists, genres)
        homeBrain.onEvent(
            HomeEvent.PlaylistAdded(
                trackKey = TrackKey(videoId),
                artistIds = parsedArtists,
                genres = resolvedGenres,
                playlistId = PlaylistId(playlistId.toString()),
            ),
        )
    }

    private fun openSession(
        videoId: String,
        artistIds: List<String>,
        albumId: String?,
        durationSeconds: Int,
        genres: List<String>,
        sourceOrigin: OriginTag?,
        now: Long = clock.nowEpochMs(),
        initiationSource: InitiationSource = InitiationSource.UNKNOWN,
        outputRoute: OutputRoute = OutputRoute.UNKNOWN,
    ) {
        if (videoId.isBlank() || videoId.startsWith("trk_")) {
            active.value = null
            return
        }
        val parsedArtists = parseArtistIds(artistIds)
        val cached = trackContexts.value[videoId]
        val resolvedGenres = resolveGenres(videoId, parsedArtists, genres)
        val pendingInit = consumePendingInitiation(videoId)
        val isImmediateRepeat = videoId == lastCompletedVideoId &&
            (now - lastCompletedAtMs) in 0L..IMMEDIATE_REPEAT_WINDOW_MS
        val resolvedInitiation = when {
            isImmediateRepeat -> InitiationSource.REPEAT
            initiationSource != InitiationSource.UNKNOWN -> initiationSource
            pendingInit != null -> pendingInit
            cached?.sourceOrigin != null -> InitiationSource.USER_TAP_SHELF
            else -> InitiationSource.UNKNOWN
        }
        active.value = ActiveSession(
            videoId = videoId,
            artistIds = parsedArtists,
            genres = resolvedGenres,
            albumId = albumId?.takeIf { it.isNotBlank() },
            durationMs = durationSeconds.coerceAtLeast(0).toLong() * 1000L,
            sourceOrigin = sourceOrigin ?: cached?.sourceOrigin,
            initiationSource = resolvedInitiation,
            outputRoute = outputRoute.takeIf { it != OutputRoute.UNKNOWN } ?: clock.outputRoute(),
            startedAtMs = now,
            lastTickMs = now,
        )
    }

    private fun consumePendingInitiation(videoId: String): InitiationSource? {
        var found: InitiationSource? = null
        pendingInitiations.update { current ->
            val hit = current[videoId] ?: return@update current
            found = hit
            val next = LinkedHashMap<String, InitiationSource>(current.size)
            next.putAll(current)
            next.remove(videoId)
            next
        }
        return found
    }

    private fun flushActiveSession() {
        val session = active.getAndUpdate { null } ?: return
        val now = clock.nowEpochMs()
        val pausedAt = session.pausedAtMs
        val isPauseAbandoned = pausedAt != null && (now - pausedAt) >= PAUSE_ABANDONMENT_MS
        val playedMs = session.accumulatedMs
        if (playedMs < MIN_SIGNIFICANT_PLAY_MS) {
            if (isPauseAbandoned) {
                homeBrain.onEvent(
                    HomeEvent.PauseAbandoned(
                        trackKey = TrackKey(session.videoId),
                        artistIds = session.artistIds,
                        genres = session.genres,
                        playedMs = playedMs,
                        durationMs = session.durationMs,
                    ),
                )
            }
            return
        }

        val durationMs = session.durationMs
        val isFinished = session.isReplayCompleted()

        if (isFinished) {
            lastCompletedVideoId = session.videoId
            lastCompletedAtMs = now
            homeBrain.onEvent(
                HomeEvent.PlayFinished(
                    trackKey = TrackKey(session.videoId),
                    artistIds = session.artistIds,
                    genres = session.genres,
                    albumId = session.albumId,
                    playedMs = playedMs,
                    durationMs = durationMs,
                    sourceOrigin = session.sourceOrigin,
                    initiationSource = session.initiationSource,
                    outputRoute = session.outputRoute,
                    seekBackCount = session.seekBackCount,
                ),
            )
        } else {
            if (isPauseAbandoned) {
                homeBrain.onEvent(
                    HomeEvent.PauseAbandoned(
                        trackKey = TrackKey(session.videoId),
                        artistIds = session.artistIds,
                        genres = session.genres,
                        playedMs = playedMs,
                        durationMs = durationMs,
                    ),
                )
            }
            homeBrain.onEvent(
                HomeEvent.TrackSkipped(
                    trackKey = TrackKey(session.videoId),
                    artistIds = session.artistIds,
                    genres = session.genres,
                    playedMs = playedMs,
                    durationMs = durationMs,
                    sourceOrigin = session.sourceOrigin,
                    initiationSource = session.initiationSource,
                    outputRoute = session.outputRoute,
                    seekBackCount = session.seekBackCount,
                ),
            )
        }
    }

    private fun parseArtistIds(raw: List<String>): List<ArtistId> =
        raw.filter { it.isNotBlank() }.map { ArtistId(it) }

    private fun resolveGenres(
        videoId: String,
        artistIds: List<ArtistId>,
        explicit: List<String>,
    ): List<GenreId> {
        val explicitGenres = explicit.mapNotNull { raw ->
            raw.trim().lowercase().takeIf { it.isNotEmpty() }?.let(::GenreId)
        }
        val cachedGenres = trackContexts.value[videoId]?.genres.orEmpty()
        val artistGenres = runCatching {
            val map = homeBrain.tasteCore.snapshot.value.artistGenres
            artistIds.flatMap { map[it].orEmpty() }
        }.getOrDefault(emptyList())
        return (explicitGenres + cachedGenres + artistGenres).distinct()
    }

    private fun trimContextCache(map: LinkedHashMap<String, TrackContext>): Map<String, TrackContext> {
        if (map.size <= MAX_CONTEXT_ENTRIES) return map
        val excess = map.size - MAX_CONTEXT_ENTRIES
        val iter = map.entries.iterator()
        repeat(excess) {
            if (iter.hasNext()) {
                iter.next()
                iter.remove()
            }
        }
        return map
    }

    companion object {
        private const val MAX_TICK_DELTA_MS = 2_000L
        private const val MIN_SIGNIFICANT_PLAY_MS = 1_500L
        private const val FALLBACK_FULL_PLAY_MS = 30_000L
        private const val PLAY_FINISHED_RATIO = 0.75
        private const val MAX_CONTEXT_ENTRIES = 128
        private const val IMMEDIATE_REPEAT_WINDOW_MS = 5_000L
        private const val VOLUME_BOOST_MIN_DELTA = 0.15f
        private const val VOLUME_BOOST_WINDOW_MS = 10_000L
        private const val PAUSE_ABANDONMENT_MS = 15L * 60_000L
    }
}
