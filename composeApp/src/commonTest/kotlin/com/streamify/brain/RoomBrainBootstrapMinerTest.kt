package com.streamify.brain

import com.maxrave.domain.data.entities.LocalPlaylistEntity
import com.maxrave.domain.data.entities.SongEntity
import com.maxrave.domain.data.entities.analytics.PlaybackEventEntity
import com.streamify.brain.adapter.RoomBrainBootstrapMiner
import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.Signal
import com.streamify.brain.api.TrackKey
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RoomBrainBootstrapMinerTest {

    private fun song(
        id: String,
        artistId: String = "UC_$id",
        playTime: Long = 0L,
        liked: Boolean = false,
        durationSeconds: Int = 200,
        day: Int = 1,
    ): SongEntity = SongEntity(
        videoId = id,
        artistId = listOf(artistId),
        artistName = listOf("Artist $id"),
        duration = "3:20",
        durationSeconds = durationSeconds,
        isAvailable = true,
        isExplicit = false,
        likeStatus = if (liked) "LIKE" else "INDIFFERENT",
        title = "Track $id",
        videoType = "MUSIC_VIDEO_TYPE_ATV",
        category = null,
        resultType = null,
        liked = liked,
        totalPlayTime = playTime,
        favoriteAt = LocalDateTime(2026, 11, day.coerceIn(1, 28), 14, 0, 0),
        inLibrary = LocalDateTime(2026, 11, day.coerceIn(1, 28), 14, 0, 0),
    )

    @Test
    fun assembleSignalsRespectsBalancedCapsForLargeImportedLibraries() {
        val songs = HashMap<String, SongEntity>()
        val events = (1..1_500).map { idx ->
            val vid = "trk_$idx"
            songs[vid] = song(vid, artistId = "UC_art_${idx % 50}")
            PlaybackEventEntity(
                eventId = idx.toLong(),
                timestamp = LocalDateTime(2026, 11, (idx % 28) + 1, idx % 24, idx % 60, 0),
                videoId = vid,
                durationSecond = 200L,
                listenedSecond = if (idx % 10 == 0) 10L else 180L,
                deviceId = if (idx % 3 == 0) "other_device" else null,
            )
        }
        val likes = (1..700).map { idx ->
            val vid = "liked_$idx"
            song(vid, artistId = "UC_like_${idx % 40}", liked = true, day = (idx % 28) + 1).also {
                songs[vid] = it
            }
        }
        val playlists = (1..30).map { plIdx ->
            val tracks = (1..25).map { tIdx ->
                val vid = "pl_${plIdx}_$tIdx"
                songs[vid] = song(vid, artistId = "UC_pl_$plIdx")
                vid
            }
            LocalPlaylistEntity(
                id = plIdx.toLong(),
                title = "Playlist $plIdx",
                tracks = tracks,
                inLibrary = LocalDateTime(2026, 11, 10, 18, 0, 0),
            )
        }

        val signals = RoomBrainBootstrapMiner.assembleSignals(
            events = events,
            likedSongs = likes,
            playlists = playlists,
            legacyPlayedSongs = emptyList(),
            songsById = songs,
            timeZone = TimeZone.UTC,
        )

        assertTrue(signals.size <= 2_000, "Total bootstrap signals ${signals.size} exceeded 2,000 log cap")
        val playCount = signals.count { it is Signal.Played || it is Signal.Skipped }
        val likeCount = signals.count { it is Signal.Liked }
        val plCount = signals.count { it is Signal.PlaylistAdded }

        assertEquals(RoomBrainBootstrapMiner.MAX_BOOTSTRAP_PLAYS, playCount)
        assertEquals(RoomBrainBootstrapMiner.MAX_BOOTSTRAP_LIKES, likeCount)
        assertEquals(RoomBrainBootstrapMiner.MAX_BOOTSTRAP_PLAYLIST_SIGNALS, plCount)
        assertTrue(signals.any { it is Signal.Skipped }, "Expected early skips preserved alongside plays")
        assertTrue(
            signals.zipWithNext().all { (a, b) -> a.atEpochMs <= b.atEpochMs },
            "Expected chronological ordering by timestamp",
        )
        // Round-robin playlist distribution ensures all 30 playlists got represented inside the 300 cap.
        val representedPlaylists = signals.filterIsInstance<Signal.PlaylistAdded>().map { it.playlistId }.toSet()
        assertEquals(30, representedPlaylists.size)
    }

    @Test
    fun assembleSignalsBackfillsLegacySongPlayTimeWithoutDuplicatingEventTracks() {
        val representedSong = song("ev_trk", artistId = "UC_ev", playTime = 400L)
        val legacySong = song("legacy_trk", artistId = "UC_legacy", playTime = 240L)
        val event = PlaybackEventEntity(
            eventId = 1L,
            timestamp = LocalDateTime(2026, 11, 20, 12, 0, 0),
            videoId = "ev_trk",
            durationSecond = 200L,
            listenedSecond = 190L,
        )

        val signals = RoomBrainBootstrapMiner.assembleSignals(
            events = listOf(event),
            likedSongs = emptyList(),
            playlists = emptyList(),
            legacyPlayedSongs = listOf(representedSong, legacySong),
            songsById = mapOf("ev_trk" to representedSong, "legacy_trk" to legacySong),
            timeZone = TimeZone.UTC,
        )

        val played = signals.filterIsInstance<Signal.Played>()
        // legacy_trk inLibrary (Nov 1) precedes ev_trk playback event (Nov 20) after chronological sort,
        // with legacy playTime=240 treated as play count capped at 10 and ev_trk not duplicated.
        // Each legacy signal records one full listen of the track (durationSeconds=200 -> 200_000 ms),
        // not totalPlayTime interpreted as seconds.
        assertEquals(listOf(TrackKey("legacy_trk"), TrackKey("ev_trk")), played.map { it.trackKey }.distinct())
        assertEquals(10, played.count { it.trackKey == TrackKey("legacy_trk") })
        assertEquals(1, played.count { it.trackKey == TrackKey("ev_trk") })
        val legacySig = played.first { it.trackKey == TrackKey("legacy_trk") }
        assertEquals(listOf(ArtistId("UC_legacy")), legacySig.artistIds)
        assertEquals(200_000L, legacySig.playedMs)
    }
}
