package com.maxrave.simpmusic.data.scraper.spotify

import com.maxrave.spotify.auth.SpotifyTotp
import kotlin.test.Test
import kotlin.test.assertEquals

class SpotifyTotpTest {
    @Test
    fun matchesTheKnownWebPlayerVector() {
        val secret =
            listOf(
                44, 55, 47, 42, 70, 40, 34, 114, 76, 74, 50, 111, 120, 97,
                75, 76, 94, 102, 43, 69, 49, 120, 118, 80, 64, 78,
            )

        assertEquals("371599", SpotifyTotp.at(1_700_000_000_000, 61 to secret))
    }
}
