package com.maxrave.kotlinytmusicscraper.jiosaavn

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class JioSaavnMatcherTest {
    private fun candidate(
        id: String,
        title: String,
        artist: String,
        album: String? = null,
        durationSec: Int? = 200,
        isExplicit: Boolean? = null,
    ) = JioSaavnMatcher.Candidate(id = id, title = title, artist = artist, album = album, durationSec = durationSec, isExplicit = isExplicit)

    private fun target(
        title: String,
        artist: String,
        durationSec: Int? = 200,
        album: String? = null,
        isExplicit: Boolean? = null,
    ) = JioSaavnMatcher.Target(title = title, artist = artist, durationSec = durationSec, album = album, isExplicit = isExplicit)

    @Test
    fun packagingAsideIsStripped() {
        val wanted = target("Paniyon Sa (From \"Satyamev Jayate\")", "Atif Aslam, Tulsi Kumar", album = "Satyamev Jayate")
        val match = candidate("1", "Paniyon Sa", "Atif Aslam, Tulsi Kumar", album = "Satyamev Jayate")
        assertEquals("1", JioSaavnMatcher.pickBest(listOf(match), wanted)?.id)
    }

    @Test
    fun neutralAlbumVersionAsideIsNotAVersion() {
        val wanted = target("Night Changes", "One Direction")
        val match = candidate("1", "Night Changes (Album Version)", "One Direction")
        assertEquals("1", JioSaavnMatcher.pickBest(listOf(match), wanted)?.id)
    }

    @Test
    fun liveTakeIsRefusedForStudioTarget() {
        val wanted = target("Night Changes", "One Direction")
        assertNull(JioSaavnMatcher.pickBest(listOf(candidate("1", "Night Changes (Live)", "One Direction")), wanted))
        assertNull(JioSaavnMatcher.pickBest(listOf(candidate("2", "Night Changes Live", "One Direction")), wanted))
    }

    @Test
    fun trailingLabelIsStripped() {
        val wanted = target("Tum Hi Ho", "Arijit Singh")
        assertEquals(
            "1",
            JioSaavnMatcher.pickBest(listOf(candidate("1", "Tum Hi Ho Audio", "Arijit Singh")), wanted)?.id,
        )
    }

    @Test
    fun diacriticsFoldForComparison() {
        val wanted = target("Şımarık", "Tarkan")
        assertEquals("1", JioSaavnMatcher.pickBest(listOf(candidate("1", "Simarik", "Tarkan")), wanted)?.id)
    }

    @Test
    fun wrongArtistIsRefused() {
        val wanted = target("Lovely", "Billie Eilish", durationSec = 200)
        // A drifted runtime gives the credits-disagree override nothing to stand on.
        assertNull(
            JioSaavnMatcher.pickBest(
                listOf(candidate("1", "Lovely", "Someone Else", durationSec = 210)),
                wanted,
            ),
        )
    }

    @Test
    fun exactTitleAndRuntimeOverridesArtistDisagreement() {
        // The composer-vs-singer case: different credits, same master. An exact
        // title at an identical runtime may stand in for a shared credit, but
        // it ranks below any properly credited copy.
        val wanted = target("Jhak Maar Ke", "Pritam", durationSec = 233)
        val sungByOther = candidate("1", "Jhak Maar Ke", "Neeraj Shridhar", durationSec = 233)
        val credited = candidate("2", "Jhak Maar Ke", "Pritam", durationSec = 234)
        assertEquals("1", JioSaavnMatcher.pickBest(listOf(sungByOther), wanted)?.id)
        assertEquals("2", JioSaavnMatcher.pickBest(listOf(sungByOther, credited), wanted)?.id)
    }

    @Test
    fun containmentMatchCanStillUseCreditsOverride() {
        // BitChord parity: the credits-disagree override keys on a matched
        // title (containment included) + identical runtime, not exact core.
        val wanted = target("Song", "Singer", durationSec = 200)
        val contained = candidate("1", "Song Forever", "Someone Else", durationSec = 200)
        assertEquals("1", JioSaavnMatcher.pickBest(listOf(contained), wanted)?.id)
        // Same containment at a drifted runtime: no override, refused.
        assertNull(
            JioSaavnMatcher.pickBest(
                listOf(candidate("2", "Song Forever", "Someone Else", durationSec = 210)),
                wanted,
            ),
        )
    }

    @Test
    fun titleContainmentRescuesNearIdenticalCores() {
        val wanted = target("Song", "Singer")
        assertEquals(
            "1",
            JioSaavnMatcher.pickBest(listOf(candidate("1", "Song Forever", "Singer")), wanted)?.id,
        )
        // A core of three characters or fewer never rescues by containment.
        val short = target("Go", "Singer")
        assertNull(JioSaavnMatcher.pickBest(listOf(candidate("2", "Go Away", "Singer")), short))
    }

    @Test
    fun albumVersionMarkersCompleteTheRowInSafeDirections() {
        val remix = target("Kalyani (Remix)", "Singer")
        val row = candidate("1", "Kalyani", "Singer", album = "Kalyani (Remix)")
        assertEquals("1", JioSaavnMatcher.pickBest(listOf(row), remix)?.id)
        // A plain target is not refused a row whose album carries compilation
        // naming the request never asked for.
        val plain = target("Kalyani", "Singer")
        assertEquals("1", JioSaavnMatcher.pickBest(listOf(row), plain)?.id)
    }

    @Test
    fun explicitMismatchIsRefusedBothWays() {
        val explicit = target("Song", "Singer", isExplicit = true)
        assertNull(JioSaavnMatcher.pickBest(listOf(candidate("1", "Song", "Singer", isExplicit = false)), explicit))
        val clean = target("Song", "Singer", isExplicit = false)
        assertNull(JioSaavnMatcher.pickBest(listOf(candidate("2", "Song", "Singer", isExplicit = true)), clean))
        // The matching copy still resolves.
        assertEquals(
            "3",
            JioSaavnMatcher.pickBest(listOf(candidate("3", "Song", "Singer", isExplicit = true)), explicit)?.id,
        )
    }

    @Test
    fun unknownExplicitnessCannotMismatch() {
        val explicit = target("Song", "Singer", isExplicit = true)
        assertEquals(
            "1",
            JioSaavnMatcher.pickBest(listOf(candidate("1", "Song", "Singer", isExplicit = null)), explicit)?.id,
        )
        val unknown = target("Song", "Singer", isExplicit = null)
        assertEquals(
            "2",
            JioSaavnMatcher.pickBest(listOf(candidate("2", "Song", "Singer", isExplicit = false)), unknown)?.id,
        )
    }

    @Test
    fun unknownExplicitnessPrefersCreditedExplicitMasterOverSameRuntimeDecoy() {
        val wanted = target("Ek Din Pyaar", "MC Stan", durationSec = 186, isExplicit = null)
        val decoy =
            candidate(
                id = "c6oWaz8M",
                title = "EK DIN PYAAR",
                artist = "Chhotu Raja",
                album = "EK DIN PYAAR",
                durationSec = 186,
                isExplicit = false,
            )
        val real =
            candidate(
                id = "id2gRF_H",
                title = "Ek Din Pyaar (Tadipaar)",
                artist = "MC STAN",
                album = "Ek Din Pyaar (Tadipaar)",
                durationSec = 186,
                isExplicit = true,
            )
        assertEquals("id2gRF_H", JioSaavnMatcher.pickBest(listOf(decoy, real), wanted)?.id)
    }

    @Test
    fun runtimeDriftIsScoredNotVetoedToThreeSeconds() {
        val wanted = target("Song", "Singer", durationSec = 200)
        // Within the 30s loose window a drifted runtime still passes, ranked
        // below a tighter one (BitChord durationScore).
        val loose = candidate("1", "Song", "Singer", durationSec = 210)
        val tight = candidate("2", "Song", "Singer", durationSec = 202)
        assertEquals("1", JioSaavnMatcher.pickBest(listOf(loose), wanted)?.id)
        assertEquals("2", JioSaavnMatcher.pickBest(listOf(loose, tight), wanted)?.id)
        // A credited artist widens the window to 90s (video intro/outro drift)…
        assertEquals(
            "3",
            JioSaavnMatcher.pickBest(listOf(candidate("3", "Song", "Singer", durationSec = 245)), wanted)?.id,
        )
        // …but past it, or without a credited artist past 30s, the row is refused.
        assertNull(JioSaavnMatcher.pickBest(listOf(candidate("4", "Song", "Singer", durationSec = 295)), wanted))
        assertNull(
            JioSaavnMatcher.pickBest(
                listOf(candidate("5", "Song", "Someone Else", durationSec = 245)),
                wanted,
            ),
        )
    }

    @Test
    fun unknownTargetRuntimeSkipsLengthBar() {
        val wanted = target("Song", "Singer", durationSec = null)
        assertEquals(
            "1",
            JioSaavnMatcher.pickBest(listOf(candidate("1", "Song", "Singer", durationSec = 999)), wanted)?.id,
        )
    }

    @Test
    fun conflictingAlbumsWithEqualCreditsRefuseToGuess() {
        val wanted = target("Collision Song", "Artist One")
        val one = candidate("1", "Collision Song", "Artist One", album = "Film One", durationSec = 201)
        val two = candidate("2", "Collision Song", "Artist One", album = "Film Two", durationSec = 202)
        assertTrue(JioSaavnMatcher.hasConflictingAlbums(listOf(one, two), wanted))
        assertNull(JioSaavnMatcher.pickBest(listOf(one, two), wanted))
    }

    @Test
    fun uniquelyFullerCreditResolvesCollision() {
        val wanted = target("Collision Song", "Artist One")
        val full = candidate("1", "Collision Song", "Artist One, Artist Two", album = "Film One", durationSec = 201)
        val short = candidate("2", "Collision Song", "Artist One", album = "Film Two", durationSec = 202)
        assertEquals("1", JioSaavnMatcher.uniquelyMostCreditedCloseMatch(listOf(full, short), wanted)?.id)
        assertEquals("1", JioSaavnMatcher.pickBest(listOf(short, full), wanted)?.id)
    }

    @Test
    fun namedTargetAlbumDisambiguates() {
        val wanted = target("Collision Song", "Artist One", album = "Film Two")
        val one = candidate("1", "Collision Song", "Artist One", album = "Film One", durationSec = 201)
        val two = candidate("2", "Collision Song", "Artist One", album = "Film Two", durationSec = 202)
        assertFalse(JioSaavnMatcher.hasConflictingAlbums(listOf(one, two), wanted))
        assertEquals("2", JioSaavnMatcher.pickBest(listOf(one, two), wanted)?.id)
    }

    @Test
    fun sharesArtistHandlesPartialCreditsAndWholeWords() {
        assertTrue(JioSaavnMatcher.sharesArtist("Atif Aslam", "Atif Aslam, Tulsi Kumar"))
        assertTrue(JioSaavnMatcher.sharesArtist("Artist One feat. Guest", "Artist One"))
        assertFalse(JioSaavnMatcher.sharesArtist("Queen", "Queensrÿche"))
        assertFalse(JioSaavnMatcher.sharesArtist("Singer", ""))
    }

    @Test
    fun withinSecondsBoundaries() {
        assertTrue(JioSaavnMatcher.withinSeconds(100, 103, 3))
        assertFalse(JioSaavnMatcher.withinSeconds(100, 104, 3))
        assertFalse(JioSaavnMatcher.withinSeconds(null, 100, 3))
        assertFalse(JioSaavnMatcher.withinSeconds(100, null, 3))
    }

    @Test
    fun queriesStripPackagingAndKeepArtist() {
        val queries = JioSaavnMatcher.queries(target("Song (Official Audio)", "Singer Name"))
        assertEquals(listOf("song singer name", "song"), queries)
    }
}