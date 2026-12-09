package com.maxrave.simpmusic.data.bestpart

import kotlinx.coroutines.test.runTest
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
 * Pins the pill-facing contract of [BestPartRepository]: the chorus stands in
 * when a video has no heat curve, a bare fallback is never surfaced, answers
 * (including "no curve") are cached within their TTL, and failures are not.
 */
class BestPartRepositoryTest {
    private val segment = 2_400L
    private val videoId = "dQw4w9WgXcQ"

    private val chorusLines =
        listOf(
            TimedLyric(10_000L, "Woke up early in the morning"),
            TimedLyric(14_000L, "Coffee on the window sill"),
            TimedLyric(18_000L, "Every road is getting longer"),
            TimedLyric(30_000L, "Hold on to me"),
            TimedLyric(34_000L, "Never let go"),
            TimedLyric(50_000L, "Streetlights humming out of tune"),
            TimedLyric(70_000L, "Hold on to me"),
            TimedLyric(74_000L, "Never let go"),
            TimedLyric(110_000L, "Hold on to me"),
            TimedLyric(114_000L, "Never let go"),
        )

    /** A `next` answer whose only markers are a decaying curve with one chorus bump. */
    private fun heatAnswer(): JsonObject =
        buildJsonObject {
            putJsonObject("frameworkUpdates") {
                putJsonObject("entityBatchUpdate") {
                    putJsonArray("mutations") {
                        addJsonObject {
                            putJsonObject("payload") {
                                putJsonObject("macroMarkersListEntity") {
                                    putJsonObject("markersList") {
                                        put("markerType", "MARKER_TYPE_HEATMAP")
                                        putJsonArray("markers") {
                                            List(100) { index ->
                                                val base = if (index == 0) 1f else 0.6f - 0.003f * index
                                                val bump = if (index in 40..50) 0.25f else 0f
                                                addJsonObject {
                                                    put("startMillis", (index * segment).toString())
                                                    put("durationMillis", segment.toString())
                                                    put("intensityScoreNormalized", base + bump)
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

    private fun noCurveAnswer(): JsonObject = buildJsonObject { put("contents", "nothing") }

    private fun repository(
        answer: () -> JsonObject?,
        fetches: () -> Unit = {},
    ): BestPartRepository =
        BestPartRepository(
            fetchNext = {
                fetches()
                answer()
            },
            nowMs = { 0L },
        )

    @Test
    fun theChorusStandsInWhenThereIsNoCurve() =
        runTest {
            val repo = repository(answer = { noCurveAnswer() })
            // Chorus at 30 s, snapped 250 ms before its line begins.
            assertEquals(
                29_750L,
                repo.startFor(videoId, durationMs = 180_000L, lines = chorusLines),
            )
        }

    @Test
    fun aBareFallbackIsNeverSurfaced() =
        runTest {
            val repo = repository(answer = { noCurveAnswer() })
            assertNull(repo.startFor(videoId, durationMs = 180_000L, lines = emptyList()))
        }

    @Test
    fun aNonYouTubeIdNeverFetches() =
        runTest {
            var fetches = 0
            val repo =
                repository(
                    answer = { heatAnswer() },
                    fetches = { fetches++ },
                )
            assertNull(repo.startFor("content://media/audio/123", durationMs = 180_000L, lines = chorusLines))
            assertNull(repo.startFor(null, durationMs = 180_000L, lines = chorusLines))
            assertEquals(0, fetches)
        }

    @Test
    fun anAnswerIsFetchedOnceAndReused() =
        runTest {
            var fetches = 0
            val repo =
                repository(
                    answer = { noCurveAnswer() },
                    fetches = { fetches++ },
                )
            repo.startFor(videoId, durationMs = 180_000L, lines = chorusLines)
            repo.startFor(videoId, durationMs = 180_000L, lines = chorusLines)
            assertEquals(1, fetches)
        }

    @Test
    fun aFailedFetchIsNotRememberedAsNoCurve() =
        runTest {
            var fetches = 0
            var fail = true
            val repo =
                BestPartRepository(
                    fetchNext = {
                        fetches++
                        if (fail) null else heatAnswer()
                    },
                    nowMs = { 0L },
                )
            assertNull(repo.startFor(videoId, durationMs = 240_000L, lines = emptyList()))
            fail = false
            val start = repo.startFor(videoId, durationMs = 240_000L, lines = emptyList())
            assertNotNull(start)
            // The bump's foot, less the picker's one-second snap-back with no lyrics to snap to.
            assertTrue("started at $start", start in (38 * segment - 1_000L)..(41 * segment))
            assertEquals(2, fetches)
        }
}