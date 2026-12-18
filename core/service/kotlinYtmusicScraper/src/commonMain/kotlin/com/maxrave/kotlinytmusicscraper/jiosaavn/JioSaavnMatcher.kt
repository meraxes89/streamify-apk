package com.maxrave.kotlinytmusicscraper.jiosaavn

import kotlin.math.abs

/**
 * The judgement core of BitChord's `TrackMatcher`, reduced to what a JioSaavn
 * swap needs: title identity with packaging stripped and version markers
 * kept, shared-artist and runtime checks, and the catalogue-collision guard.
 * Scoring follows BitChord's `score()`: runtime drift is ranked (tight ≤3s,
 * loose ≤30s, wider only with a credited artist), title containment rescues
 * near-identical cores, and an exact title+runtime may stand in for a
 * disagreeing credit. Romaji transliteration and the
 * NFKC/`java.text.Normalizer` normalization are still dropped — commonMain
 * has no Normalizer, so accents fold through the Latin table in [foldLatin]
 * instead. A candidate this subset cannot prove is the same recording is
 * refused, and the caller falls back to YouTube.
 */
internal object JioSaavnMatcher {
    /** Same-recording runtime window for a swap (BitChord `SAME_RECORDING_SEC`). */
    const val SAME_RECORDING_SEC = 3

    /** Window inside which album disagreement counts as a collision (BitChord `DURATION_LIMIT_SEC`). */
    const val DURATION_LIMIT_SEC = 30

    data class Target(
        val title: String,
        val artist: String = "",
        val durationSec: Int? = null,
        val album: String? = null,
        val isExplicit: Boolean? = null,
        val isVideo: Boolean = false,
    )

    data class Candidate(
        val id: String,
        val title: String,
        val artist: String,
        val album: String? = null,
        val durationSec: Int? = null,
        val isExplicit: Boolean? = null,
    )

    fun queries(target: Target): List<String> {
        val title = searchableTitle(target.title, target.artist)
        if (title.isBlank()) return emptyList()
        val artist = primaryArtist(target.artist)
        val out = if (artist.isBlank()) mutableListOf(title) else mutableListOf("$title $artist", title)
        // No romaji/other-script rescue query in this subset (see class doc).
        return out.distinct()
    }

    internal fun searchableTitle(
        title: String,
        artist: String = "",
    ): String = parseTitle(title, artist).let { (it.words + it.versions.sorted()).joinToString(" ") }

    fun primaryArtist(artist: String): String {
        val primary =
            normalize(artist)
                .split(ARTIST_SEPARATORS)
                .firstOrNull()
                ?.trim()
                .orEmpty()
        return primary.takeUnless { foldLatin(it) in YOUTUBE_TYPE_LABELS }.orEmpty()
    }

    fun sharesArtist(
        wanted: String,
        got: String,
    ): Boolean {
        val want = artistNames(wanted)
        val have = artistNames(got)
        return want.isNotEmpty() &&
            have.isNotEmpty() &&
            want.any { w -> have.any { h -> sameArtist(w, h) } }
    }

    /** Both runtimes must be stated and within [seconds] of each other. */
    fun withinSeconds(
        candidateSec: Int?,
        targetSec: Int?,
        seconds: Int,
    ): Boolean {
        val wanted = targetSec ?: return false
        val got = candidateSec ?: return false
        return abs(wanted - got) <= seconds
    }

    /**
     * True when otherwise-acceptable rows describe more than one release and
     * the target names no album to choose between them (BitChord's guard:
     * refusing to guess is the correct source miss).
     */
    fun hasConflictingAlbums(
        candidates: List<Candidate>,
        target: Target,
    ): Boolean {
        if (!target.album.isNullOrBlank()) return false
        val comparable =
            if (target.durationSec != null) {
                candidates.filter { withinSeconds(it.durationSec, target.durationSec, DURATION_LIMIT_SEC) }
            } else {
                candidates
            }
        if (target.durationSec != null && comparable.isEmpty()) return false
        return comparable.mapNotNull { albumKey(it.album) }.distinct().size > 1
    }

    /** The one close candidate credited more fully than every rival, or null on any tie. */
    fun uniquelyMostCreditedCloseMatch(
        candidates: List<Candidate>,
        target: Target,
    ): Candidate? {
        val close = candidates.filter { withinSeconds(it.durationSec, target.durationSec, DURATION_LIMIT_SEC) }
        if (close.size < 2) return null
        val ranked = close.map { it to artistNames(it.artist).size }
        val topCredits = ranked.maxOfOrNull { it.second } ?: return null
        if (topCredits < 2) return null
        return ranked.filter { it.second == topCredits }.map { it.first }.singleOrNull()
    }

    /** Why a candidate was refused; counted by the service for diagnostics. */
    internal enum class RejectReason { TITLE, VERSION, DURATION, ARTIST, EXPLICIT }

    /** Ranked provable matches plus per-reason refusal counts for one search page. */
    internal data class RankedResult(
        val ranked: List<Candidate>,
        val rejects: Map<RejectReason, Int>,
    )

    private data class Scored(
        val score: Int,
        /** The candidate's credit agreed (or neither side named one); see [rankedWithDiagnostics]. */
        val credited: Boolean,
    )

    /**
     * The best candidate that is provably [target], or null — see
     * [rankedCandidates] for the full list the service tries in order.
     */
    fun pickBest(
        candidates: List<Candidate>,
        target: Target,
    ): Candidate? = rankedCandidates(candidates, target).firstOrNull()

    /**
     * Every candidate that provably is [target], most confident first, with
     * the catalogue-collision guard applied (BitChord's Saavn rule in
     * `matchAndStream`): conflicting albums with no uniquely fullest credit
     * refuse the whole page rather than guess.
     */
    fun rankedCandidates(
        candidates: List<Candidate>,
        target: Target,
    ): List<Candidate> = rankedWithDiagnostics(candidates, target).ranked

    internal fun rankedWithDiagnostics(
        candidates: List<Candidate>,
        target: Target,
    ): RankedResult {
        val rejects = mutableMapOf<RejectReason, Int>()
        val scored =
            candidates.withIndex().mapNotNull { (index, candidate) ->
                val (result, reason) = scoreCandidate(candidate, target)
                if (result == null) {
                    if (reason != null) rejects[reason] = (rejects[reason] ?: 0) + 1
                    null
                } else {
                    Triple(index, candidate, result)
                }
            }
        // A credited row always beats an override row (BitChord `ranked`):
        // keep the override-only matches only when nothing credited scored.
        val credited = scored.filter { it.third.credited }
        val pool = credited.ifEmpty { scored }
        val ranked =
            pool
                .sortedWith(compareByDescending<Triple<Int, Candidate, Scored>> { it.third.score }.thenBy { it.first })
                .map { it.second }
        if (ranked.isEmpty()) return RankedResult(emptyList(), rejects)
        if (hasConflictingAlbums(ranked, target)) {
            val canonical = uniquelyMostCreditedCloseMatch(ranked, target) ?: return RankedResult(emptyList(), rejects)
            return RankedResult(listOf(canonical), rejects)
        }
        return RankedResult(ranked, rejects)
    }

    /**
     * How confident [candidate] is the same recording as [target], or the
     * reason it is refused (BitChord `TrackMatcher.score`, minus romaji and
     * translation rescue). Duration is scored, not a veto to ±3s: ≤30s of
     * drift passes, and a credited artist widens that to [VIDEO_DURATION_LIMIT_SEC]
     * because music-video runtimes carry visual intros/outros the audio omits.
     */
    private fun scoreCandidate(
        candidate: Candidate,
        target: Target,
    ): Pair<Scored?, RejectReason?> {
        val wanted = parseTitle(target.title, target.artist)
        val got = parseTitle(candidate.title, candidate.artist)
        if (wanted.core.isEmpty() || got.core.isEmpty()) return null to RejectReason.TITLE
        val titleMatch =
            wanted.core == got.core ||
                (
                    wanted.core.length > 3 &&
                        got.core.length > 3 &&
                        (wanted.core.contains(got.core) || got.core.contains(wanted.core))
                )
        if (!titleMatch) return null to RejectReason.TITLE
        // Version markers carried by the candidate's album complete its row in
        // the two safe directions only: the no-vocal takes always, and any
        // marker the target itself asked for. Everything else on an album is
        // compilation naming and is ignored.
        val albumMarks = albumVersionMarkers(candidate.album)
        val effectiveVersions = got.versions + (albumMarks intersect NOVOCAL_TAKES) + (albumMarks intersect wanted.versions)
        if (wanted.versions != effectiveVersions) return null to RejectReason.VERSION
        val creditedArtist = artistScore(target.artist, candidate.artist)
        val duration =
            durationScore(target.durationSec, candidate.durationSec, allowVideoDrift = creditedArtist != null)
                ?: return null to RejectReason.DURATION
        // Credits may name different people for the same master (the film
        // composer vs the singer). A matched title (exact, or by containment
        // above) at an identical runtime is allowed to stand in for a shared
        // credit — and only that. This mirrors BitChord's score(): its
        // title-match test already includes containment, and the override
        // adds no exact-core requirement of its own.
        val artist =
            creditedArtist
                ?: CREDITS_DISAGREE.takeIf {
                    !target.isVideo && withinSeconds(candidate.durationSec, target.durationSec, CREDIT_OVERRIDE_SEC)
                }
                ?: return null to RejectReason.ARTIST
        // Explicitness is identity (BitChord explicitScore): a clean copy of an
        // explicit track — or an explicit copy of a clean one — is a different
        // recording to the listener. Unknown on either side cannot mismatch.
        val explicit = explicitScore(target.isExplicit, candidate.isExplicit) ?: return null to RejectReason.EXPLICIT
        val score = BASE + artist + duration + albumScore(target.album, candidate.album) + explicit + contextScore(wanted, got)
        return Scored(score = score, credited = creditedArtist != null) to null
    }

    private fun artistScore(
        wanted: String,
        got: String,
    ): Int? {
        val want = artistNames(wanted)
        val have = artistNames(got)
        if (want.isEmpty() || have.isEmpty()) return 0
        if (!sharesArtist(wanted, got)) return null
        return if (want == have) ARTIST_EXACT else ARTIST_SHARED
    }

    private fun durationScore(
        wantedSec: Int?,
        gotSec: Int?,
        allowVideoDrift: Boolean = false,
    ): Int? {
        if (wantedSec == null || gotSec == null) return 0
        val drift = abs(wantedSec - gotSec)
        return when {
            drift > DURATION_LIMIT_SEC && allowVideoDrift && drift <= VIDEO_DURATION_LIMIT_SEC -> 0
            drift > DURATION_LIMIT_SEC -> null
            drift <= SAME_RECORDING_SEC -> DURATION_TIGHT
            else -> DURATION_LOOSE
        }
    }

    private fun explicitScore(
        wanted: Boolean?,
        got: Boolean?,
    ): Int? =
        when {
            wanted == null || got == null -> 0
            wanted != got -> null
            else -> EXPLICIT_EXACT
        }

    private fun albumScore(
        wanted: String?,
        got: String?,
    ): Int {
        val want = albumKey(wanted) ?: return 0
        val have = albumKey(got) ?: return 0
        return if (want == have) ALBUM_EXACT else 0
    }

    private fun contextScore(
        wanted: TitleParts,
        got: TitleParts,
    ): Int = if (wanted.context.any { it in got.context }) CONTEXT_SHARED else 0

    /** Version markers carried by a release name, read with the title parser. */
    internal fun albumVersionMarkers(album: String?): Set<String> =
        if (album.isNullOrBlank()) emptySet() else parseTitle(album).versions

    // Scoring weights and bars, from BitChord's TrackMatcher.
    private const val BASE = 100
    private const val ARTIST_EXACT = 25
    private const val ARTIST_SHARED = 10
    private const val CREDITS_DISAGREE = -30
    private const val CREDIT_OVERRIDE_SEC = 2
    private const val DURATION_TIGHT = 40
    private const val DURATION_LOOSE = 15
    private const val ALBUM_EXACT = 35
    private const val EXPLICIT_EXACT = 20
    private const val CONTEXT_SHARED = 20
    private const val VIDEO_DURATION_LIMIT_SEC = 90

    /** No-vocal takes an album name may confer on a plain-titled row (BitChord `NOVOCAL_TAKES`). */
    private val NOVOCAL_TAKES = setOf("instrumental", "karaoke", "acapella", "acappella", "backing", "stems", "stem")

    internal data class TitleParts(
        val words: List<String>,
        val core: String,
        val versions: Set<String>,
        val context: Set<String>,
    )

    internal fun parseTitle(
        raw: String,
        artist: String = "",
    ): TitleParts {
        val versions = sortedSetOf<String>()
        val context = mutableSetOf<String>()
        var text = normalize(raw)
        text = text.replace(PT_BR_FEATURING, " ")

        repeat(3) {
            if (!BRACKETED.containsMatchIn(text)) return@repeat
            text =
                BRACKETED.replace(text) { match ->
                    classify(match.groupValues[1], versions, context)
                    " "
                }
        }
        text.indexOfFirst { it == '(' || it == '[' }.takeIf { it >= 0 }?.let { open ->
            classify(text.substring(open), versions, context)
            text = text.substring(0, open)
        }

        repeat(2) {
            val dash = DASH.find(text) ?: return@repeat
            val head = text.substring(0, dash.range.first)
            val tail = text.substring(dash.range.last + 1)
            text =
                if (isArtistName(head, artist)) {
                    classify(head, versions, context)
                    tail
                } else if (!hasFilingLatin(head) && hasFilingLatin(tail) && !isArtistName(tail, artist)) {
                    classify(head, versions, context)
                    tail
                } else {
                    classify(tail, versions, context)
                    head
                }
        }

        text = text.replace(FEATURING, " ")

        var words =
            text
                .split(WORD_SPLIT)
                .map { word -> word.filter { it.isLetterOrDigit() } }
                .filter { it.isNotEmpty() && it !in JOINING_WORDS }
        while (words.size > 1) {
            val last = foldLatin(words.last())
            if (last in TRAILING_NOISE) {
                words = words.dropLast(1)
            } else if (last in TRAILING_TAKES) {
                versions += last
                words = words.dropLast(1)
            } else {
                break
            }
        }

        val core =
            if (text.any { containsCJKChar(it) }) {
                text.filter { it.isLetterOrDigit() }
            } else {
                foldLatin(words.joinToString(""))
            }
        return TitleParts(words = words, core = core, versions = versions, context = context)
    }

    private fun classify(
        segment: String,
        versions: MutableSet<String>,
        context: MutableSet<String>,
    ) {
        val words =
            segment
                .split(WORD_SPLIT)
                .map { word -> word.filter { it.isLetterOrDigit() } }
                .filter { it.isNotEmpty() }
        if (words.isEmpty()) return
        val folded = words.map { foldLatin(it) }
        if (folded.joinToString("") in NEUTRAL_SEGMENTS) return
        val marks = folded.filter { it in VERSION_WORDS }
        if (marks.isNotEmpty()) {
            versions += marks
            return
        }
        context += folded.filter { it.length > 2 && it !in NOISE_WORDS }
    }

    private fun isArtistName(
        text: String,
        artist: String,
    ): Boolean {
        if (artist.isBlank()) return false
        val words = text.split(WORD_SPLIT).map { it.filter { c -> c.isLetterOrDigit() } }.filter { it.isNotEmpty() }
        if (words.isEmpty()) return false
        val credited =
            normalize(artist)
                .split(WORD_SPLIT)
                .map { it.filter { c -> c.isLetterOrDigit() } }
                .filter { it.isNotEmpty() }
                .toSet()
        return words.all { it in credited }
    }

    private fun hasFilingLatin(text: String): Boolean =
        text
            .split(WORD_SPLIT)
            .map { it.filter { c -> c.isLetterOrDigit() } }
            .filter { it.isNotEmpty() }
            .any {
                val folded = foldLatin(it)
                folded.any { c -> c in 'a'..'z' } &&
                    folded !in VERSION_WORDS &&
                    it !in TRAILING_NOISE &&
                    it !in JOINING_WORDS
            }

    internal fun artistNames(value: String): Set<List<String>> =
        foldLatin(normalize(value))
            .split(ARTIST_SEPARATORS)
            .map { name ->
                name
                    .split(WORD_SPLIT)
                    .map { word -> word.filter { it.isLetterOrDigit() } }
                    .filter { it.length > 1 }
            }.filter { it.isNotEmpty() }
            .toSet()

    private fun sameArtist(
        a: List<String>,
        b: List<String>,
    ) = runOf(a, b) || runOf(b, a)

    private fun runOf(
        outer: List<String>,
        inner: List<String>,
    ): Boolean {
        if (inner.isEmpty() || inner.size > outer.size) return false
        return (0..outer.size - inner.size).any { at -> outer.subList(at, at + inner.size) == inner }
    }

    private fun albumKey(value: String?): String? {
        var text = normalize(value.orEmpty()).trim()
        if (text.isEmpty()) return null
        repeat(3) { text = BRACKETED.replace(text, " ") }
        val words =
            text
                .split(WORD_SPLIT)
                .map { it.filter { c -> c.isLetterOrDigit() } }
                .filter { it.isNotEmpty() && foldLatin(it) !in ALBUM_NOISE_WORDS }
        return words.joinToString("").let { foldLatin(it) }.takeIf { it.isNotEmpty() }
    }

    /**
     * Lowercase, `&` expanded, full-width ASCII folded, CJK brackets folded
     * to ASCII parens. Accents survive here (queries keep them); comparisons
     * fold through [foldLatin]. No NFKC — commonMain has no Normalizer.
     */
    internal fun normalize(text: String): String =
        buildString(text.length) {
            for (c in text.lowercase()) {
                when {
                    c == '&' -> append(" and ")
                    c.code in 0xFF01..0xFF5E -> append((c.code - 0xFEE0).toChar())
                    // No contains(Char) for String in commonMain — membership via any {}.
                    CJK_OPEN.any { it == c } -> append('(')
                    CJK_CLOSE.any { it == c } -> append(')')
                    else -> append(c)
                }
            }
        }

    /**
     * Latin letters without accents, for comparing only. Latin scripts only:
     * other scripts carry meaning in combining marks that must not be dropped.
     */
    internal fun foldLatin(text: String): String =
        buildString(text.length) {
            for (c in text) {
                when {
                    c.code in 0x0300..0x036F -> Unit
                    c == 'ı' -> append('i')
                    c == 'æ' -> append("ae")
                    c == 'œ' -> append("oe")
                    c == 'ß' -> append("ss")
                    c == 'þ' -> append("th")
                    c in 'à'..'å' || c in 'ā'..'ą' -> append('a')
                    c == 'ç' || c in 'ć'..'č' -> append('c')
                    c == 'ď' || c == 'đ' -> append('d')
                    c in 'è'..'ë' || c in 'ē'..'ě' -> append('e')
                    c in 'ĝ'..'ģ' -> append('g')
                    c in 'ĥ'..'ħ' -> append('h')
                    c in 'ì'..'ï' || c in 'ĩ'..'į' -> append('i')
                    c == 'ĵ' -> append('j')
                    c == 'ķ' -> append('k')
                    c in 'ĺ'..'ł' -> append('l')
                    c in 'ñ'..'ŋ' -> append('n')
                    c in 'ò'..'ö' || c == 'ø' || c in 'ō'..'ő' -> append('o')
                    c in 'ŕ'..'ř' -> append('r')
                    c in 'ś'..'š' -> append('s')
                    c in 'ţ'..'ŧ' -> append('t')
                    c in 'ù'..'ü' || c in 'ũ'..'ų' -> append('u')
                    c in 'ý'..'ÿ' -> append('y')
                    c in 'ź'..'ž' -> append('z')
                    else -> append(c)
                }
            }
        }

    private fun containsCJKChar(c: Char): Boolean =
        c.code in 0x3040..0x30FF ||
            c.code in 0x3400..0x4DBF ||
            c.code in 0x4E00..0x9FFF ||
            c.code in 0xAC00..0xD7A3 ||
            c.code in 0xF900..0xFAFF ||
            c.code in 0xFF66..0xFF9D

    private val BRACKETED = Regex("""[(\[]([^()\[\]]*)[)\]]""")
    private val DASH = Regex("""\s+[-–—|]+\s+""")
    private val WORD_SPLIT = Regex("""[\s.·~〜]+""")
    private val FEATURING = Regex("""\b(feat|ft|featuring|with)\b.*""")
    private val PT_BR_FEATURING = Regex("""\bpart\.\s*""")
    private val CJK_OPEN = "「『【〈《〔［｛"
    private val CJK_CLOSE = "」』】〉》〕］｝"
    private val ARTIST_SEPARATORS =
        Regex("""\s*(?:[,&/;·|、，×]|\band\b|\bx\b|\bvs\.?\b|\bfeat\.?\b|\bft\.?\b|\bfeaturing\b|\bwith\b)\s*""")

    private val VERSION_WORDS =
        setOf(
            "remix",
            "remixes",
            "rmx",
            "refix",
            "flip",
            "bootleg",
            "mashup",
            "medley",
            "live",
            "concert",
            "unplugged",
            "acoustic",
            "instrumental",
            "karaoke",
            "vocals",
            "vocal",
            "acapella",
            "acappella",
            "backing",
            "stems",
            "stem",
            "cover",
            "demo",
            "reprise",
            "remake",
            "rework",
            "extended",
            "edit",
            "version",
            "mix",
            "dub",
            "vip",
            "session",
            "sessions",
            "sped",
            "slowed",
            "reverb",
            "nightcore",
            "lofi",
            "orchestral",
            "symphonic",
            "part",
            "pt",
            "chapter",
            "カバー",
            "カラオケ",
            "リミックス",
            "ライブ",
            "アコースティック",
            "インスト",
            "バージョン",
            "歌ってみた",
            "踊ってみた",
            "弾いてみた",
            "翻唱",
            "现场",
            "混音",
            "커버",
            "라이브",
            "리믹스",
        )

    private val TRAILING_TAKES =
        setOf("instrumental", "karaoke", "acapella", "acappella", "remix", "rmx", "nightcore")

    private val NEUTRAL_SEGMENTS =
        setOf(
            "albumversion",
            "originalversion",
            "originalmix",
            "singleversion",
            "radioversion",
            "radioedit",
            "stereoversion",
            "monoversion",
            "studioversion",
            "fullversion",
            "standardversion",
            "explicitversion",
            "deluxeversion",
            "originaltrack",
        )

    private val YOUTUBE_TYPE_LABELS =
        setOf("musica", "video", "song", "album", "artista", "artist")

    private val NOISE_WORDS =
        setOf(
            "official",
            "video",
            "audio",
            "lyrics",
            "lyric",
            "lyrical",
            "visualizer",
            "song",
            "songs",
            "full",
            "music",
            "the",
            "and",
            "from",
            "feat",
            "ft",
            "featuring",
            "with",
            "new",
            "latest",
            "free",
            "download",
            "remaster",
            "remastered",
            "explicit",
            "clean",
            "bonus",
            "track",
            "deluxe",
            "original",
            "album",
            "single",
            "hd",
            "hq",
            "4k",
            "mp3",
        )

    private val ALBUM_NOISE_WORDS =
        setOf(
            "album",
            "deluxe",
            "edition",
            "expanded",
            "remaster",
            "remastered",
            "version",
            "explicit",
            "clean",
            "bonus",
            "anniversary",
        )

    private val TRAILING_NOISE =
        setOf(
            "song",
            "songs",
            "video",
            "audio",
            "lyrics",
            "lyric",
            "lyrical",
            "official",
            "full",
            "hd",
            "hq",
            "4k",
            "mp3",
            "ost",
            "soundtrack",
        )

    private val JOINING_WORDS = setOf("and")
}