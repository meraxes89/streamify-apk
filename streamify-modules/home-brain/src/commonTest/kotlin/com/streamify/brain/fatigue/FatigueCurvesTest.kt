package com.streamify.brain.fatigue

import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.TrackKey
import com.streamify.brain.config.FatiguePolicy
import com.streamify.brain.spi.ExposureKind
import com.streamify.brain.spi.ExposureRecord
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FatigueCurvesTest {
    @Test
    fun echoRefractoryAndOverplayAndNoveltyAreSmoothAndBounded() {
        val echoZero = FatigueCurves.echoRefractory(deltaMs = 0L, tauMs = 3_600_000.0)
        val echoHalf = FatigueCurves.echoRefractory(deltaMs = 3_600_000L, tauMs = 3_600_000.0)
        val echoFar = FatigueCurves.echoRefractory(deltaMs = 36_000_000L, tauMs = 3_600_000.0)
        assertTrue(echoZero < echoHalf && echoHalf < echoFar)
        assertTrue(echoZero >= 0.05 && echoFar <= 1.0)

        assertEquals(1.0, FatigueCurves.overplayInvertedU(nEff = 0.0), 1e-6)
        val overPeak = FatigueCurves.overplayInvertedU(nEff = 2.0, muOver = 1.1)
        val overHeavy = FatigueCurves.overplayInvertedU(nEff = 20.0, muOver = 1.1)
        assertTrue(overPeak > overHeavy)

        val sweet = FatigueCurves.noveltySweetSpot(similarity = 0.55)
        val boring = FatigueCurves.noveltySweetSpot(similarity = 0.99)
        val alien = FatigueCurves.noveltySweetSpot(similarity = 0.01)
        assertTrue(sweet > boring && sweet > alien)
    }

    @Test
    fun smoothImpressionFatigueIgnoresRapidScrollPastAndIsFloored() {
        val engine = FatigueEngine()
        val now = 1_000_000_000L
        val policy = FatiguePolicy(smoothCurvesEnabled = true, impressionFloor = 0.15)
        val trk = TrackKey("trk_scroll")

        // 10 rapid scroll-past impressions (dwellMs = 200ms < 600ms) -> zero fatigue
        val rapidScrolls =
            (0 until 10).map { idx ->
                ExposureRecord(
                    trackKey = trk,
                    artistIds = listOf(ArtistId("a1")),
                    shelfId = "home_quick_picks",
                    atEpochMs = now - idx * 60_000L,
                    kind = ExposureKind.IMPRESSED,
                    visibleFraction = 0.8f,
                    dwellMs = 200L,
                )
            }
        assertEquals(1.0, engine.multiplier(trk, listOf(ArtistId("a1")), rapidScrolls, now, policy), 1e-6)

        // Unknown/zero dwellMs (0ms < 600ms) must also NOT count as examined
        val zeroDwells = rapidScrolls.map { it.copy(dwellMs = 0L) }
        assertEquals(1.0, engine.multiplier(trk, listOf(ArtistId("a1")), zeroDwells, now, policy), 1e-6)

        // 20 examined impressions (>= 600ms) -> floored at >= 0.15 (never permanently buried to 0.0)
        val examined =
            (0 until 20).map { idx ->
                ExposureRecord(
                    trackKey = trk,
                    artistIds = listOf(ArtistId("a1")),
                    shelfId = "home_quick_picks",
                    atEpochMs = now - idx * 60_000L,
                    kind = ExposureKind.IMPRESSED,
                    visibleFraction = 0.8f,
                    dwellMs = 700L,
                )
            }
        val mult = engine.multiplier(trk, listOf(ArtistId("a1")), examined, now, policy)
        assertTrue(mult in 0.15..0.5)
    }
}