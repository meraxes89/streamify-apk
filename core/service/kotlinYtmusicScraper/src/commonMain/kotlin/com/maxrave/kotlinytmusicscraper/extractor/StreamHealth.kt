package com.maxrave.kotlinytmusicscraper.extractor

import com.maxrave.common.ITAG

enum class StreamHealthResult {
    HEALTHY,
    REJECTED_BY_CDN,
    NETWORK_ERROR,
}

/** How many candidate URLs a tier health check may probe (#562). */
internal const val MAX_HEALTH_PROBES = 3

/**
 * The URLs worth HEAD-probing, in list order (#562): itags the player will
 * actually use ([ITAG.AUDIO] / [ITAG.VIDEO]), de-duplicated by URL, capped at
 * [MAX_HEALTH_PROBES]. Deterministic — the same stream list always probes the
 * same candidates, so a tier verdict never depends on a coin flip.
 */
internal fun List<Pair<Int, String>>.healthProbeCandidates(): List<String> {
    val required = ITAG.AUDIO + ITAG.VIDEO
    return filter { it.first in required }.map { it.second }.distinct().take(MAX_HEALTH_PROBES)
}

/**
 * Folds probe outcomes into one tier verdict (#562). [codes] are HTTP status
 * codes, with 0 for "no response" (exception/timeout). Any 2xx is healthy —
 * a single stale URL among healthy ones can never reject the tier. The tier
 * is rejected only when every probed URL answered 401/403; any other outcome
 * (mixed rejection + network failure, all failures, no candidates) stays a
 * network error, so a transient failure never triggers the cipher-solver
 * invalidation that [StreamHealthResult.REJECTED_BY_CDN] causes.
 */
internal fun streamHealthVerdict(codes: List<Int>): StreamHealthResult =
    when {
        codes.any { it in 200..299 } -> StreamHealthResult.HEALTHY
        codes.isNotEmpty() && codes.all { it == 401 || it == 403 } -> StreamHealthResult.REJECTED_BY_CDN
        else -> StreamHealthResult.NETWORK_ERROR
    }