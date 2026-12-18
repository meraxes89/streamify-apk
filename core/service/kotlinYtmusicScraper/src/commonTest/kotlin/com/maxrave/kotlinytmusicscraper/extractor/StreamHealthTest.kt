package com.maxrave.kotlinytmusicscraper.extractor

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * #562: tier health must be deterministic in the URL list — one stale URL among
 * healthy ones never rejects the tier, and a rejection (which also evicts the
 * local cipher solver on the local tier) requires every probed URL to answer
 * 401/403. 0 stands in for "no response" (exception/timeout).
 */
class StreamHealthTest {
    @Test
    fun anyHealthyProbeMakesTierHealthy() {
        assertEquals(StreamHealthResult.HEALTHY, streamHealthVerdict(listOf(200)))
        assertEquals(StreamHealthResult.HEALTHY, streamHealthVerdict(listOf(204)))
        // Stale URL first, healthy ones behind it: never a rejection.
        assertEquals(StreamHealthResult.HEALTHY, streamHealthVerdict(listOf(403, 200)))
        assertEquals(StreamHealthResult.HEALTHY, streamHealthVerdict(listOf(403, 403, 200)))
        assertEquals(StreamHealthResult.HEALTHY, streamHealthVerdict(listOf(500, 403, 200)))
    }

    @Test
    fun rejectedOnlyWhenEveryProbeIs401Or403() {
        assertEquals(StreamHealthResult.REJECTED_BY_CDN, streamHealthVerdict(listOf(403)))
        assertEquals(StreamHealthResult.REJECTED_BY_CDN, streamHealthVerdict(listOf(401)))
        assertEquals(StreamHealthResult.REJECTED_BY_CDN, streamHealthVerdict(listOf(403, 401, 403)))
    }

    @Test
    fun everythingElseIsNetworkError() {
        assertEquals(StreamHealthResult.NETWORK_ERROR, streamHealthVerdict(emptyList()))
        assertEquals(StreamHealthResult.NETWORK_ERROR, streamHealthVerdict(listOf(0)))
        assertEquals(StreamHealthResult.NETWORK_ERROR, streamHealthVerdict(listOf(500, 502)))
        assertEquals(StreamHealthResult.NETWORK_ERROR, streamHealthVerdict(listOf(404)))
        // Mixed rejection + network failure must not evict the cipher solver.
        assertEquals(StreamHealthResult.NETWORK_ERROR, streamHealthVerdict(listOf(403, 0, 403)))
        assertEquals(StreamHealthResult.NETWORK_ERROR, streamHealthVerdict(listOf(403, 500)))
    }

    @Test
    fun candidatesAreRequiredItagsDistinctAndCappedInListOrder() {
        val streams =
            listOf(
                999 to "extra-low-quality",
                251 to "audio-opus-a",
                250 to "audio-opus-b",
                251 to "audio-opus-a",
                137 to "video-1080p",
                136 to "video-720p",
                141 to "audio-aac",
            )
        // 999 is not a required itag, the duplicate URL collapses, cap is 3 —
        // and the order (hence the probes, hence the verdict) never varies.
        assertEquals(
            listOf("audio-opus-a", "audio-opus-b", "video-1080p"),
            streams.healthProbeCandidates(),
        )
        assertEquals(streams.healthProbeCandidates(), streams.healthProbeCandidates())
    }

    @Test
    fun candidatesEmptyWhenNoRequiredItags() {
        assertEquals(emptyList(), emptyList<Pair<Int, String>>().healthProbeCandidates())
        assertEquals(emptyList(), listOf(999 to "extra", 248 to "video-248").healthProbeCandidates())
    }
}