package com.maxrave.simpmusic.tier1

import DatabaseDao
import android.content.Context
import com.maxrave.domain.data.entities.AlbumEntity
import com.maxrave.domain.data.entities.ArtistEntity
import com.maxrave.domain.data.entities.DownloadState
import com.maxrave.domain.data.entities.LocalPlaylistEntity
import com.maxrave.domain.data.entities.NewFormatEntity
import com.maxrave.domain.data.entities.PairSongLocalPlaylist
import com.maxrave.domain.data.entities.SongEntity
import com.maxrave.domain.extension.now
import com.maxrave.domain.extension.plusSeconds
import com.maxrave.domain.manager.DataStoreManager
import kotlinx.coroutines.runBlocking
import org.koin.mp.KoinPlatform
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Deterministic pre-launch seed for the Tier 1/2 emulator suites.
 *
 * Instrumented tests run in the app process (SimpMusicApplication has already
 * started Koin), so the fixture resolves the real singletons, writes Room +
 * DataStore rows, and only then launches MainActivity — first composition
 * sees the seeded state. Row ids are stable strings and every DAO insert is
 * IGNORE-on-conflict, so re-seeding within one install is a no-op (local
 * playlist excepted: it is created once per run and its id memoized here).
 */
object Tier1Seed {
    const val VIDEO_ID = "tier1-seed-tone"
    const val LIKE_VIDEO_ID = "tier1-seed-like"
    const val ALBUM_ID = "tier1-seed-album"
    const val ARTIST_ID = "tier1-seed-artist"
    const val PLAYLIST_VIDEO_ID = "tier1-seed-playlist-track"
    const val PODCAST_ID = "tier1-seed-podcast"
    const val ADMIN_USER_ID = "tier1-seed-admin-user"
    const val MOOD_PARAMS = "tier1-seed-mood"

    const val SONG_TITLE = "Tier1 Seed Tone"
    const val ALBUM_TITLE = "Tier1 Seed Album"
    const val ARTIST_NAME = "Tier1 Seed Artist"
    const val LOCAL_PLAYLIST_TITLE = "Tier1 Seed Playlist"

    // LibraryDynamicPlaylistType.toStringParams() value for the downloaded list.
    const val DYNAMIC_PLAYLIST_TYPE = "downloaded"

    @Volatile
    var localPlaylistId: Long = -1L
        private set

    private fun dao(): DatabaseDao = KoinPlatform.getKoin().get<DatabaseDao>()

    private fun dataStore(): DataStoreManager = KoinPlatform.getKoin().get<DataStoreManager>()

    /**
     * Seeds prefs first (the v5 sentinel stops StreamifyDefaultsInitializer
     * from overwriting explicit values on a fresh install), then Room rows in
     * FK order (song -> format, playlist -> pair).
     */
    fun seed(context: Context): File {
        val wav = writeSilentWav(context)
        runBlocking {
            val ds = dataStore()
            ds.putString("streamify_defaults_v5_all_applied", DataStoreManager.TRUE)
            ds.setLoggedIn(true)
            ds.setLocalTrackingEnabled(true)
            ds.setJioSaavnEnabled(false)
            val d = dao()
            d.insertSong(seedSong(VIDEO_ID, liked = true))
            d.insertSong(seedSong(LIKE_VIDEO_ID, liked = false))
            d.insertSong(seedSong(PLAYLIST_VIDEO_ID, liked = false))
            d.insertAlbum(
                AlbumEntity(
                    browseId = ALBUM_ID,
                    artistId = listOf(ARTIST_ID),
                    artistName = listOf(ARTIST_NAME),
                    audioPlaylistId = ALBUM_ID,
                    description = "",
                    duration = null,
                    durationSeconds = 60,
                    thumbnails = null,
                    title = ALBUM_TITLE,
                    trackCount = 1,
                    type = "ALBUM",
                    year = "2026",
                    liked = true,
                ),
            )
            d.insertArtist(
                ArtistEntity(
                    channelId = ARTIST_ID,
                    name = ARTIST_NAME,
                    thumbnails = null,
                    followed = true,
                ),
            )
            // file:// format row so resolver-served playback (UI tap path) and
            // direct handler playback both resolve locally, offline.
            val fileUrl = "file://${wav.absolutePath}"
            d.insertNewFormat(
                NewFormatEntity(
                    videoId = VIDEO_ID,
                    itag = 140,
                    mimeType = "audio/x-wav",
                    codecs = "pcm",
                    bitrate = 128000,
                    sampleRate = 8000,
                    contentLength = wav.length(),
                    loudnessDb = null,
                    lengthSeconds = 60,
                    playbackTrackingVideostatsPlaybackUrl = null,
                    playbackTrackingAtrUrl = null,
                    playbackTrackingVideostatsWatchtimeUrl = null,
                    expiredTime = now().plusSeconds(3600),
                    cpn = null,
                    audioUrl = fileUrl,
                    videoUrl = fileUrl,
                ),
            )
            if (localPlaylistId == -1L) {
                val playlistRowId = d.insertLocalPlaylist(LocalPlaylistEntity(title = LOCAL_PLAYLIST_TITLE))
                localPlaylistId = playlistRowId
                d.insertPairSongLocalPlaylist(
                    PairSongLocalPlaylist(playlistId = playlistRowId, songId = VIDEO_ID, position = 0),
                )
            }
        }
        return wav
    }

    private fun seedSong(
        videoId: String,
        liked: Boolean,
    ): SongEntity =
        SongEntity(
            videoId = videoId,
            albumId = ALBUM_ID,
            albumName = ALBUM_TITLE,
            artistId = listOf(ARTIST_ID),
            artistName = listOf(ARTIST_NAME),
            duration = "1:00",
            durationSeconds = 60,
            isAvailable = true,
            isExplicit = false,
            likeStatus = "INDIFFERENT",
            // w544 + h544 makes toGenericMediaItem() mark the item as a song.
            thumbnails = "https://i.ytimg.com/vi/$videoId/w544-h544",
            title = SONG_TITLE,
            videoType = "MUSIC_VIDEO_TYPE_ATV",
            category = null,
            resultType = null,
            liked = liked,
            downloadState = DownloadState.STATE_DOWNLOADED,
        )

    fun setYouTubeLoggedIn(loggedIn: Boolean) {
        runBlocking { dataStore().setLoggedIn(loggedIn) }
    }

    fun setLocalTracking(enabled: Boolean) {
        runBlocking { dataStore().setLocalTrackingEnabled(enabled) }
    }

    suspend fun likedVideoIds(): List<String> = dao().getLikedSongs(limit = 50, offset = 0).map { it.videoId }

    suspend fun setLiked(
        videoId: String,
        liked: Boolean,
    ) {
        dao().updateLiked(liked = if (liked) 1 else 0, videoId = videoId)
    }

    /** 60 s of silence as a WAV in cacheDir (pattern: SimpleMediaServiceTaskRemovalTest). */
    fun writeSilentWav(context: Context): File {
        val sampleRate = 8_000
        val samples = sampleRate * 60
        val data = ByteArray(samples * 2)
        val out = ByteArrayOutputStream()

        fun writeU16LE(v: Int) {
            out.write(v and 0xFF)
            out.write((v shr 8) and 0xFF)
        }

        fun writeU32LE(v: Int) {
            writeU16LE(v and 0xFFFF)
            writeU16LE((v ushr 16) and 0xFFFF)
        }
        out.write("RIFF".toByteArray())
        writeU32LE(36 + data.size)
        out.write("WAVEfmt ".toByteArray())
        writeU32LE(16)
        writeU16LE(1) // PCM
        writeU16LE(1) // mono
        writeU32LE(sampleRate)
        writeU32LE(sampleRate * 2)
        writeU16LE(2)
        writeU16LE(16)
        out.write("data".toByteArray())
        writeU32LE(data.size)
        out.write(data)
        val file = File(context.cacheDir, "tier1_seed_tone.wav")
        file.writeBytes(out.toByteArray())
        return file
    }
}