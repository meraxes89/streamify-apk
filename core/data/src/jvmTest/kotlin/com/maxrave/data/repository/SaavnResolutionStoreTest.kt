package com.maxrave.data.repository

import com.maxrave.domain.repository.CURRENT_SAAVN_VERDICT_RULE_VERSION
import com.maxrave.domain.repository.SaavnResolution
import com.maxrave.domain.repository.SaavnVerdict
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SaavnResolutionStoreTest {
    private fun resolution(
        videoId: String = "video-a",
        saavnId: String = "saavn-1",
        verdict: SaavnVerdict = SaavnVerdict.WON,
        judgedAgainstBitrateBps: Int? = null,
    ) = SaavnResolution(
        videoId = videoId,
        saavnId = saavnId,
        kbps = 320,
        verdict = verdict,
        judgedAgainstBitrateBps = judgedAgainstBitrateBps,
        matchedAtMs = 42L,
    )

    @Test
    fun putAndGetRoundTripLatestResolution() =
        runBlocking {
            val store = InMemorySaavnResolutionStore()
            assertNull(store.getResolution("video-a"))

            store.putResolution(resolution())
            assertEquals(resolution(), store.getResolution("video-a"))

            val rejected = resolution(verdict = SaavnVerdict.BITRATE_REJECTED, judgedAgainstBitrateBps = 256_000)
            store.putResolution(rejected)
            assertEquals(rejected, store.getResolution("video-a"))
            assertNull(store.getResolution("video-b"))
        }

    @Test
    fun ruleVersionAndExpiryRoundTrip() =
        runBlocking {
            val store = InMemorySaavnResolutionStore()
            val rejected =
                resolution(verdict = SaavnVerdict.BITRATE_REJECTED, judgedAgainstBitrateBps = 256_000)
                    .copy(ruleVersion = CURRENT_SAAVN_VERDICT_RULE_VERSION, expiresAtMs = 999_000L)
            store.putResolution(rejected)
            val read = store.getResolution("video-a")
            assertEquals(CURRENT_SAAVN_VERDICT_RULE_VERSION, read?.ruleVersion)
            assertEquals(999_000L, read?.expiresAtMs)
        }

    @Test
    fun deleteRemovesOnlyThatVideo() =
        runBlocking {
            val store = InMemorySaavnResolutionStore()
            store.putResolution(resolution())
            store.putResolution(resolution(videoId = "video-b", saavnId = "saavn-2"))

            store.deleteResolution("video-a")

            assertNull(store.getResolution("video-a"))
            assertEquals("saavn-2", store.getResolution("video-b")?.saavnId)
        }
}
