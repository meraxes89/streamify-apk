package com.maxrave.kotlinytmusicscraper.jiosaavn

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class JioSaavnServiceParseTest {
    private val songJson = """
        {"id":"abc123","title":"Tum Hi Ho","image":"https://example.com/150x150.jpg",
         "explicit_content":"0",
         "more_info":{"album_id":"alb1","album":"Aashiqui 2","duration":"210","320kbps":"true",
          "encrypted_media_url":"ENC",
          "primary_artists":[{"id":"a1","name":"Arijit Singh"}]}}
    """

    @Test
    fun parsesSearchEnvelope() {
        val rows = JioSaavnService.parseSearchResponse("""{"results":[$songJson]}""")
        assertEquals(1, rows.size)
        val row = rows.single()
        assertEquals("abc123", row.id)
        assertEquals("Tum Hi Ho", row.title)
        assertEquals("Aashiqui 2", row.moreInfo.album)
        assertEquals("210", row.moreInfo.duration)
        assertTrue(row.moreInfo.supports320)
        assertEquals("ENC", row.moreInfo.encryptedMediaUrl)
        val candidate = row.toCandidate()
        assertEquals("Arijit Singh", candidate.artist)
        assertEquals("Aashiqui 2", candidate.album)
        assertEquals(210, candidate.durationSec)
    }

    @Test
    fun parsesDetailsKeyedById() {
        val row = JioSaavnService.parseSongDetails("""{"abc123":$songJson}""")
        assertEquals("abc123", row?.id)
        assertEquals("Tum Hi Ho", row?.title)
    }

    @Test
    fun parsesDetailsSongsArray() {
        val row = JioSaavnService.parseSongDetails("""{"songs":[$songJson]}""")
        assertEquals("abc123", row?.id)
    }

    @Test
    fun parsesNestedArtistMapAndExplicitFlag() {
        val body =
            """
            {"results":[{"id":"x1","title":"Song","explicit_content":"1",
             "more_info":{"album":"Alb","duration":"200","320kbps":"false","encrypted_media_url":"E",
              "artistMap":{"primary_artists":[{"id":"a1","name":"One"},{"id":"a2","name":"Two"}],
                           "artists":[{"id":"a1","name":"One"}]}}}]}
            """
        val row = JioSaavnService.parseSearchResponse(body).single()
        assertTrue(row.isExplicit)
        assertEquals("One, Two", row.toCandidate().artist)
    }

    @Test
    fun parsesCommaStringArtists() {
        val body =
            """
            {"results":[{"id":"x1","title":"Song",
             "more_info":{"album":"Alb","duration":"200","primary_artists":"One, Two"}}]}
            """
        val row = JioSaavnService.parseSearchResponse(body).single()
        assertEquals("One, Two", row.toCandidate().artist)
    }

    @Test
    fun decodesHtmlEntitiesInStrings() {
        val body =
            """
            {"results":[{"id":"x1","title":"Tom &amp; Jerry&#039;s &quot;Show&quot;",
             "more_info":{"album":"A &amp; B","duration":"200","320kbps":"true","encrypted_media_url":"E",
              "primary_artists":[{"id":"a1","name":"Bonnie &amp; Clyde"}]}}]}
            """
        val row = JioSaavnService.parseSearchResponse(body).single()
        assertEquals("Tom & Jerry's \"Show\"", row.title)
        assertEquals("A & B", row.moreInfo.album)
        assertEquals("Bonnie & Clyde", row.toCandidate().artist)
        assertEquals("&quot;", decodeHtmlEntities("&amp;quot;"))
        assertEquals("plain", decodeHtmlEntities("plain"))
    }

    @Test
    fun completeStreamInfoNeedsUrlAnd320Flag() {
        val complete =
            RawSongItem(moreInfo = RawMoreInfo(encryptedMediaUrl = "E", has320 = "true"))
        assertTrue(hasCompleteStreamInfo(complete))
        assertFalse(hasCompleteStreamInfo(RawSongItem(moreInfo = RawMoreInfo(encryptedMediaUrl = "", has320 = "true"))))
        assertFalse(hasCompleteStreamInfo(RawSongItem(moreInfo = RawMoreInfo(encryptedMediaUrl = "E", has320 = ""))))
    }

    @Test
    fun firstUsableStreamSkipsThinAndUnlabelledRows() {
        val thin = JioSaavnMatcher.Candidate(id = "thin", title = "Song", artist = "Singer")
        val unlabelled = JioSaavnMatcher.Candidate(id = "none", title = "Song", artist = "Singer")
        val good = JioSaavnMatcher.Candidate(id = "good", title = "Song", artist = "Singer")
        val resolved =
            firstUsableSaavnStream(
                listOf(thin, unlabelled, good),
                mapOf(
                    "thin" to SaavnStream("https://cdn.example/a_96.mp4", 96),
                    "none" to SaavnStream("https://cdn.example/b.mp4", null),
                    "good" to SaavnStream("https://cdn.example/c_320.mp4", 320),
                ),
            )
        assertEquals("good", resolved?.id)
        assertEquals(320, resolved?.kbps)
    }

    @Test
    fun firstUsableStreamIsNullWhenEveryRowRefused() {
        val only = JioSaavnMatcher.Candidate(id = "thin", title = "Song", artist = "Singer")
        assertNull(firstUsableSaavnStream(listOf(only), mapOf("thin" to SaavnStream("u", 48))))
        assertNull(firstUsableSaavnStream(listOf(only), mapOf("thin" to null)))
        assertNull(firstUsableSaavnStream(emptyList(), emptyMap()))
    }

    @Test
    fun garbageShapesAreEmptyNotCrashes() {
        assertEquals(emptyList(), JioSaavnService.parseSearchResponse("""{"results":[]}"""))
        assertEquals(emptyList(), JioSaavnService.parseSearchResponse("""{}"""))
        assertNull(JioSaavnService.parseSongDetails("""{}"""))
        assertNull(JioSaavnService.parseSongDetails("""{"songs":[]}"""))
    }
}