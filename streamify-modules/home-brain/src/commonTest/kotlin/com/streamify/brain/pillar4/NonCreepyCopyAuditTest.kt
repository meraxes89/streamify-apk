package com.streamify.brain.pillar4

import com.streamify.brain.api.Reason
import com.streamify.brain.api.ShelfFramingKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Enforces Pillar 4 Section 2.1 non-creepy, non-clinical, concise copy invariants across all
 * [ShelfFramingKey] and [Reason] entries.
 */
class NonCreepyCopyAuditTest {
    private val denyRegex = Regex(
        pattern = "\\b(depress|anxious|ruminat|trauma|mental|sadness|feeling down|sorry|apolog)",
        options = setOf(RegexOption.IGNORE_CASE),
    )

    private fun framingCopy(key: ShelfFramingKey): String = when (key) {
        ShelfFramingKey.UNWIND_FAMILIAR -> "Familiar favorites to unwind with"
        ShelfFramingKey.STEADY_NO_LYRICS -> "Steady instrumentals without lyrics"
        ShelfFramingKey.FOCUS_RHYTHM_NO_VOCALS -> "Steady rhythm without lyrics"
        ShelfFramingKey.EASY_FAMILIAR_START -> "Easy familiar picks to start"
        ShelfFramingKey.QUIET_EVENING_COMFORT -> "Familiar picks for a quiet evening"
        ShelfFramingKey.ROOM_DJ_READY -> "Room-ready picks for everyone"
        ShelfFramingKey.DRIVE_SAFE_CONTINUITY -> "Smooth picks for the drive"
        ShelfFramingKey.EVENING_HERITAGE_HOME -> "Familiar voices in Hindi"
        ShelfFramingKey.REVISIT_FAVORITES -> "Favorites you haven't played lately"
        ShelfFramingKey.EXPLORE_BEYOND_USUAL -> "Fresh sounds beyond your usual mix"
        ShelfFramingKey.SLOW_BURN_REVISIT -> "Worth another listen"
        ShelfFramingKey.DEEP_CUTS_CRAFT -> "Layered tracks & deep cuts"
        ShelfFramingKey.REANCHORED_FOR_NOW -> "Adjusted for right now"
    }

    @Test
    fun framingKeysRespectDenyListAndLengthBudget() {
        assertEquals(13, ShelfFramingKey.entries.size)
        for (key in ShelfFramingKey.entries) {
            val copy = framingCopy(key)
            assertTrue(copy.isNotBlank(), "Blank copy for $key")
            assertTrue(copy.length <= 48, "Copy exceeds 48 chars for $key: '$copy'")
            assertFalse(denyRegex.containsMatchIn(copy), "Prohibited phrase in $key: '$copy'")
        }
    }

    @Test
    fun reasonIdentifiersContainZeroClinicalTerms() {
        val allReasons: List<Reason> = listOf(
            Reason.RecentlyPlayed,
            Reason.YourTopSong,
            Reason.BecauseYouSelected("Artist"),
            Reason.FromYourFavorites,
            Reason.SimilarTo("Artist"),
            Reason.FromYourPlaylist("Playlist"),
            Reason.TrendingIn("US"),
            Reason.GenrePick("Indie"),
            Reason.BecauseYouLooped,
            Reason.RestedFavorite,
            Reason.CurrentVibeMatch,
            Reason.LateNightCluster,
            Reason.RecommendedForYou,
            Reason.EasyFavorite,
            Reason.Rediscover,
            Reason.SteadyFlow,
            Reason.FreshPicks,
            Reason.DeepSlowBurn,
            Reason.Energize,
        )
        for (reason in allReasons) {
            val label = when (reason) {
                Reason.RecentlyPlayed -> "RecentlyPlayed"
                Reason.YourTopSong -> "YourTopSong"
                is Reason.BecauseYouSelected -> "BecauseYouSelected"
                Reason.FromYourFavorites -> "FromYourFavorites"
                is Reason.SimilarTo -> "SimilarTo"
                is Reason.FromYourPlaylist -> "FromYourPlaylist"
                is Reason.TrendingIn -> "TrendingIn"
                is Reason.GenrePick -> "GenrePick"
                Reason.BecauseYouLooped -> "BecauseYouLooped"
                Reason.RestedFavorite -> "RestedFavorite"
                Reason.CurrentVibeMatch -> "CurrentVibeMatch"
                Reason.LateNightCluster -> "LateNightCluster"
                Reason.RecommendedForYou -> "RecommendedForYou"
                Reason.EasyFavorite -> "EasyFavorite"
                Reason.Rediscover -> "Rediscover"
                Reason.SteadyFlow -> "SteadyFlow"
                Reason.FreshPicks -> "FreshPicks"
                Reason.DeepSlowBurn -> "DeepSlowBurn"
                Reason.Energize -> "Energize"
            }
            assertFalse(
                denyRegex.containsMatchIn(label),
                "Prohibited term in Reason.$label",
            )
        }
    }
}
