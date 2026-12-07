package com.streamify.brain.pillar1

import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.DomainComprehensionState
import com.streamify.brain.api.LinguisticDomain
import com.streamify.brain.api.LyricsInteractionFact
import com.streamify.brain.api.LyricsSemanticClass
import com.streamify.brain.api.LyricsAvailabilityStatus
import com.streamify.brain.api.ScriptFamily
import com.streamify.brain.api.SkipSemanticClass
import com.streamify.brain.api.TrackLinguisticDescriptor
import com.streamify.brain.api.TrackSurfaceFacts
import com.streamify.brain.api.UserLinguisticProfile
import com.streamify.brain.api.VocalMode
import kotlinx.serialization.Serializable
import kotlin.math.exp

/**
 * Pure-KMP Unicode script detector scanning at most 256 non-whitespace code points in O(n) with
 * zero heap allocations beyond small primitive counters.
 */
object ScriptDetector {
    private const val MAX_CODE_POINTS = 256

    fun detect(text: CharSequence?): ScriptFamily {
        if (text.isNullOrEmpty()) return ScriptFamily.UNKNOWN
        val counts = IntArray(ScriptFamily.entries.size)
        var total = 0
        var i = 0
        while (i < text.length && total < MAX_CODE_POINTS) {
            val ch = text[i]
            if (ch.isWhitespace() || ch.isDigit() || !ch.isLetter()) {
                i++
                continue
            }
            val family = classifyCodePoint(ch.code)
            if (family != ScriptFamily.UNKNOWN) {
                counts[family.ordinal]++
                total++
            }
            i++
        }
        if (total == 0) return ScriptFamily.UNKNOWN
        var bestIdx = -1
        var bestCount = 0
        var secondCount = 0
        for (idx in counts.indices) {
            val c = counts[idx]
            if (c > bestCount) {
                secondCount = bestCount
                bestCount = c
                bestIdx = idx
            } else if (c > secondCount) {
                secondCount = c
            }
        }
        if (bestIdx < 0 || bestCount == 0) return ScriptFamily.UNKNOWN
        if (secondCount > 0 && bestCount.toFloat() / total.toFloat() < 0.60f) {
            return ScriptFamily.MIXED
        }
        return ScriptFamily.entries[bestIdx]
    }

    private fun classifyCodePoint(code: Int): ScriptFamily = when (code) {
        in 0x0041..0x024F, in 0x1E00..0x1EFF -> ScriptFamily.LATIN
        in 0x0900..0x097F -> ScriptFamily.DEVANAGARI
        in 0x0B80..0x0BFF -> ScriptFamily.TAMIL
        in 0x0C00..0x0C7F -> ScriptFamily.TELUGU
        in 0x0C80..0x0CFF -> ScriptFamily.KANNADA
        in 0x0D00..0x0D7F -> ScriptFamily.MALAYALAM
        in 0x0980..0x09FF -> ScriptFamily.BENGALI
        in 0x0A00..0x0A7F -> ScriptFamily.GURMUKHI
        in 0x0A80..0x0AFF -> ScriptFamily.GUJARATI
        in 0x0600..0x06FF, in 0x0750..0x077F -> ScriptFamily.ARABIC_PERSIAN
        in 0xAC00..0xD7AF, in 0x1100..0x11FF -> ScriptFamily.HANGUL
        in 0x3040..0x30FF -> ScriptFamily.KANA_KANJI
        in 0x4E00..0x9FFF -> ScriptFamily.HAN
        in 0x0400..0x04FF -> ScriptFamily.CYRILLIC
        in 0x0E00..0x0E7F -> ScriptFamily.THAI
        in 0x0370..0x03FF -> ScriptFamily.GREEK
        else -> ScriptFamily.UNKNOWN
    }
}

@Serializable
data class ArtistLanguageEntry(
    val domain: LinguisticDomain,
    val observations: Int = 1,
    val lastSeenSeq: Long = 0L,
)

@Serializable
data class ArtistLanguageTable(
    val entries: Map<String, ArtistLanguageEntry> = emptyMap(),
) {
    fun lookup(artistId: String): ArtistLanguageEntry? = entries[artistId]

    fun record(
        artistId: String,
        domain: LinguisticDomain,
        seq: Long,
        maxSize: Int = MAX_ENTRIES,
    ): ArtistLanguageTable {
        if (artistId.isBlank() || domain == LinguisticDomain.UNKNOWN || domain == LinguisticDomain.INSTRUMENTAL) {
            return this
        }
        val next = LinkedHashMap<String, ArtistLanguageEntry>(entries.size + 1)
        next.putAll(entries)
        val existing = next.remove(artistId)
        val updated = if (existing != null && existing.domain == domain) {
            existing.copy(observations = existing.observations + 1, lastSeenSeq = seq)
        } else if (existing != null && existing.observations >= 2) {
            existing.copy(lastSeenSeq = seq)
        } else {
            ArtistLanguageEntry(domain = domain, observations = 1, lastSeenSeq = seq)
        }
        next[artistId] = updated
        while (next.size > maxSize) {
            val oldest = next.keys.firstOrNull() ?: break
            next.remove(oldest)
        }
        return ArtistLanguageTable(next)
    }

    companion object {
        const val MAX_ENTRIES = 2_048
    }
}

/**
 * 4-tier zero-NLP linguistic & vocal-load resolver (< 0.1 ms in pure `commonMain`).
 */
object LinguisticDomainResolver {
    private val INSTRUMENTAL_STEMS = hashSetOf(
        "instrumental", "lofi", "lo-fi", "piano", "concerto", "sonata", "nocturne",
        "symphony", "ambient", "soundscape", "white noise", "brown noise", "pink noise",
        "rain", "bgm", "score", "ost", "karaoke", "beats", "type beat",
        "acoustic guitar", "meditation", "study", "binaural", "interlude",
    )

    private val VOCAL_NEGATIONS = hashSetOf(
        "vocal", "remix", "lyrics", "feat", "ft.", "ft ", "sung", "version",
    )

    private val ISO_TO_DOMAIN = mapOf(
        "en" to LinguisticDomain.EN,
        "hi" to LinguisticDomain.HI,
        "ta" to LinguisticDomain.TA,
        "te" to LinguisticDomain.TE,
        "kn" to LinguisticDomain.KN,
        "ml" to LinguisticDomain.ML,
        "bn" to LinguisticDomain.BN,
        "pa" to LinguisticDomain.PA,
        "gu" to LinguisticDomain.GU,
        "mr" to LinguisticDomain.MR,
        "ur" to LinguisticDomain.UR,
        "es" to LinguisticDomain.ES,
        "fr" to LinguisticDomain.FR,
        "de" to LinguisticDomain.DE,
        "pt" to LinguisticDomain.PT,
        "it" to LinguisticDomain.IT,
        "ru" to LinguisticDomain.RU,
        "ar" to LinguisticDomain.AR,
        "ja" to LinguisticDomain.JA,
        "ko" to LinguisticDomain.KO,
        "zh" to LinguisticDomain.ZH,
        "th" to LinguisticDomain.TH,
        "tr" to LinguisticDomain.TR,
    )

    private val SCRIPT_TO_DOMAIN = mapOf(
        ScriptFamily.TAMIL to LinguisticDomain.TA,
        ScriptFamily.TELUGU to LinguisticDomain.TE,
        ScriptFamily.KANNADA to LinguisticDomain.KN,
        ScriptFamily.MALAYALAM to LinguisticDomain.ML,
        ScriptFamily.GURMUKHI to LinguisticDomain.PA,
        ScriptFamily.GUJARATI to LinguisticDomain.GU,
        ScriptFamily.BENGALI to LinguisticDomain.BN,
        ScriptFamily.HANGUL to LinguisticDomain.KO,
        ScriptFamily.KANA_KANJI to LinguisticDomain.JA,
        ScriptFamily.HAN to LinguisticDomain.ZH,
        ScriptFamily.THAI to LinguisticDomain.TH,
        ScriptFamily.ARABIC_PERSIAN to LinguisticDomain.AR,
        ScriptFamily.CYRILLIC to LinguisticDomain.RU,
        ScriptFamily.DEVANAGARI to LinguisticDomain.HI,
    )

    private val ROMANIZED_MARKERS: List<Pair<String, LinguisticDomain>> = listOf(
        "bhajan" to LinguisticDomain.HI,
        "ghazal" to LinguisticDomain.HI,
        "qawwali" to LinguisticDomain.UR,
        "sufi" to LinguisticDomain.HI,
        "bollywood" to LinguisticDomain.HI,
        "punjabi" to LinguisticDomain.PA,
        "tollywood" to LinguisticDomain.TE,
        "kollywood" to LinguisticDomain.TA,
        "sandalwood" to LinguisticDomain.KN,
        "anime" to LinguisticDomain.JA,
        "k-pop" to LinguisticDomain.KO,
        "kpop" to LinguisticDomain.KO,
        "reggaeton" to LinguisticDomain.ES,
        "chanson" to LinguisticDomain.FR,
        "tum hi" to LinguisticDomain.HI,
        "tera" to LinguisticDomain.HI,
        "mera" to LinguisticDomain.HI,
        "dil " to LinguisticDomain.HI,
        "ishq" to LinguisticDomain.HI,
        "pyaar" to LinguisticDomain.HI,
        "yaar" to LinguisticDomain.HI,
        "naino" to LinguisticDomain.HI,
        "kaadhal" to LinguisticDomain.TA,
        "pranayam" to LinguisticDomain.ML,
    )

    fun resolve(
        surfaceFacts: TrackSurfaceFacts?,
        artistIds: List<ArtistId>,
        artistTable: ArtistLanguageTable,
        sessionRecentDomains: List<LinguisticDomain>,
        userProfile: UserLinguisticProfile,
    ): TrackLinguisticDescriptor {
        val instrumentalProb = computeInstrumentalProbability(surfaceFacts)
        val vocalMode = when {
            instrumentalProb >= 0.72f -> VocalMode.INSTRUMENTAL
            instrumentalProb >= 0.38f -> VocalMode.SPARSE_VOCAL
            else -> VocalMode.FULL_VOCAL
        }
        if (vocalMode == VocalMode.INSTRUMENTAL) {
            return TrackLinguisticDescriptor(
                domain = LinguisticDomain.INSTRUMENTAL,
                domainConfidence = instrumentalProb,
                vocalMode = VocalMode.INSTRUMENTAL,
                instrumentalProbability = instrumentalProb,
                estimatedVerbalLoad = (1f - instrumentalProb) * 0.15f,
            )
        }

        val (domain, confidence) = resolveDomain(
            surfaceFacts = surfaceFacts,
            artistIds = artistIds,
            artistTable = artistTable,
            sessionRecentDomains = sessionRecentDomains,
        )
        val comprehension = userProfile.comprehensionOf(domain)
        val verbalLoad = ((1f - instrumentalProb) * (0.15f + 0.85f * comprehension)).coerceIn(0f, 1f)
        return TrackLinguisticDescriptor(
            domain = domain,
            domainConfidence = confidence,
            vocalMode = vocalMode,
            instrumentalProbability = instrumentalProb,
            estimatedVerbalLoad = verbalLoad,
        )
    }

    private fun computeInstrumentalProbability(surfaceFacts: TrackSurfaceFacts?): Float {
        var logOdds = -1.6f
        if (surfaceFacts != null) {
            when (surfaceFacts.lyricsStatus) {
                LyricsAvailabilityStatus.INSTRUMENTAL_TAGGED -> logOdds += 4.5f
                LyricsAvailabilityStatus.NO_LYRICS_FOUND -> logOdds += 1.1f
                LyricsAvailabilityStatus.SYNCED_PRESENT -> {
                    val density = surfaceFacts.lyricLineDensityPerMin
                    if (density != null) {
                        if (density < 3.0f) logOdds += 1.8f
                        else if (density >= 8.0f) logOdds -= 3.0f
                    }
                }
                else -> Unit
            }
            val combined = buildString {
                surfaceFacts.titleNormalized?.let { append(it.lowercase()).append(' ') }
                surfaceFacts.albumNormalized?.let { append(it.lowercase()).append(' ') }
                surfaceFacts.playlistTitleHint?.let { append(it.lowercase()) }
            }
            if (combined.isNotEmpty()) {
                val tokens = combined.split(Regex("[^a-z0-9\\-]+")).filter { it.isNotEmpty() }.toSet()
                val hasInstrumentalStem = INSTRUMENTAL_STEMS.any { stem ->
                    if (' ' in stem) containsWordPhrase(combined, stem) else stem in tokens
                }
                val hasNegation = VOCAL_NEGATIONS.any { stem ->
                    val clean = stem.trim()
                    if (' ' in clean) containsWordPhrase(combined, clean) else clean in tokens
                }
                if (hasInstrumentalStem && !hasNegation) {
                    logOdds += 2.6f
                }
            }
        }
        return (1.0f / (1.0f + exp(-logOdds))).coerceIn(0f, 1f)
    }

    private fun containsWordPhrase(haystack: String, phrase: String): Boolean {
        val idx = haystack.indexOf(phrase)
        if (idx < 0) return false
        val beforeOk = idx == 0 || !haystack[idx - 1].isLetterOrDigit()
        val end = idx + phrase.length
        val afterOk = end >= haystack.length || !haystack[end].isLetterOrDigit()
        return beforeOk && afterOk
    }

    private fun resolveDomain(
        surfaceFacts: TrackSurfaceFacts?,
        artistIds: List<ArtistId>,
        artistTable: ArtistLanguageTable,
        sessionRecentDomains: List<LinguisticDomain>,
    ): Pair<LinguisticDomain, Float> {
        // Tier 1: Explicit ISO metadata
        val iso = surfaceFacts?.catalogLanguageIso?.trim()?.lowercase()
        if (!iso.isNullOrEmpty()) {
            ISO_TO_DOMAIN[iso]?.let { return it to 0.95f }
        }

        // Tier 2: Non-Latin Unicode script
        val lyricsScript = surfaceFacts?.lyricsDominantScript ?: ScriptFamily.UNKNOWN
        val titleScript = ScriptDetector.detect(
            listOfNotNull(surfaceFacts?.titleNormalized, surfaceFacts?.artistNormalized).joinToString(" "),
        )
        val chosenScript = if (lyricsScript != ScriptFamily.UNKNOWN && lyricsScript != ScriptFamily.LATIN) {
            lyricsScript
        } else {
            titleScript
        }
        if (chosenScript == ScriptFamily.DEVANAGARI) {
            val mrArtist = artistIds.any { artistTable.lookup(it.value)?.domain == LinguisticDomain.MR }
            return (if (mrArtist) LinguisticDomain.MR else LinguisticDomain.HI) to 0.92f
        }
        SCRIPT_TO_DOMAIN[chosenScript]?.let { return it to 0.92f }

        // Tier 3a: ArtistLanguageTable prior
        for (aid in artistIds) {
            val entry = artistTable.lookup(aid.value)
            if (entry != null && entry.observations >= 2) {
                return entry.domain to 0.78f
            }
        }

        // Tier 3b: Romanized transliteration markers
        val text = listOfNotNull(
            surfaceFacts?.titleNormalized,
            surfaceFacts?.artistNormalized,
            surfaceFacts?.playlistTitleHint,
        ).joinToString(" ").lowercase()
        if (text.isNotEmpty()) {
            for ((marker, dom) in ROMANIZED_MARKERS) {
                if (text.contains(marker)) {
                    return dom to 0.65f
                }
            }
        }

        // Tier 4: Session coherence soft prior (>= 3 recent non-instrumental tracks share domain)
        if (sessionRecentDomains.size >= 3) {
            val counts = HashMap<LinguisticDomain, Int>()
            for (d in sessionRecentDomains.takeLast(5)) {
                if (d != LinguisticDomain.INSTRUMENTAL && d != LinguisticDomain.UNKNOWN) {
                    counts[d] = (counts[d] ?: 0) + 1
                }
            }
            val dominant = counts.maxByOrNull { it.value }
            if (dominant != null && dominant.value >= 3) {
                return dominant.key to 0.40f
            }
        }

        return if (chosenScript == ScriptFamily.LATIN) {
            LinguisticDomain.EN to 0.35f
        } else {
            LinguisticDomain.UNKNOWN to 0.0f
        }
    }

    fun seedFromLocales(
        profile: UserLinguisticProfile,
        localesIso: List<String>,
    ): UserLinguisticProfile {
        if (localesIso.isEmpty()) return profile
        val next = LinkedHashMap<LinguisticDomain, DomainComprehensionState>(profile.domains)
        for (iso in localesIso) {
            val dom = ISO_TO_DOMAIN[iso.trim().lowercase().substringBefore('-')] ?: continue
            val existing = next[dom]
            if (existing == null) {
                next[dom] = DomainComprehensionState(comprehensionScore = 0.85f)
            } else if (existing.comprehensionScore < 0.85f) {
                next[dom] = existing.copy(comprehensionScore = 0.85f)
            }
        }
        return trimProfile(UserLinguisticProfile(next))
    }

    fun updateProfile(
        profile: UserLinguisticProfile,
        domain: LinguisticDomain,
        lyricsClass: LyricsSemanticClass,
        skipClass: SkipSemanticClass?,
        isFocusCompleted: Boolean,
        localHourOfDay: Int,
    ): UserLinguisticProfile {
        if (domain == LinguisticDomain.INSTRUMENTAL || domain == LinguisticDomain.UNKNOWN) {
            return profile
        }
        val next = LinkedHashMap<LinguisticDomain, DomainComprehensionState>(profile.domains)
        val cur = next[domain] ?: DomainComprehensionState(comprehensionScore = 0.15f)
        var comp = cur.comprehensionScore
        if (lyricsClass == LyricsSemanticClass.DEEP_RESONANCE) {
            comp = (comp + 0.06f).coerceAtMost(0.98f)
        } else if (skipClass == SkipSemanticClass.VOCAL_ENTRY_SHIELD) {
            comp = (comp + 0.08f).coerceAtMost(0.98f)
        } else if (lyricsClass == LyricsSemanticClass.LANGUAGE_LEARNING) {
            comp = (comp + 0.02f).coerceAtMost(0.85f)
        } else if (isFocusCompleted && comp > 0.25f) {
            comp = (comp - 0.03f).coerceAtLeast(0.25f)
        }

        val isEvening = localHourOfDay in 18..23 || localHourOfDay in 0..4
        val alpha = 0.10f
        val newEveningShare = cur.eveningHeritageShare * (1f - alpha) + (if (isEvening) 1f else 0f) * alpha
        val newFocusRate = if (isFocusCompleted) {
            cur.focusCompletionRate * 0.9f + 0.1f
        } else {
            cur.focusCompletionRate
        }
        next[domain] = DomainComprehensionState(
            comprehensionScore = comp,
            focusCompletionRate = newFocusRate,
            eveningHeritageShare = newEveningShare,
            observedPlays = cur.observedPlays + 1,
        )
        return trimProfile(UserLinguisticProfile(next))
    }

    private fun trimProfile(profile: UserLinguisticProfile): UserLinguisticProfile {
        if (profile.domains.size <= 16) return profile
        val trimmed = profile.domains.entries
            .sortedByDescending { it.value.observedPlays }
            .take(16)
            .associate { it.key to it.value }
        return UserLinguisticProfile(trimmed)
    }
}
