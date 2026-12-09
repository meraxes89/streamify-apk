package com.maxrave.simpmusic.data.lyrics

/**
 * Word-timed lyrics from BetterLyrics — no track-id lookup, no token, no
 * login, keyed on title/artist/duration and answering with Apple TTML. The
 * Portato endpoint is the same door onto QQ Music's karaoke timings.
 */
internal object BetterLyricsProvider {
    private const val BASE = "https://lyrics-api.boidu.dev/getLyrics"
    private const val PORTATO = "https://lyrics-api.boidu.dev/qq/getLyrics"

    suspend fun lyrics(
        query: LyricsQuery,
        http: LyricsHttp,
    ): List<LyricLine>? = fetch(BASE, query, http)

    /** QQ Music's karaoke timings through BetterLyrics' Portato endpoint. */
    suspend fun portato(
        query: LyricsQuery,
        http: LyricsHttp,
    ): List<LyricLine>? = fetch(PORTATO, query, http)

    private suspend fun fetch(
        endpoint: String,
        query: LyricsQuery,
        http: LyricsHttp,
    ): List<LyricLine>? {
        val params =
            buildList {
                add("s" to query.title)
                add("a" to query.artist)
                val seconds = query.durationMs / 1000
                if (seconds > 0) add("d" to seconds.toString())
                if (!query.album.isNullOrBlank()) add("al" to query.album)
            }
        val body = http.get(LyricsHttp.url(endpoint, *params.toTypedArray())) ?: return null
        return ProviderLyrics.parse(body)
    }
}