package com.maxrave.simpmusic.data.lyrics

import kotlin.math.abs
import kotlin.math.max

/** How much timing a lyrics answer carries. */
internal enum class SyncTier { NONE, LINE, WORD }

/**
 * One provider's answer plus the recording facts it was matched on, so the
 * repository can run every gated answer past [LyricsMatchGate] before it is
 * allowed to win — or reach the Room cache. [durationMs] is always
 * milliseconds (never seconds), wherever the provider got it from.
 *
 * [strictDuration] says how much to trust that duration: true for answers
 * whose timing is exact (TTML / KRC word sync, catalogue-millisecond
 * durations) — gated to ±[LyricsMatchGate.STRICT_TOLERANCE_MS]; false for
 * search LRC from community mirrors, gated to the looser window. It rides on
 * the candidate because providers, not call sites, know which they are.
 */
internal data class LyricsCandidate(
    val providerId: String,
    val title: String,
    val artist: String,
    val durationMs: Long?,
    val isrc: String? = null,
    val strictDuration: Boolean,
    val syncTier: SyncTier,
    val lines: List<LyricLine>,
)

/**
 * The single acceptance test for provider answers that carry recording
 * metadata. Pure and provider-agnostic: ISRC equality short-circuits
 * everything; otherwise the version words must name the same recording
 * (live ≠ studio ≠ sped-up), the core title and a credited artist must
 * match, and the lengths must be close — strictly when the candidate's own
 * timing is exact (TTML/KRC, [LyricsCandidate.strictDuration]), loosely for
 * search LRC. A wrong recording's words sung in time are worse than an
 * honest miss, so every check is a requirement, not a score.
 */
internal object LyricsMatchGate {
    fun tierOf(lines: List<LyricLine>): SyncTier =
        when {
            lines.any { it.isWordSynced } -> SyncTier.WORD
            lines.any { it.timeMs > 0L } -> SyncTier.LINE
            else -> SyncTier.NONE
        }

    fun accept(
        query: LyricsQuery,
        candidate: LyricsCandidate,
    ): Boolean {
        val wantedIsrc =
            query.isrc
                ?.trim()
                ?.uppercase()
                ?.takeIf { it.isNotEmpty() }
        val candidateIsrc =
            candidate.isrc
                ?.trim()
                ?.uppercase()
                ?.takeIf { it.isNotEmpty() }
        if (wantedIsrc != null && candidateIsrc != null) return wantedIsrc == candidateIsrc

        if (candidate.title.isBlank()) return false
        if (versionTokens(candidate.title) != versionTokens(query.title)) return false
        if (!titleMatches(candidate.title, query.title)) return false
        if (!artistMatches(query, candidate.artist)) return false

        val wantedMs = query.durationMs
        val candidateMs = candidate.durationMs
        if (wantedMs > 0L && candidateMs != null && candidateMs > 0L) {
            val tolerance =
                if (candidate.strictDuration) STRICT_TOLERANCE_MS else LOOSE_TOLERANCE_MS
            if (abs(candidateMs - wantedMs) > tolerance) return false
        }
        return true
    }

    private fun titleMatches(
        candidateTitle: String,
        queryTitle: String,
    ): Boolean {
        val wanted = coreOf(queryTitle)
        val offered = coreOf(candidateTitle)
        if (wanted.isEmpty() || offered.isEmpty()) return false
        return offered == wanted || similarity(offered, wanted) >= TITLE_SIMILARITY_THRESHOLD
    }

    private fun artistMatches(
        query: LyricsQuery,
        candidateArtist: String,
    ): Boolean {
        val wanted = (query.artists + query.artist).flatMap(::artistsOf).toSet()
        if (wanted.isEmpty()) return true
        // A candidate that names no artist cannot prove it is the queried
        // recording — the ISRC short-circuit above is the one exception.
        if (candidateArtist.isBlank()) return false
        return artistsOf(candidateArtist).any { it in wanted }
    }

    /** "Song (Live) - 2011 Remaster" → "song". */
    private fun coreOf(title: String): String =
        normalized(title.replace(BRACKETED, " ").substringBefore(" - "))
            .ifEmpty { normalized(title) }

    /** The version words in the parts [coreOf] throws away. */
    private fun versionTokens(title: String): Set<String> {
        val extras =
            (BRACKETED.findAll(title).joinToString(" ") { it.value } + " " + title.substringAfter(" - ", ""))
                .replace(BENIGN_VERSION_PHRASES, " ")
        return normalized(extras).split(' ').filter { it in VERSION_WORDS }.toSet()
    }

    private fun artistsOf(artist: String): Set<String> =
        artist
            .split(ARTIST_SEPARATORS)
            .map(::normalized)
            .filter { it.isNotEmpty() }
            .toSet()

    private fun similarity(
        a: String,
        b: String,
    ): Double {
        if (a == b) return 1.0
        val maxLen = max(a.length, b.length)
        if (maxLen == 0) return 1.0
        return 1.0 - levenshtein(a, b).toDouble() / maxLen.toDouble()
    }

    private fun levenshtein(
        a: String,
        b: String,
    ): Int {
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var previous = IntArray(b.length + 1) { it }
        var current = IntArray(b.length + 1)
        for (i in 1..a.length) {
            current[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                current[j] =
                    minOf(
                        previous[j] + 1,
                        current[j - 1] + 1,
                        previous[j - 1] + cost,
                    )
            }
            val swap = previous
            previous = current
            current = swap
        }
        return previous[b.length]
    }

    /**
     * Lowercase, accents off, only letters and digits — the same small
     * Latin map `LrcRedLyrics` uses (no normalizer exists in common Kotlin).
     * Combining marks are kept so Indic/Devanagari vowel signs stay intact.
     */
    private fun normalized(value: String): String =
        value
            .lowercase()
            .map { char ->
                when (char) {
                    in 'à'..'å', in 'À'..'Å' -> "a"
                    'æ', 'Æ' -> "ae"
                    'ç', 'Ç' -> "c"
                    in 'è'..'ë', in 'È'..'Ë' -> "e"
                    in 'ì'..'ï', in 'Ì'..'Ï' -> "i"
                    'ñ', 'Ñ' -> "n"
                    in 'ò'..'ö', in 'Ò'..'Ö' -> "o"
                    'ø', 'Ø' -> "o"
                    in 'ù'..'ü', in 'Ù'..'Ü' -> "u"
                    'ý', 'ÿ', 'Ý' -> "y"
                    'ß' -> "ss"
                    else -> char.toString()
                }
            }.joinToString("")
            .map { if (it.isLetterOrDigit() || it.isCombiningMark()) it else ' ' }
            .joinToString("")
            .replace(WHITESPACE, " ")
            .trim()

    private fun Char.isCombiningMark(): Boolean =
        category == CharCategory.NON_SPACING_MARK ||
            category == CharCategory.COMBINING_SPACING_MARK ||
            category == CharCategory.ENCLOSING_MARK

    private const val STRICT_TOLERANCE_MS = 3_000L
    private const val LOOSE_TOLERANCE_MS = 10_000L
    private const val TITLE_SIMILARITY_THRESHOLD = 0.88

    private val BRACKETED = Regex("""[(\[][^)\]]*[)\]]""")
    private val BENIGN_VERSION_PHRASES = Regex("""\b(?:radio\s+edit|album\s+version)\b""", RegexOption.IGNORE_CASE)
    private val WHITESPACE = Regex("""\s+""")
    private val ARTIST_SEPARATORS =
        Regex(
            """\s*(?:,|&|;|/|\s+and\s+|\s+x\s+|\s+with\s+|\s+feat\.?\s+|\s+ft\.?\s+)\s*""",
            RegexOption.IGNORE_CASE,
        )

    /** Bracket words that make it a different recording, not a different label. */
    private val VERSION_WORDS =
        setOf(
            "live",
            "remix",
            "remixed",
            "mix",
            "acoustic",
            "unplugged",
            "instrumental",
            "karaoke",
            "cappella",
            "acapella",
            "demo",
            "edit",
            "cover",
            "sped",
            "slowed",
            "reverb",
            "nightcore",
            "lofi",
            "orchestral",
            "extended",
        )
}