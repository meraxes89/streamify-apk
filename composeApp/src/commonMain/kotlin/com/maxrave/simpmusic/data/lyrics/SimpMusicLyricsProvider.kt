package com.maxrave.simpmusic.data.lyrics

import kotlinx.serialization.Serializable
import kotlin.math.abs

/**
 * Lyrics from SimpMusic's community database, keyed on the YouTube video id —
 * the exact track playing, so it cannot fetch the wrong edit. The host
 * geoblocks some regions (403 with a denial body); a miss here is permanent
 * for that user and the ladder simply carries on past it.
 *
 * Rich sync arrives HTML-escaped; [EnhancedLrc.parse] path decodes it.
 */
internal object SimpMusicLyricsProvider {
    private const val BASE = "https://api-lyrics.simpmusic.org/v1/"

    /** Duration slack when the database holds several cuts of one video. */
    private const val DURATION_TOLERANCE_SECONDS = 10

    /** A matched track's lines plus its community record id/vote, for the vote flow. */
    data class Match(
        val lines: List<LyricLine>,
        val recordId: String?,
        val vote: Int?,
    )

    suspend fun lyrics(
        videoId: String,
        durationMs: Long,
        http: LyricsHttp,
    ): Match? {
        if (videoId.isBlank()) return null
        val body = http.get(BASE + videoId) ?: return null
        val response = runCatching { LyricsHttp.json.decodeFromString<Response>(body) }.getOrNull()
        if (response == null || !response.success) return null

        val seconds = (durationMs / 1000).toInt()
        val track =
            response.data
                .orEmpty()
                .filter { seconds <= 0 || abs((it.duration ?: 0) - seconds) <= DURATION_TOLERANCE_SECONDS }
                .minByOrNull { abs((it.duration ?: 0) - seconds) }
                ?: return null

        // Word timing first; line-synced from here is still better than nothing.
        val lines =
            track.richSyncLyrics
                ?.takeIf { it.isNotBlank() }
                ?.let { EnhancedLrc.parse(it) }
                ?.takeIf { it.isNotEmpty() }
                ?: track.syncedLyrics
                    ?.takeIf { it.isNotBlank() }
                    ?.let { LrcLibLyrics.parseLrc(it) }
                    ?.takeIf { it.isNotEmpty() }
                ?: return null
        return Match(lines, track.id, track.vote)
    }

    @Serializable
    data class Response(
        val success: Boolean = false,
        val data: List<Track>? = null,
    )

    @Serializable
    data class Track(
        val id: String? = null,
        val vote: Int? = null,
        val duration: Int? = null,
        val richSyncLyrics: String? = null,
        val syncedLyrics: String? = null,
        val plainLyrics: String? = null,
    )
}