package com.maxrave.simpmusic.data.lyrics

/** Line-synced community LRC scraped from Megalobiz (hidden source; kept for a host that may return). */
internal object MegalobizProvider {
    private const val BASE = "https://www.megalobiz.com"

    suspend fun lyrics(
        query: LyricsQuery,
        http: LyricsHttp,
    ): List<LyricLine>? {
        val results =
            http.get(
                LyricsHttp.url(
                    "$BASE/searchall",
                    "qry" to "${query.artist} ${query.title}".trim(),
                ),
            ) ?: return null
        val path = LRC_LINK.find(results)?.groupValues?.get(1) ?: return null
        val page = http.get(BASE + path.replace("&amp;", "&")) ?: return null
        val raw = LRC_BODY.find(page)?.groupValues?.get(1) ?: return null
        val lrc =
            raw
                .replace(Regex("""(?i)<br\s*/?>"""), "\n")
                .replace(Regex("""<[^>]+>"""), "")
                .let(EnhancedLrc::decodeEntities)
        return LrcLibLyrics.parseLrc(lrc).takeIf { lines -> lines.any { it.text.isNotBlank() } }
    }

    private val LRC_LINK = Regex("""href=["'](/lrc/maker/download/[^"']+)["']""", RegexOption.IGNORE_CASE)
    private val LRC_BODY =
        Regex(
            """id=["']lrc_[^"']*_details["'][^>]*>(.*?)</span>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
}