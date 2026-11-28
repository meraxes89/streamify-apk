package com.streamify.amazon.catalog

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AmazonMappersAndBadgesTest {

    @Test
    fun parseDurationHandlesSecondsMsColonAndIso() {
        assertEquals(200, AmazonMappers.parseDuration(200.0))
        assertEquals(200, AmazonMappers.parseDuration(200_000.0))
        assertEquals(225, AmazonMappers.parseDuration("3:45"))
        assertEquals(3665, AmazonMappers.parseDuration("1:01:05"))
        assertEquals(225, AmazonMappers.parseDuration("PT3M45S"))
        assertEquals(0, AmazonMappers.parseDuration(null as String?))
    }

    @Test
    fun parseYearAndMapTrack() {
        assertEquals(2020, AmazonMappers.parseYearFromDate("2020-03-20"))
        assertNull(AmazonMappers.parseYearFromDate("unknown"))

        val track = AmazonMappers.mapAmazonTrack(
            RawAmazonItem(
                asin = "B084WKYYC3",
                title = "Blinding Lights",
                artistName = "The Weeknd",
                artistAsin = "B00G2573W8",
                durationNumber = 200_000.0,
                artOriginal = "https://m.media-amazon.com/images/I/sample._SX300_.jpg",
                releaseDate = "2019-11-29"
            )
        )
        assertNotNull(track)
        assertEquals("amzn:track:B084WKYYC3", track.id)
        assertEquals(200, track.durationSeconds)
        assertEquals(2019, track.releaseYear)
        assertTrue(track.thumbnails.first().url.contains("._SX500_."))
    }

    @Test
    fun detectAudioBadgesAndExtractCredits() {
        val badges = AmazonBadges.detectAudioBadges(
            AmazonBadgeMetadataInput(isUltraHd = true, isAtmos = true)
        )
        assertEquals(AmazonAudioTier.ULTRA_HD, badges.tier)
        assertTrue(badges.isLossless)
        assertTrue(badges.isHiRes)
        assertTrue(badges.isSpatial)

        val credits = AmazonCredits.extractTrackCredits(
            AmazonCreditsInput(
                asin = "B084WKYYC3",
                title = "Blinding Lights",
                artist = "The Weeknd",
                copyright = "2020 Republic Records",
                releaseDateEpoch = 1575000000L,
                isUltraHd = true
            )
        )
        assertNotNull(credits)
        assertEquals("℗ 2020 Republic Records", credits.copyright)
        assertEquals(2019, credits.releaseYear)
    }
}
