package com.maxrave.data.repository

import DatabaseDao
import androidx.room.Room
import com.maxrave.data.db.Converters
import com.maxrave.data.db.MusicDatabase
import com.maxrave.domain.data.entities.NewFormatEntity
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDateTime
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Regression suite for #561: the expiry/tracking refresh behind `updateFormat`
 * must never write its stale snapshot over a row a concurrent insert (a JioSaavn
 * upgrade landing during the refresh's `player()` call) replaced underneath it.
 * Runs against a real Room database so the conditional SQL itself is exercised,
 * including the `expired_time` epoch-millis converter round-trip.
 */
class NewFormatConditionalRefreshTest {
    private val oldExpiredTime = LocalDateTime(2026, 1, 1, 0, 0, 0)
    private val newExpiredTime = LocalDateTime(2026, 1, 1, 6, 0, 0)

    private fun youTubeRow(audioUrl: String? = OLD_AUDIO_URL) =
        NewFormatEntity(
            videoId = VIDEO_ID,
            itag = 251,
            mimeType = "audio/webm",
            codecs = "opus",
            bitrate = 160_000,
            sampleRate = 48_000,
            contentLength = 1_000L,
            loudnessDb = null,
            lengthSeconds = 200,
            playbackTrackingVideostatsPlaybackUrl = OLD_PLAYBACK_URL,
            playbackTrackingAtrUrl = OLD_ATR_URL,
            playbackTrackingVideostatsWatchtimeUrl = OLD_WATCHTIME_URL,
            expiredTime = oldExpiredTime,
            cpn = OLD_CPN,
            audioUrl = audioUrl,
            videoUrl = null,
        )

    /** Mirrors the row `attemptSaavnOnly` inserts: itag 0, tracking/cpn carried over. */
    private fun saavnRow() =
        NewFormatEntity(
            videoId = VIDEO_ID,
            itag = 0,
            mimeType = "audio/mp4",
            codecs = "mp4a.40.2",
            bitrate = 320_000,
            sampleRate = null,
            contentLength = null,
            loudnessDb = null,
            lengthSeconds = 200,
            playbackTrackingVideostatsPlaybackUrl = OLD_PLAYBACK_URL,
            playbackTrackingAtrUrl = OLD_ATR_URL,
            playbackTrackingVideostatsWatchtimeUrl = OLD_WATCHTIME_URL,
            expiredTime = LocalDateTime(2026, 1, 1, 1, 0, 0),
            cpn = OLD_CPN,
            audioUrl = SAAVN_AUDIO_URL,
            videoUrl = null,
        )

    private suspend fun DatabaseDao.refresh(old: NewFormatEntity): Int =
        refreshNewFormatIfUnchanged(
            videoId = old.videoId,
            oldExpiredTime = old.expiredTime,
            oldAudioUrl = old.audioUrl,
            newExpiredTime = newExpiredTime,
            cpn = NEW_CPN,
            playbackUrl = NEW_PLAYBACK_URL,
            atrUrl = NEW_ATR_URL,
            watchtimeUrl = NEW_WATCHTIME_URL,
        )

    @Test
    fun refreshAppliesToUnchangedRow() =
        runBlocking {
            withDatabase { dao ->
                val old = youTubeRow()
                dao.insertNewFormat(old)

                assertEquals(1, dao.refresh(old))

                val row = dao.getNewFormat(VIDEO_ID)
                assertEquals(newExpiredTime, row?.expiredTime)
                assertEquals(NEW_CPN, row?.cpn)
                assertEquals(NEW_PLAYBACK_URL, row?.playbackTrackingVideostatsPlaybackUrl)
                assertEquals(NEW_ATR_URL, row?.playbackTrackingAtrUrl)
                assertEquals(NEW_WATCHTIME_URL, row?.playbackTrackingVideostatsWatchtimeUrl)
                assertEquals(OLD_AUDIO_URL, row?.audioUrl)
                assertEquals(251, row?.itag)
            }
        }

    @Test
    fun refreshIsNoOpAfterConcurrentSaavnReplace() =
        runBlocking {
            withDatabase { dao ->
                val old = youTubeRow()
                dao.insertNewFormat(old)
                // The upgrade lands while the refresh's player() call is in flight.
                val saavn = saavnRow()
                dao.insertNewFormat(saavn)

                assertEquals(0, dao.refresh(old))

                val row = dao.getNewFormat(VIDEO_ID)
                assertEquals(0, row?.itag)
                assertEquals(SAAVN_AUDIO_URL, row?.audioUrl)
                assertEquals(saavn.expiredTime, row?.expiredTime)
                assertEquals(320_000, row?.bitrate)
                assertEquals(OLD_CPN, row?.cpn)
            }
        }

    @Test
    fun refreshMatchesNullAudioUrlSnapshot() =
        runBlocking {
            withDatabase { dao ->
                val old = youTubeRow(audioUrl = null)
                dao.insertNewFormat(old)

                assertEquals(1, dao.refresh(old))
                assertEquals(newExpiredTime, dao.getNewFormat(VIDEO_ID)?.expiredTime)

                // A null snapshot must not match a row that gained a URL meanwhile.
                dao.insertNewFormat(youTubeRow())
                assertEquals(0, dao.refresh(old))
                assertEquals(OLD_AUDIO_URL, dao.getNewFormat(VIDEO_ID)?.audioUrl)
            }
        }

    private fun withDatabase(block: suspend (DatabaseDao) -> Unit) =
        runBlocking {
            val dir = Files.createTempDirectory("new-format-refresh-test").toFile()
            val db =
                Room
                    .databaseBuilder<MusicDatabase>(name = File(dir, "test.db").absolutePath)
                    .addTypeConverter(Converters())
                    .build()
            try {
                block(db.getDatabaseDao())
            } finally {
                db.close()
                dir.deleteRecursively()
            }
        }

    private companion object {
        const val VIDEO_ID = "video-a"
        const val OLD_AUDIO_URL = "https://old.example/audio.webm"
        const val SAAVN_AUDIO_URL = "https://saavncdn.example/audio.aac"
        const val OLD_CPN = "old-cpn"
        const val NEW_CPN = "new-cpn"
        const val OLD_PLAYBACK_URL = "https://old.example/playback"
        const val OLD_ATR_URL = "https://old.example/atr"
        const val OLD_WATCHTIME_URL = "https://old.example/watchtime"
        const val NEW_PLAYBACK_URL = "https://new.example/playback"
        const val NEW_ATR_URL = "https://new.example/atr"
        const val NEW_WATCHTIME_URL = "https://new.example/watchtime"
    }
}