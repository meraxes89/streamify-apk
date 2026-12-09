package com.maxrave.simpmusic.data.lyrics

import kotlinx.serialization.Serializable

/**
 * Unison — a community-submitted lyrics database, the only source here whose
 * contents are contributed rather than licensed. Thin and uneven, and
 * occasionally the only place a track exists. Three shapes come back and it
 * says which: Apple-style TTML, ordinary line-stamped LRC, or plain text.
 */
internal object UnisonProvider {
    private const val BASE = "https://unison.boidu.dev/lyrics"

    suspend fun lyrics(
        query: LyricsQuery,
        http: LyricsHttp,
    ): List<LyricLine>? {
        val params =
            buildList {
                add("song" to query.title)
                add("artist" to query.artist)
                if (!query.album.isNullOrBlank()) add("album" to query.album)
                val seconds = query.durationMs / 1000
                if (seconds > 0) add("duration" to seconds.toString())
            }
        val body = http.get(LyricsHttp.url(BASE, *params.toTypedArray())) ?: return null
        val response = runCatching { LyricsHttp.json.decodeFromString<Response>(body) }.getOrNull()
        if (response?.success != true) return null
        val data = response.data ?: return null
        // Votes/confidence are reported but deliberately not acted on: a fresh
        // submission has none, and refusing those would refuse the database.
        return linesOf(data)
    }

    /** The three shapes, told apart by what the entry says it is. */
    fun linesOf(data: Entry): List<LyricLine>? {
        val text = data.lyrics?.takeIf { it.isNotBlank() } ?: return null
        val lines =
            when {
                data.format.equals(TTML, ignoreCase = true) -> TtmlLyrics.parse(text)
                data.syncType.equals(PLAIN, ignoreCase = true) -> plain(text)
                // Word stamps first: the format field says only "lrc", and an
                // enhanced file is still one. Empty means fall through.
                else -> EnhancedLrc.parse(text).takeIf { it.isNotEmpty() } ?: LrcLibLyrics.parseLrc(text)
            }
        return lines.takeIf { it.isNotEmpty() }
    }

    /** Untimed lyrics: one line each, all stamped zero. */
    private fun plain(text: String): List<LyricLine> =
        text
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { LyricLine(timeMs = 0L, text = it) }
            .toList()

    private const val TTML = "ttml"
    private const val PLAIN = "plain"

    @Serializable
    data class Response(
        val success: Boolean? = null,
        val data: Entry? = null,
    )

    @Serializable
    data class Entry(
        val song: String? = null,
        val artist: String? = null,
        val album: String? = null,
        val lyrics: String? = null,
        /** `ttml` or `lrc`. */
        val format: String? = null,
        /** `wordsync`, `linesync` or `plain`. */
        val syncType: String? = null,
        val confidence: String? = null,
        val voteCount: Int? = null,
    )
}