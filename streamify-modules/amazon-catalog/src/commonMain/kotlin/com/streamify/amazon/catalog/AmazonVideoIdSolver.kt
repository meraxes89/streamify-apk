package com.streamify.amazon.catalog

import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlin.time.Clock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.math.abs
import kotlin.math.exp

enum class YtmVideoType { ATV, OMV, UGC, UNKNOWN }

enum class ResolutionPass { ISRC_ATV, ALBUM_BATCH, ATV_PRIMARY, ATV_ALBUM, BROAD }

data class YtmCandidate(
    val videoId: String,
    val title: String,
    val artist: String = "",
    val durationMs: Long? = null,
    val videoType: YtmVideoType = YtmVideoType.UNKNOWN,
    val isPlayable: Boolean = true,
    val isExplicit: Boolean? = null,
    val source: String = "shelf"
)

data class AsinVideoIdMatch(
    val asin: String,
    val videoId: String,
    val videoType: YtmVideoType,
    val confidence: Double,
    val title: String,
    val artist: String,
    val durationMs: Long?,
    val durationDeltaMs: Long?,
    val isExplicit: Boolean?,
    val passUsed: ResolutionPass,
    val fromCache: Boolean = false
)

sealed interface ResolveOutcome {
    data class Matched(val match: AsinVideoIdMatch) : ResolveOutcome
    data class NotFound(val bestScore: Double, val reason: String) : ResolveOutcome
    data class TransientError(val httpStatus: Int?, val retryAfterMs: Long?) : ResolveOutcome
}

class YtmSearchException(
    val httpStatus: Int?,
    val retryAfterMs: Long? = null,
    override val message: String = "YTM search failed (HTTP $httpStatus)"
) : RuntimeException(message)

interface YtmTrackSearchPort {
    suspend fun searchSongsAtv(query: String, limit: Int = 5): List<YtmCandidate>
    suspend fun searchBroad(query: String, limit: Int = 8): List<YtmCandidate>
    suspend fun fetchAlbumTracks(albumQuery: String, artist: String): List<YtmCandidate>
}

interface AmazonVideoIdSolver {
    suspend fun resolve(track: AmazonTrack, regionCode: String = "US"): ResolveOutcome
    fun resolveBatch(tracks: List<AmazonTrack>, regionCode: String = "US"): Flow<Pair<String, ResolveOutcome>>
}

/**
 * Hardened ASIN -> YouTube `videoId` solver implementing:
 * - Decoupled SupervisorJob single-flight coalescing
 * - Region-keyed LRU hit cache + negative cache for NotFound only
 * - Pass 0 ISRC direct probe + Album-Cluster batch shortcut
 * - Per-dimension similarity floors, ambiguity margin check, suffix-only qualifiers
 * - Explicit/Clean badge penalty, OMV/UGC demotion, hybrid relative duration guard
 * - Token-bucket / GCRA pacing and consecutive-429/403 circuit breaker
 *
 * Preserved inside `:streamify-amazon-catalog` for future wiring.
 */
class HardenedAmazonVideoIdSolver(
    private val searchPort: YtmTrackSearchPort,
    private val maxCacheEntries: Int = 500,
    private val negativeCacheTtlMs: Long = 5 * 60_000L,
    private val sustainedRatePerSec: Double = 4.0,
    private val burstCapacity: Double = 3.0,
    private val batchConcurrency: Int = 3,
    private val nowMs: () -> Long = { Clock.System.now().toEpochMilliseconds() }
) : AmazonVideoIdSolver {

    private val internalScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val stateMutex = Mutex()
    private val hitCache = LinkedHashMap<String, AsinVideoIdMatch>()
    private val negativeCache = LinkedHashMap<String, Pair<ResolveOutcome.NotFound, Long>>()
    private val inFlight = mutableMapOf<String, CompletableDeferred<ResolveOutcome>>()

    private val limiter = TokenBucketRateLimiter(sustainedRatePerSec, burstCapacity, nowMs)
    private val edgeBreaker = ConsecutiveErrorBreaker(threshold = 3, cooldownMs = 30_000L, nowMs = nowMs)

    override suspend fun resolve(track: AmazonTrack, regionCode: String): ResolveOutcome {
        val region = regionCode.uppercase().ifBlank { "US" }
        val asinKey = normalizedAsinKey(track)
        val cacheKey = "$region::$asinKey"

        // Pick or create the flight under the lock, but never suspend inside it:
        // the resolution launcher completes the deferred under this same mutex,
        // so awaiting within the critical section would deadlock every caller —
        // first and joiners alike (surfaced by wiring this module into CI, #625).
        val flight: CompletableDeferred<ResolveOutcome> =
            stateMutex.withLock {
                hitCache[cacheKey]?.let { cached ->
                    return@withLock CompletableDeferred<ResolveOutcome>(ResolveOutcome.Matched(cached.copy(fromCache = true)))
                }
                negativeCache[cacheKey]?.let { (outcome, expiresAt) ->
                    if (nowMs() < expiresAt) {
                        return@withLock CompletableDeferred<ResolveOutcome>(outcome)
                    }
                    negativeCache.remove(cacheKey)
                }
                inFlight[cacheKey]?.let { existing ->
                    return@withLock existing
                }
                val deferred = CompletableDeferred<ResolveOutcome>()
                inFlight[cacheKey] = deferred
                internalScope.launch {
                    val outcome =
                        try {
                            executeSingleResolution(track, asinKey)
                        } catch (e: YtmSearchException) {
                            ResolveOutcome.TransientError(e.httpStatus, e.retryAfterMs)
                        } catch (_: Throwable) {
                            ResolveOutcome.TransientError(null, null)
                        }
                    stateMutex.withLock {
                        inFlight.remove(cacheKey)
                        when (outcome) {
                            is ResolveOutcome.Matched -> {
                                if (hitCache.size >= maxCacheEntries && !hitCache.containsKey(cacheKey)) {
                                    hitCache.keys.firstOrNull()?.let { hitCache.remove(it) }
                                }
                                hitCache[cacheKey] = outcome.match
                                negativeCache.remove(cacheKey)
                            }
                            is ResolveOutcome.NotFound -> {
                                if (negativeCache.size >= maxCacheEntries) {
                                    negativeCache.keys.firstOrNull()?.let { negativeCache.remove(it) }
                                }
                                negativeCache[cacheKey] = outcome to (nowMs() + negativeCacheTtlMs)
                            }
                            is ResolveOutcome.TransientError -> Unit // Never negative-cache transient failures
                        }
                    }
                    deferred.complete(outcome)
                }
                deferred
            }

        return flight.await()
    }

    override fun resolveBatch(
        tracks: List<AmazonTrack>,
        regionCode: String
    ): Flow<Pair<String, ResolveOutcome>> = channelFlow {
        if (tracks.isEmpty()) return@channelFlow
        val region = regionCode.uppercase().ifBlank { "US" }

        // Group tracks by album key to trigger Album-Cluster batch shortcut when >= 4 tracks share an album.
        val groupedByAlbum = tracks.groupBy { track ->
            val albumId = track.album?.id?.trim().orEmpty()
            val albumName = track.album?.name?.trim().orEmpty()
            when {
                albumId.isNotBlank() -> "id:$albumId"
                albumName.isNotBlank() -> "name:${normalizeText(albumName)}"
                else -> ""
            }
        }

        val albumMatchedIds = mutableSetOf<String>()
        for ((groupKey, albumTracks) in groupedByAlbum) {
            if (groupKey.isBlank() || albumTracks.size < 4) continue
            val albumName = albumTracks.firstNotNullOfOrNull { it.album?.name?.takeIf { n -> n.isNotBlank() } } ?: continue
            val primaryArtist = albumTracks.firstNotNullOfOrNull { t ->
                t.artists.firstOrNull()?.name?.takeIf { it.isNotBlank() }
            }.orEmpty()

            val albumCandidates =
                try {
                    throttledCall { searchPort.fetchAlbumTracks(albumName, primaryArtist) }
                } catch (_: Throwable) {
                    emptyList()
                }
            if (albumCandidates.isEmpty()) continue

            for (t in albumTracks) {
                val asinKey = normalizedAsinKey(t)
                val match = scoreCandidates(t, asinKey, albumCandidates, ResolutionPass.ALBUM_BATCH)
                if (match != null) {
                    albumMatchedIds.add(asinKey)
                    val cacheKey = "$region::$asinKey"
                    stateMutex.withLock { hitCache[cacheKey] = match }
                    send(asinKey to ResolveOutcome.Matched(match))
                }
            }
        }

        val remaining = tracks.filter { normalizedAsinKey(it) !in albumMatchedIds }
        val semaphore = Semaphore(batchConcurrency.coerceAtLeast(1))
        val jobs = remaining.map { track ->
            async {
                semaphore.withPermit {
                    val key = normalizedAsinKey(track)
                    val outcome = resolve(track, region)
                    send(key to outcome)
                }
            }
        }
        jobs.forEach { it.await() }
    }

    private suspend fun executeSingleResolution(
        track: AmazonTrack,
        asinKey: String
    ): ResolveOutcome {
        val features = extractFeatures(track)
        if (features.cleanTitle.isBlank()) {
            return ResolveOutcome.NotFound(0.0, "blank-title")
        }

        var bestRejectedScore = 0.0

        // Pass 0: ISRC direct probe (immune to transliteration / soundtrack suffixes)
        val isrc = track.isrc?.trim()?.takeIf { it.isNotBlank() }
        if (isrc != null) {
            val isrcCandidates = throttledCall { searchPort.searchSongsAtv(isrc, limit = 5) }
            val isrcMatch = scoreCandidates(track, asinKey, isrcCandidates, ResolutionPass.ISRC_ATV)
            if (isrcMatch != null) return ResolveOutcome.Matched(isrcMatch)
        }

        // Pass 1: Precision ATV Songs query
        val query1 = listOf(features.cleanTitle, features.primaryArtist).filter { it.isNotBlank() }.joinToString(" ")
        val pass1Candidates = throttledCall { searchPort.searchSongsAtv(query1, limit = 5) }
        val pass1Scored = rankValidCandidates(track, pass1Candidates, ResolutionPass.ATV_PRIMARY)
        val top1 = pass1Scored.firstOrNull()
        val second1 = pass1Scored.getOrNull(1)
        if (top1 != null) {
            bestRejectedScore = maxOf(bestRejectedScore, top1.score)
            val durationWithin6s = top1.durationDeltaMs == null || top1.durationDeltaMs <= 6_000L
            val clearMargin = second1 == null || (top1.score - second1.score) >= AMBIGUITY_MARGIN
            if (top1.score >= 0.78 && durationWithin6s && clearMargin) {
                return ResolveOutcome.Matched(top1.toMatch(asinKey, ResolutionPass.ATV_PRIMARY))
            }
        }

        // Pass 2: Album-anchored ATV disambiguation
        val albumHint = track.album?.name?.takeIf { it.isNotBlank() } ?: features.albumHint
        val pass2Top =
            if (!albumHint.isNullOrBlank()) {
                val query2 = listOf(features.cleanTitle, features.primaryArtist, normalizeText(albumHint))
                    .filter { it.isNotBlank() }
                    .joinToString(" ")
                val pass2Candidates = throttledCall { searchPort.searchSongsAtv(query2, limit = 5) }
                rankValidCandidates(track, pass2Candidates, ResolutionPass.ATV_ALBUM).firstOrNull()
            } else {
                null
            }

        val bestAtv = listOfNotNull(top1, pass2Top).maxByOrNull { it.score }
        if (bestAtv != null && bestAtv.score >= acceptanceThreshold(track)) {
            return ResolveOutcome.Matched(bestAtv.toMatch(asinKey, bestAtv.pass))
        }
        if (bestAtv != null) {
            bestRejectedScore = maxOf(bestRejectedScore, bestAtv.score)
        }

        // Pass 3: Broad non-ATV fallback
        val broadCandidates = throttledCall { searchPort.searchBroad(query1, limit = 8) }
        val broadTop = rankValidCandidates(track, broadCandidates, ResolutionPass.BROAD).firstOrNull()
        if (broadTop != null) {
            bestRejectedScore = maxOf(bestRejectedScore, broadTop.score)
            if (broadTop.score >= acceptanceThreshold(track)) {
                return ResolveOutcome.Matched(broadTop.toMatch(asinKey, ResolutionPass.BROAD))
            }
        }

        return ResolveOutcome.NotFound(bestRejectedScore, "below-threshold")
    }

    private suspend fun <T> throttledCall(block: suspend () -> T): T {
        val retryAfter = edgeBreaker.checkCooldownMs()
        if (retryAfter != null) {
            throw YtmSearchException(httpStatus = 429, retryAfterMs = retryAfter, message = "Circuit open for $retryAfter ms")
        }
        limiter.acquire()
        return try {
            val res = block()
            edgeBreaker.onSuccess()
            res
        } catch (e: YtmSearchException) {
            if (e.httpStatus == 429 || e.httpStatus == 403) {
                edgeBreaker.onRateLimitOrForbidden()
            }
            throw e
        }
    }

    internal fun scoreCandidates(
        track: AmazonTrack,
        asinKey: String,
        candidates: List<YtmCandidate>,
        pass: ResolutionPass
    ): AsinVideoIdMatch? {
        val top = rankValidCandidates(track, candidates, pass).firstOrNull() ?: return null
        return if (top.score >= acceptanceThreshold(track)) top.toMatch(asinKey, pass) else null
    }

    internal fun rankValidCandidates(
        track: AmazonTrack,
        candidates: List<YtmCandidate>,
        pass: ResolutionPass
    ): List<ScoredCandidate> {
        val trackFeatures = extractFeatures(track)
        val amazonSec = track.durationSeconds
        val maxAllowedDeltaSec =
            if (amazonSec > 0) (amazonSec * 0.12).coerceIn(10.0, 28.0) else Double.POSITIVE_INFINITY

        return candidates.mapNotNull { cand ->
            if (!cand.isPlayable || !VIDEO_ID_REGEX.matches(cand.videoId)) return@mapNotNull null

            val candFeatures = extractRawFeatures(cand.title, cand.artist)
            if (candFeatures.cleanTitle.isBlank()) return@mapNotNull null

            // Hard spam/UGC filter unless Amazon track explicitly asks for it.
            val candAllLower = "${cand.title} ${cand.artist}".lowercase()
            val trackAllLower = "${track.title} ${trackFeatures.primaryArtist}".lowercase()
            if (SPAM_KEYWORDS.any { kw -> kw in candAllLower && kw !in trackAllLower }) {
                return@mapNotNull null
            }

            // Suffix-only qualifier symmetry (avoids false positives on main title stem).
            if (trackFeatures.qualifiers != candFeatures.qualifiers) {
                return@mapNotNull null
            }

            // Hybrid relative duration guard.
            val deltaMs =
                if (amazonSec > 0 && cand.durationMs != null && cand.durationMs > 0L) {
                    val diff = abs(cand.durationMs - amazonSec * 1000L)
                    if (diff / 1000.0 > maxAllowedDeltaSec) return@mapNotNull null
                    diff
                } else {
                    null
                }

            val titleSim = tokenSimilarity(trackFeatures.cleanTitle, candFeatures.cleanTitle)
            val artistSim =
                if (trackFeatures.primaryArtist.isBlank()) {
                    1.0
                } else {
                    artistSimilarity(trackFeatures.primaryArtist, candFeatures.primaryArtist, cand.artist)
                }

            // Per-dimension hard floors prevent "Stay"/"Intro" score inflation with 0.00 artist match.
            if (titleSim < 0.55 || artistSim < 0.45) return@mapNotNull null

            val durationScore =
                if (deltaMs != null && amazonSec > 0) {
                    val deltaSec = deltaMs / 1000.0
                    exp(-deltaSec / (maxAllowedDeltaSec * 0.45)) * 0.25
                } else {
                    0.125
                }

            val authorityPrior =
                when (cand.videoType) {
                    YtmVideoType.ATV -> 0.10
                    YtmVideoType.UNKNOWN -> if (pass == ResolutionPass.BROAD) 0.03 else 0.08
                    YtmVideoType.OMV -> -0.10
                    YtmVideoType.UGC -> -0.18
                }

            val explicitPenalty =
                if (track.isExplicit == true && cand.isExplicit == false) {
                    -0.18
                } else {
                    0.0
                }

            val score = (titleSim * 0.40) + (artistSim * 0.25) + durationScore + authorityPrior + explicitPenalty
            ScoredCandidate(
                candidate = cand,
                score = score.coerceIn(0.0, 1.0),
                durationDeltaMs = deltaMs,
                pass = pass
            )
        }.sortedByDescending { it.score }
    }

    private fun acceptanceThreshold(track: AmazonTrack): Double =
        if (track.durationSeconds > 0) 0.70 else 0.60

    internal data class ScoredCandidate(
        val candidate: YtmCandidate,
        val score: Double,
        val durationDeltaMs: Long?,
        val pass: ResolutionPass
    ) {
        fun toMatch(asinKey: String, usedPass: ResolutionPass) = AsinVideoIdMatch(
            asin = asinKey,
            videoId = candidate.videoId,
            videoType = candidate.videoType,
            confidence = score,
            title = candidate.title,
            artist = candidate.artist,
            durationMs = candidate.durationMs,
            durationDeltaMs = durationDeltaMs,
            isExplicit = candidate.isExplicit,
            passUsed = usedPass
        )
    }

    private data class TrackFeatures(
        val cleanTitle: String,
        val primaryArtist: String,
        val albumHint: String?,
        val qualifiers: Set<String>
    )

    private fun extractFeatures(track: AmazonTrack): TrackFeatures =
        extractRawFeatures(track.title, track.artists.firstOrNull()?.name.orEmpty())

    private fun extractRawFeatures(rawTitle: String, rawArtist: String): TrackFeatures {
        val suffixTexts = mutableListOf<String>()
        PAREN_OR_BRACKET_REGEX.findAll(rawTitle).forEach { m -> suffixTexts.add(m.groupValues[1]) }
        val hyphenParts = rawTitle.split(HYPHEN_SUFFIX_DELIM)
        if (hyphenParts.size > 1) {
            suffixTexts.addAll(hyphenParts.drop(1))
        }

        val qualifiers = mutableSetOf<String>()
        for (suffix in suffixTexts) {
            val lower = suffix.lowercase()
            for (q in SUFFIX_QUALIFIERS) {
                if (Regex("""\b${Regex.escape(q)}\b""").containsMatchIn(lower)) {
                    qualifiers.add(q)
                }
            }
        }

        var albumHint: String? = null
        OST_SUFFIX_REGEX.find(rawTitle)?.let { m ->
            albumHint = m.groupValues[1].trim().takeIf { it.isNotBlank() }
        }

        var strippedTitle = rawTitle
        strippedTitle = OST_SUFFIX_REGEX.replace(strippedTitle, " ")
        strippedTitle = PAREN_OR_BRACKET_REGEX.replace(strippedTitle, " ")
        if (hyphenParts.size == 2 && SUFFIX_QUALIFIERS.any { hyphenParts[1].lowercase().contains(it) }) {
            strippedTitle = hyphenParts[0]
        }

        val cleanTitle = normalizeText(strippedTitle)
        val primaryArtist = normalizeText(
            ARTIST_NOISE_REGEX.replace(rawArtist, " ")
                .split(ARTIST_SPLIT_REGEX)
                .firstOrNull()
                .orEmpty()
        )
        return TrackFeatures(cleanTitle, primaryArtist, albumHint, qualifiers)
    }

    private fun normalizeText(input: String): String {
        val folded = foldDiacritics(input.lowercase())
        val normalizedConj = CONJUNCTION_REGEX.replace(folded, " ")
        return WHITESPACE_REGEX.replace(NON_ALNUM_SPACE_REGEX.replace(normalizedConj, " "), " ").trim()
    }

    private fun foldDiacritics(input: String): String = buildString(input.length) {
        for (ch in input) {
            append(DIACRITIC_MAP[ch] ?: ch)
        }
    }

    private fun tokenSimilarity(a: String, b: String): Double {
        if (a == b) return 1.0
        val ta = a.split(' ').filter { it.isNotBlank() }.toSet()
        val tb = b.split(' ').filter { it.isNotBlank() }.toSet()
        if (ta.isEmpty() || tb.isEmpty()) return 0.0
        val inter = ta.intersect(tb).size.toDouble()
        val union = ta.union(tb).size.toDouble()
        val jaccard = inter / union
        val containment = inter / minOf(ta.size, tb.size).toDouble()
        return maxOf(jaccard, containment * 0.90)
    }

    private fun artistSimilarity(expectedPrimary: String, candidatePrimary: String, rawCandidateArtist: String): Double {
        if (expectedPrimary == candidatePrimary) return 1.0
        val fullCand = normalizeText(rawCandidateArtist)
        if (fullCand.contains(expectedPrimary) || expectedPrimary.contains(candidatePrimary.ifBlank { "\u0000" })) {
            return 0.85
        }
        return tokenSimilarity(expectedPrimary, fullCand)
    }

    private fun normalizedAsinKey(track: AmazonTrack): String {
        val asin = track.rawAsin.ifBlank { track.id.removePrefix("amzn:track:") }.trim()
        return if (asin.isNotBlank()) asin else "${normalizeText(track.title)}|${normalizeText(track.artists.firstOrNull()?.name.orEmpty())}"
    }

    companion object {
        private const val AMBIGUITY_MARGIN = 0.06
        private val VIDEO_ID_REGEX = Regex("""^[A-Za-z0-9_-]{11}$""")
        private val PAREN_OR_BRACKET_REGEX = Regex("""[\(\[]([^\)\]]+)[\)\]]""")
        private val HYPHEN_SUFFIX_DELIM = Regex("""\s+[–—-]\s+""")
        private val OST_SUFFIX_REGEX =
            Regex("""[\(\[](?:from\s+["']?([^"'\)\]]+)["']?|original\s+motion\s+picture\s+soundtrack)[\)\]]""", RegexOption.IGNORE_CASE)
        private val ARTIST_NOISE_REGEX = Regex("""(\s*-\s*Topic|\s*VEVO|\s*Official|(?:feat\.|ft\.).*)""", RegexOption.IGNORE_CASE)
        private val ARTIST_SPLIT_REGEX = Regex("""\s*(?:,|&|\bx\b|\band\b)\s*""", RegexOption.IGNORE_CASE)
        private val CONJUNCTION_REGEX = Regex("""\b(?:feat\.?|ft\.?|and|with)\b|&""", RegexOption.IGNORE_CASE)
        private val NON_ALNUM_SPACE_REGEX = Regex("""[^\p{L}\p{N}\s]""")
        private val WHITESPACE_REGEX = Regex("""\s+""")
        private val SUFFIX_QUALIFIERS =
            setOf("remix", "live", "acoustic", "instrumental", "karaoke", "cover", "slowed", "sped up", "reverb")
        private val SPAM_KEYWORDS =
            setOf("karaoke", "ringtone", "tribute", "8d audio", "nightcore", "bass boosted")
        private val DIACRITIC_MAP = mapOf(
            'á' to 'a', 'à' to 'a', 'â' to 'a', 'ä' to 'a', 'ã' to 'a', 'å' to 'a', 'ā' to 'a',
            'é' to 'e', 'è' to 'e', 'ê' to 'e', 'ë' to 'e', 'ē' to 'e',
            'í' to 'i', 'ì' to 'i', 'î' to 'i', 'ï' to 'i', 'ī' to 'i',
            'ó' to 'o', 'ò' to 'o', 'ô' to 'o', 'ö' to 'o', 'õ' to 'o', 'ø' to 'o', 'ō' to 'o',
            'ú' to 'u', 'ù' to 'u', 'û' to 'u', 'ü' to 'u', 'ū' to 'u',
            'ñ' to 'n', 'ç' to 'c', 'ý' to 'y', 'ÿ' to 'y', 'ž' to 'z', 'š' to 's'
        )
    }
}

internal class TokenBucketRateLimiter(
    private val ratePerSec: Double,
    private val capacity: Double,
    private val nowMs: () -> Long
) {
    private val mutex = Mutex()
    private var tokens = capacity
    private var lastRefillMs = nowMs()

    suspend fun acquire() {
        while (true) {
            val waitMs = mutex.withLock {
                val now = nowMs()
                val elapsedSec = ((now - lastRefillMs).coerceAtLeast(0L)) / 1000.0
                tokens = (tokens + elapsedSec * ratePerSec).coerceAtMost(capacity)
                lastRefillMs = now
                if (tokens >= 1.0) {
                    tokens -= 1.0
                    0L
                } else {
                    (((1.0 - tokens) / ratePerSec) * 1000.0).toLong().coerceAtLeast(5L)
                }
            }
            if (waitMs == 0L) return
            delay(waitMs)
        }
    }
}

internal class ConsecutiveErrorBreaker(
    private val threshold: Int = 3,
    private val cooldownMs: Long = 30_000L,
    private val nowMs: () -> Long
) {
    private val mutex = Mutex()
    private var consecutiveFailures = 0
    private var openUntilMs = 0L

    suspend fun checkCooldownMs(): Long? = mutex.withLock {
        val remaining = openUntilMs - nowMs()
        if (remaining > 0L) remaining else null
    }

    suspend fun onSuccess() = mutex.withLock {
        consecutiveFailures = 0
        openUntilMs = 0L
    }

    suspend fun onRateLimitOrForbidden() = mutex.withLock {
        consecutiveFailures++
        if (consecutiveFailures >= threshold) {
            openUntilMs = nowMs() + cooldownMs
        }
    }
}

/**
 * Default [YtmTrackSearchPort] backed by YouTube Music InnerTube (`ANDROID_MUSIC`).
 * Kept decoupled behind [YtmTrackSearchPort] so `composeApp` / `core` can inject
 * its own shared InnerTube client version & VisitorData later.
 */
class DefaultYtmTrackSearchPort(
    private val httpClient: HttpClient,
    private val apiKey: String = YouTubeMusicAtvLyricsProvider.DEFAULT_API_KEY,
    private val userAgent: String = YouTubeMusicAtvLyricsProvider.DEFAULT_UA,
    private val json: Json = Json { ignoreUnknownKeys = true }
) : YtmTrackSearchPort {

    override suspend fun searchSongsAtv(query: String, limit: Int): List<YtmCandidate> =
        executeSearch(query, params = YouTubeMusicAtvLyricsProvider.SEARCH_PARAMS_SONGS_ATV, limit = limit)

    override suspend fun searchBroad(query: String, limit: Int): List<YtmCandidate> =
        executeSearch(query, params = null, limit = limit)

    override suspend fun fetchAlbumTracks(albumQuery: String, artist: String): List<YtmCandidate> {
        val query = listOf(albumQuery, artist).filter { it.isNotBlank() }.joinToString(" ")
        return executeSearch(query, params = YouTubeMusicAtvLyricsProvider.SEARCH_PARAMS_SONGS_ATV, limit = 25)
    }

    private suspend fun executeSearch(query: String, params: String?, limit: Int): List<YtmCandidate> {
        val payload = buildJsonObject {
            put("context", buildJsonObject {
                put("client", buildJsonObject {
                    put("clientName", "ANDROID_MUSIC")
                    put("clientVersion", "7.21.50")
                    put("androidSdkVersion", 34)
                    put("hl", "en")
                    put("gl", "US")
                })
            })
            put("query", query)
            if (params != null) put("params", params)
        }
        val response = httpClient.post("https://music.youtube.com/youtubei/v1/search?key=$apiKey&prettyPrint=false") {
            contentType(ContentType.Application.Json)
            header(HttpHeaders.UserAgent, userAgent)
            header("x-youtube-client-name", "21")
            header("x-youtube-client-version", "7.21.50")
            setBody(payload.toString())
        }
        if (response.status.value == 429 || response.status.value == 403) {
            val retryAfter = response.headers["Retry-After"]?.toLongOrNull()?.times(1000L)
            throw YtmSearchException(response.status.value, retryAfter)
        }
        if (!response.status.isSuccess()) return emptyList()

        val root = json.parseToJsonElement(response.bodyAsText()) as? JsonObject ?: return emptyList()
        return parseCandidates(root).take(limit)
    }

    internal fun parseCandidates(root: JsonObject): List<YtmCandidate> {
        val out = mutableListOf<YtmCandidate>()
        val seen = mutableSetOf<String>()
        val helper = YouTubeMusicAtvLyricsProvider(httpClient)
        for (c in helper.collectCandidates(root)) {
            if (seen.add(c.vid)) {
                out.add(
                    YtmCandidate(
                        videoId = c.vid,
                        title = c.titleText.orEmpty(),
                        artist = c.artistText.orEmpty(),
                        durationMs = c.durationMs,
                        videoType = if (c.source == "sweep") YtmVideoType.UNKNOWN else YtmVideoType.ATV,
                        source = c.source
                    )
                )
            }
        }
        return out
    }
}
