package com.streamify.brain.adapter

import com.maxrave.domain.data.entities.LocalPlaylistEntity
import com.maxrave.domain.data.entities.SongEntity
import com.maxrave.domain.data.entities.analytics.PlaybackEventEntity
import com.maxrave.domain.repository.AnalyticsRepository
import com.maxrave.domain.repository.LocalPlaylistRepository
import com.maxrave.domain.repository.SongRepository
import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.OriginTag
import com.streamify.brain.api.PlaylistId
import com.streamify.brain.api.Signal
import com.streamify.brain.api.TrackKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlin.time.ExperimentalTime

/**
 * Converts persisted Room listening history, liked tracks, and local playlists into balanced
 * initial [Signal] records without mutating calibration anchors.
 *
 * Designed for both day-1 installs and large `.backup` restores:
 * - Queries all playback events (local + synced) via paginated timestamp-ordered fetches rather than
 *   only the first un-synced 250 local rows.
 * - Falls back to `song.totalPlayTime` for legacy backups lacking `playback_event` rows.
 * - Chunks `getSongsByListVideoId` lookups so older Android SQLite builds never hit the 999 bind limit.
 * - Allocates separate caps for likes (500), playlists (300), and plays (1,200) inside the
 *   2,000-signal log ceiling so heavy play logs cannot drown out favorites or curated playlists.
 */
@OptIn(ExperimentalTime::class)
internal object RoomBrainBootstrapMiner {
    const val MAX_BOOTSTRAP_LIKES = 500
    const val MAX_BOOTSTRAP_PLAYLISTS = 40
    const val MAX_BOOTSTRAP_PLAYLIST_SIGNALS = 300
    const val MAX_BOOTSTRAP_PLAYS = 1_200
    private const val MAX_LEGACY_PLAYS_PER_SONG = 10
    private const val ANALYTICS_PAGE_SIZE = 400
    private const val SONG_QUERY_CHUNK_SIZE = 400
    private val EPOCH_CUTOFF = LocalDateTime(2000, 1, 1, 0, 0, 0)

    suspend fun mineFromRepositories(
        analyticsRepository: AnalyticsRepository,
        songRepository: SongRepository,
        localPlaylistRepository: LocalPlaylistRepository,
    ): List<Signal> {
        val events = fetchPaginatedPlaybackEvents(analyticsRepository, MAX_BOOTSTRAP_PLAYS)
        val likedSongs = runCatching {
            songRepository.getLikedSongs().firstOrNull().orEmpty()
        }.onFailure { if (it is CancellationException) throw it }.getOrDefault(emptyList())
            .take(MAX_BOOTSTRAP_LIKES)

        val playlists = runCatching {
            localPlaylistRepository.getAllLocalPlaylists().firstOrNull().orEmpty()
        }.onFailure { if (it is CancellationException) throw it }.getOrDefault(emptyList())
            .take(MAX_BOOTSTRAP_PLAYLISTS)

        val legacySongs = if (events.size < MAX_BOOTSTRAP_PLAYS) {
            runCatching {
                songRepository.getAllSongs(MAX_BOOTSTRAP_PLAYS).firstOrNull().orEmpty()
            }.onFailure { if (it is CancellationException) throw it }.getOrDefault(emptyList())
                .filter { it.totalPlayTime > 0L && it.videoId.isNotBlank() }
        } else {
            emptyList()
        }

        val playlistTrackIds = collectBalancedPlaylistPairs(playlists, MAX_BOOTSTRAP_PLAYLIST_SIGNALS)
        val neededIds = LinkedHashSet<String>().apply {
            events.forEach { if (it.videoId.isNotBlank()) add(it.videoId) }
            playlistTrackIds.forEach { (_, vid) -> add(vid) }
        }.toList()

        val songsById = HashMap<String, SongEntity>(neededIds.size + likedSongs.size + legacySongs.size)
        for (song in likedSongs) {
            if (song.videoId.isNotBlank()) songsById[song.videoId] = song
        }
        for (song in legacySongs) {
            if (song.videoId.isNotBlank() && !songsById.containsKey(song.videoId)) {
                songsById[song.videoId] = song
            }
        }
        val missingIds = neededIds.filter { it !in songsById }
        for (chunk in missingIds.chunked(SONG_QUERY_CHUNK_SIZE)) {
            val fetched = runCatching {
                songRepository.getSongsByListVideoId(chunk).firstOrNull().orEmpty()
            }.onFailure { if (it is CancellationException) throw it }.getOrDefault(emptyList())
            for (song in fetched) {
                if (song.videoId.isNotBlank()) songsById[song.videoId] = song
            }
        }

        return assembleSignals(
            events = events,
            likedSongs = likedSongs,
            playlists = playlists,
            legacyPlayedSongs = legacySongs,
            songsById = songsById,
        )
    }

    internal fun assembleSignals(
        events: List<PlaybackEventEntity>,
        likedSongs: List<SongEntity>,
        playlists: List<LocalPlaylistEntity>,
        legacyPlayedSongs: List<SongEntity>,
        songsById: Map<String, SongEntity>,
        timeZone: TimeZone = TimeZone.currentSystemDefault(),
    ): List<Signal> {
        val signals = ArrayList<Signal>()
        var seq = 0L

        val selectedEvents = events
            .asSequence()
            .filter { it.videoId.isNotBlank() }
            .sortedByDescending { it.timestamp.toEpochMsSafe(timeZone) }
            .take(MAX_BOOTSTRAP_PLAYS)
            .toList()

        val representedVideos = HashSet<String>(selectedEvents.size)
        for (ev in selectedEvents) {
            representedVideos.add(ev.videoId)
            val song = songsById[ev.videoId]
            val artists = song?.artistId.orEmpty().filter { it.isNotBlank() }.map { ArtistId(it) }
            val epochMs = ev.timestamp.toEpochMsSafe(timeZone)
            val durationMs = (ev.durationSecond.takeIf { it > 0 } ?: song?.durationSeconds?.toLong() ?: 0L) * 1000L
            val playedMs = ev.listenedSecond.coerceAtLeast(0L) * 1000L
            seq++
            if (durationMs > 0L && playedMs < (durationMs * 0.25).toLong() && playedMs < 25_000L) {
                signals.add(
                    Signal.Skipped(
                        id = "boot_skip_$seq",
                        atEpochMs = epochMs,
                        localHourOfDay = ev.timestamp.hour,
                        trackKey = TrackKey(ev.videoId),
                        artistIds = artists,
                        playedMs = playedMs,
                        durationMs = durationMs,
                        sourceOrigin = OriginTag.LISTENING_HISTORY,
                    ),
                )
            } else {
                signals.add(
                    Signal.Played(
                        id = "boot_play_$seq",
                        atEpochMs = epochMs,
                        localHourOfDay = ev.timestamp.hour,
                        trackKey = TrackKey(ev.videoId),
                        artistIds = artists,
                        albumId = ev.albumBrowseId ?: song?.albumId,
                        playedMs = playedMs.coerceAtLeast(30_000L),
                        durationMs = durationMs,
                        sourceOrigin = OriginTag.LISTENING_HISTORY,
                    ),
                )
            }
        }

        // Backfill legacy SQLite song.totalPlayTime rows (which store play count, not seconds)
        // when playback_event history is absent or partial.
        var remainingLegacyBudget = (MAX_BOOTSTRAP_PLAYS - selectedEvents.size).coerceAtLeast(0)
        if (remainingLegacyBudget > 0 && legacyPlayedSongs.isNotEmpty()) {
            val legacyCandidates = legacyPlayedSongs
                .asSequence()
                .filter { it.videoId.isNotBlank() && it.totalPlayTime > 0L && it.videoId !in representedVideos }
                .distinctBy { it.videoId }
                .sortedByDescending { it.totalPlayTime }
                .take(remainingLegacyBudget)
                .toList()
            for (song in legacyCandidates) {
                if (remainingLegacyBudget <= 0) break
                val ts = song.inLibrary
                val baseEpochMs = ts.toEpochMsSafe(timeZone)
                val durationMs = song.durationSeconds.coerceAtLeast(0).toLong() * 1000L
                val repeats = minOf(
                    song.totalPlayTime.coerceIn(1L, MAX_LEGACY_PLAYS_PER_SONG.toLong()).toInt(),
                    remainingLegacyBudget,
                )
                repeat(repeats) { idx ->
                    seq++
                    remainingLegacyBudget--
                    signals.add(
                        Signal.Played(
                            id = "boot_song_play_$seq",
                            atEpochMs = baseEpochMs + idx,
                            localHourOfDay = ts.hour,
                            trackKey = TrackKey(song.videoId),
                            artistIds = song.artistId.orEmpty().filter { it.isNotBlank() }.map { ArtistId(it) },
                            albumId = song.albumId,
                            playedMs = durationMs.coerceAtLeast(30_000L),
                            durationMs = durationMs,
                            sourceOrigin = OriginTag.LISTENING_HISTORY,
                        ),
                    )
                }
            }
        }

        for (song in likedSongs.asSequence().filter { it.videoId.isNotBlank() }.take(MAX_BOOTSTRAP_LIKES)) {
            val ts = song.favoriteAt ?: song.inLibrary
            seq++
            signals.add(
                Signal.Liked(
                    id = "boot_like_$seq",
                    atEpochMs = ts.toEpochMsSafe(timeZone),
                    localHourOfDay = ts.hour,
                    trackKey = TrackKey(song.videoId),
                    artistIds = song.artistId.orEmpty().filter { it.isNotBlank() }.map { ArtistId(it) },
                    isLiked = true,
                ),
            )
        }

        val playlistsById = playlists.associateBy { it.id }
        val playlistPairs = collectBalancedPlaylistPairs(playlists, MAX_BOOTSTRAP_PLAYLIST_SIGNALS)
        for ((plId, vid) in playlistPairs) {
            val pl = playlistsById[plId] ?: continue
            val song = songsById[vid]
            val ts = pl.inLibrary
            seq++
            signals.add(
                Signal.PlaylistAdded(
                    id = "boot_pl_$seq",
                    atEpochMs = ts.toEpochMsSafe(timeZone),
                    localHourOfDay = ts.hour,
                    trackKey = TrackKey(vid),
                    artistIds = song?.artistId.orEmpty().filter { it.isNotBlank() }.map { ArtistId(it) },
                    playlistId = PlaylistId(pl.id.toString()),
                ),
            )
        }

        return signals.sortedBy { it.atEpochMs }
    }

    internal fun collectBalancedPlaylistPairs(
        playlists: List<LocalPlaylistEntity>,
        maxSignals: Int,
    ): List<Pair<Long, String>> {
        if (playlists.isEmpty() || maxSignals <= 0) return emptyList()
        val cappedPlaylists = playlists.take(MAX_BOOTSTRAP_PLAYLISTS)
        val cursors = IntArray(cappedPlaylists.size)
        val perPlaylistLists = cappedPlaylists.map { pl ->
            pl.tracks.orEmpty().asSequence().filter { it.isNotBlank() }.distinct().toList()
        }
        val out = ArrayList<Pair<Long, String>>(minOf(maxSignals, perPlaylistLists.sumOf { it.size }))
        var progressed = true
        while (out.size < maxSignals && progressed) {
            progressed = false
            for (i in cappedPlaylists.indices) {
                if (out.size >= maxSignals) break
                val idx = cursors[i]
                val tracks = perPlaylistLists[i]
                if (idx < tracks.size) {
                    out.add(cappedPlaylists[i].id to tracks[idx])
                    cursors[i] = idx + 1
                    progressed = true
                }
            }
        }
        return out
    }

    private suspend fun fetchPaginatedPlaybackEvents(
        analyticsRepository: AnalyticsRepository,
        limitTotal: Int,
    ): List<PlaybackEventEntity> {
        val collected = ArrayList<PlaybackEventEntity>(minOf(limitTotal, ANALYTICS_PAGE_SIZE))
        var offset = 0
        while (collected.size < limitTotal) {
            val pageSize = minOf(ANALYTICS_PAGE_SIZE, limitTotal - collected.size)
            val page = runCatching {
                analyticsRepository.getPlaybackEventsByOffsetAndTimestamp(
                    offset = offset,
                    limit = pageSize,
                    cutoffTimestamp = EPOCH_CUTOFF,
                ).firstOrNull().orEmpty()
            }.onFailure { if (it is CancellationException) throw it }.getOrDefault(emptyList())
            if (page.isEmpty()) break
            collected.addAll(page)
            if (page.size < pageSize) break
            offset += page.size
        }

        if (collected.isNotEmpty()) return collected

        // Fallback if a test fake or legacy implementation only populates getPlaybackEventsByOffset.
        return runCatching {
            analyticsRepository.getPlaybackEventsByOffset(offset = 0, limit = limitTotal).firstOrNull().orEmpty()
        }.onFailure { if (it is CancellationException) throw it }.getOrDefault(emptyList())
    }

    private fun LocalDateTime.toEpochMsSafe(tz: TimeZone): Long =
        runCatching { this.toInstant(tz).toEpochMilliseconds() }.getOrDefault(0L)
}
