package com.maxrave.simpmusic.data.bestpart

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Pins where the Best Part pill lands: the bump in YouTube's "Most replayed"
 * curve, else the chorus in the synced lyrics, else a fixed point the pill
 * never shows (see BestPartRepository).
 */
class BestPartPickerTest {
    /** A four-minute song in YouTube's hundred equal segments. */
    private val segment = 2_400L

    /**
     * How a real curve looks: hot at the very start, sagging as people drift
     * off, with the chorus standing up out of the sag at [bumpFrom]..[bumpTo].
     */
    private fun decaying(
        bumpFrom: Int? = null,
        bumpTo: Int? = null,
    ): ReplayHeat =
        ReplayHeat(
            segment,
            List(100) { index ->
                val base = if (index == 0) 1f else 0.6f - 0.003f * index
                val bump = if (bumpFrom != null && bumpTo != null && index in bumpFrom..bumpTo) 0.25f else 0f
                base + bump
            },
        )

    private fun nextAnswer(
        markers: List<Float>,
        type: String = "MARKER_TYPE_HEATMAP",
    ): JsonObject =
        buildJsonObject {
            putJsonObject("frameworkUpdates") {
                putJsonObject("entityBatchUpdate") {
                    putJsonArray("mutations") {
                        // A chapters entity first: it is the same shape and must be skipped.
                        addJsonObject {
                            putJsonObject("payload") {
                                putJsonObject("macroMarkersListEntity") {
                                    putJsonObject("markersList") {
                                        put("markerType", "MARKER_TYPE_CHAPTERS")
                                        putJsonArray("markers") {}
                                    }
                                }
                            }
                        }
                        addJsonObject {
                            putJsonObject("payload") {
                                putJsonObject("macroMarkersListEntity") {
                                    putJsonObject("markersList") {
                                        put("markerType", type)
                                        putJsonArray("markers") {
                                            markers.forEachIndexed { index, heat ->
                                                addJsonObject {
                                                    put("startMillis", (index * segment).toString())
                                                    put("durationMillis", segment.toString())
                                                    put("intensityScoreNormalized", heat)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

    @Test
    fun theHeatMarkersAreReadOutOfTheNextAnswer() {
        val heat = BestPartPicker.parseHeatmap(nextAnswer(decaying(40, 50).intensity))
        assertNotNull(heat)
        assertEquals(segment, heat.segmentMs)
        assertEquals(100, heat.intensity.size)
        assertEquals(1f, heat.intensity[0])
    }

    @Test
    fun anAnswerWithoutHeatMarkersHasNoCurve() {
        assertNull(BestPartPicker.parseHeatmap(nextAnswer(decaying().intensity, type = "MARKER_TYPE_CHAPTERS")))
        assertNull(BestPartPicker.parseHeatmap(buildJsonObject { put("contents", "nothing") }))
    }

    @Test
    fun aVideoWithTooFewMarkersHasNoCurve() {
        assertNull(BestPartPicker.parseHeatmap(nextAnswer(List(6) { 0.5f })))
    }

    @Test
    fun theChorusBumpWinsOverTheHotOpening() {
        val start = BestPartPicker.peakMs(decaying(40, 50), durationMs = 240_000L)
        assertNotNull(start)
        // Where the bump starts climbing, not its middle and not the opening.
        assertTrue("started at $start", start!! in 38 * segment..41 * segment)
    }

    @Test
    fun aFlatCurveHasNoBestPart() {
        assertNull(BestPartPicker.peakMs(ReplayHeat(segment, List(100) { 0.4f }), durationMs = 240_000L))
    }

    @Test
    fun aShortSongHasNoBestPart() {
        assertNull(BestPartPicker.peakMs(decaying(40, 50), durationMs = 50_000L))
    }

    @Test
    fun aBumpInTheLastHalfMinuteDoesNotCount() {
        // 97..99 is the final seven seconds of a four-minute song.
        assertNull(BestPartPicker.peakMs(decaying(97, 99), durationMs = 240_000L))
    }

    private val lyrics =
        listOf(
            TimedLyric(10_000L, "Woke up early in the morning"),
            TimedLyric(14_000L, "Coffee on the window sill"),
            TimedLyric(18_000L, "Every road is getting longer"),
            TimedLyric(22_000L, ""),
            TimedLyric(30_000L, "Hold on to me"),
            TimedLyric(34_000L, "Never let go"),
            TimedLyric(50_000L, "Streetlights humming out of tune"),
            TimedLyric(54_000L, "Somebody singing on the bus"),
            TimedLyric(70_000L, "Hold on to me"),
            TimedLyric(74_000L, "Never let go"),
            TimedLyric(110_000L, "Hold on, to me!"),
            TimedLyric(114_000L, "Never let go"),
        )

    @Test
    fun theChorusIsWhereTheMostRepeatedLinesFirstCome() {
        assertEquals(30_000L, BestPartPicker.chorusMs(lyrics, durationMs = 180_000L))
    }

    @Test
    fun wordsThatNeverRepeatHaveNoChorus() {
        val verses = lyrics.filterNot { it.text.contains("Hold") || it.text.contains("Never") }
        assertNull(BestPartPicker.chorusMs(verses, durationMs = 180_000L))
    }

    @Test
    fun theStartIsPulledBackToALineBeginning() {
        // The earlier line is preferred over a slightly nearer later one.
        assertEquals(94_950L, BestPartPicker.snap(96_000L, listOf(95_200L, 96_500L)))
        // No line nearby: a second early.
        assertEquals(95_000L, BestPartPicker.snap(96_000L, listOf(10_000L, 200_000L)))
    }

    @Test
    fun theCurveIsTrustedBeforeTheWordsAndTheWordsBeforeTheFallback() {
        val heat = decaying(40, 50)
        assertEquals(BestPartSource.HEATMAP, BestPartPicker.pick(heat, lyrics, 240_000L).source)
        assertEquals(BestPartSource.LYRICS, BestPartPicker.pick(null, lyrics, 240_000L).source)
        assertEquals(
            BestPartSource.LYRICS,
            BestPartPicker.pick(ReplayHeat(segment, List(100) { 0.4f }), lyrics, 240_000L).source,
        )
        val nothing = BestPartPicker.pick(null, emptyList(), 200_000L)
        assertEquals(BestPartSource.FALLBACK, nothing.source)
        assertEquals(60_000L, nothing.startMs)
    }

    @Test
    fun theFallbackIsPastTheIntroAndBeforeTheEnd() {
        assertEquals(45_000L, BestPartPicker.fallbackMs(0L))
        assertEquals(0L, BestPartPicker.fallbackMs(40_000L))
        // A minute-long song: 30% would be inside the intro, so it's held at 20 s.
        assertEquals(20_000L, BestPartPicker.fallbackMs(61_000L))
        // A long one: 30% in, still well clear of the last half minute.
        assertEquals(90_000L, BestPartPicker.fallbackMs(300_000L))
    }
}