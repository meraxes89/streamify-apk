package com.maxrave.simpmusic.data.lyrics

/** One track's identifying facts, as every ladder provider is asked for it. */
data class LyricsQuery(
    val videoId: String,
    val title: String,
    val artist: String,
    val durationMs: Long,
    val album: String? = null,
    val isrc: String? = null,
    /** Every credited artist, primary first; [artist] is the primary for providers keyed on one name. */
    val artists: List<String> = listOf(artist),
)

/**
 * A YouTube title as a lyrics database would have indexed it.
 *
 * Only credits and packaging are taken off: who else is on the recording, and
 * how the upload was labelled. Those are not part of the recording's name
 * anywhere. Anything naming a *different recording* stays — "(Remix)",
 * "(Acoustic)", "(Live)", "(Remastered 2011)", "(Sped Up)" — because
 * stripping those turns a search for one recording into a search for another
 * and returns confidently wrong words instead of an honest miss.
 */
fun String.forLyricsSearch(): String {
    var name = this
    CREDITS.forEach { pattern -> name = pattern.replace(name, " ") }
    return name
        .replace(WHITESPACE, " ")
        .trim()
        .trimEnd(',', '-', '–', '—')
        .trim()
        .ifBlank { trim() }
}

/** Trims " - Topic" off an auto-generated channel name. */
fun String.artistForLyricsSearch(): String = removeSuffix(" - Topic").trim().ifBlank { trim() }

private val WHITESPACE = Regex("""\s+""")

private val CREDITS =
    listOf(
        Regex("""\s*[(\[]\s*(feat|ft|featuring|with)\b[^)\]]*[)\]]""", RegexOption.IGNORE_CASE),
        Regex("""\s+(feat|ft|featuring)\.?\s+.*$""", RegexOption.IGNORE_CASE),
        Regex(
            """\s*[(\[]\s*(official\s*)?(music\s*)?""" +
                """(video|audio|visuali[sz]er|lyrics?\s*video|lyrics?|m/?v|hd|hq|4k|full\s*song)""" +
                """\s*[)\]]""",
            RegexOption.IGNORE_CASE,
        ),
        Regex("""\s*[(\[]\s*official\s*[)\]]""", RegexOption.IGNORE_CASE),
    )