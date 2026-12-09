package com.maxrave.simpmusic.data.bestpart

import com.streamify.brain.adapter.BrainSegmentWriter
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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
    fun aNonYouTubeTrackResolvesFromChorusWithoutFetching() =
        runTest {
            var fetches = 0
            val repo =
                repository(
                    answer = { heatAnswer() },
                    fetches = { fetches++ },
                )
            // No id, or a non-YouTube id (SoundCloud, local file): no curve exists to
            // fetch, but the chorus in the synced lyrics still counts.
            assertNull(repo.startFor(null, durationMs = 180_000L, lines = chorusLines))
            assertEquals(29_750L, repo.startFor("content://media/audio/123", durationMs = 180_000L, lines = chorusLines))
            assertNull(repo.startFor("content://media/audio/123", durationMs = 180_000L, lines = emptyList()))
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
            assertTrue(start in (38 * segment - 1_000L)..(41 * segment), "started at $start")
            assertEquals(2, fetches)
        }

    @Test
    fun heatsArePersistedAcrossInstances() =
        runTest {
            var fetches = 0
            val writer = FakeSegmentWriter()
            val first =
                BestPartRepository(
                    fetchNext = {
                        fetches++
                        heatAnswer()
                    },
                    nowMs = { 1_000L },
                    writer = writer,
                )
            val start = first.startFor(videoId, durationMs = 240_000L, lines = emptyList())
            assertNotNull(start)

            // A fresh repository over the same store (the next app run) reuses the
            // persisted curve instead of fetching again.
            val relaunched =
                BestPartRepository(
                    fetchNext = {
                        fetches++
                        heatAnswer()
                    },
                    nowMs = { 2_000L },
                    writer = writer,
                )
            assertEquals(start, relaunched.startFor(videoId, durationMs = 240_000L, lines = emptyList()))
            assertEquals(1, fetches)
        }

    @Test
    fun theTogglePersistsAndSuppressesResolution() =
        runTest {
            var fetches = 0
            val writer = FakeSegmentWriter()
            val repo =
                BestPartRepository(
                    fetchNext = {
                        fetches++
                        noCurveAnswer()
                    },
                    nowMs = { 1_000L },
                    writer = writer,
                )
            repo.setShowPill(false)

            val relaunched =
                BestPartRepository(
                    fetchNext = {
                        fetches++
                        noCurveAnswer()
                    },
                    nowMs = { 2_000L },
                    writer = writer,
                )
            relaunched.ensureLoaded()
            assertFalse(relaunched.showPill.value)
            assertNull(relaunched.startFor(videoId, durationMs = 180_000L, lines = chorusLines))
            assertEquals(0, fetches)
        }

    @Test
    fun aCorruptSnapshotIsQuarantinedNotFatal() =
        runTest {
            val writer =
                FakeSegmentWriter().apply {
                    snapshots[BestPartRepository.SEGMENT_HEATS] = "not json{"
                }
            val repo =
                BestPartRepository(
                    fetchNext = { noCurveAnswer() },
                    nowMs = { 1_000L },
                    writer = writer,
                )
            assertEquals(29_750L, repo.startFor(videoId, durationMs = 180_000L, lines = chorusLines))
            assertTrue(writer.snapshots.containsKey("${BestPartRepository.SEGMENT_HEATS}_corrupt"))
        }
}

/** In-memory [BrainSegmentWriter]: snapshots and logs kept in plain maps. */
private class FakeSegmentWriter : BrainSegmentWriter {
    val snapshots = mutableMapOf<String, String>()
    private val logs = mutableMapOf<String, MutableList<String>>()

    override suspend fun appendLine(
        segment: String,
        line: String,
    ): Long {
        val lines = logs.getOrPut(segment) { mutableListOf() }
        lines += line
        return lines.size.toLong()
    }

    override suspend fun writeSnapshot(
        segment: String,
        json: String,
    ) {
        snapshots[segment] = json
    }

    override suspend fun readSnapshot(segment: String): String? = snapshots[segment]

    override suspend fun readLines(segment: String): List<String> = logs[segment].orEmpty()

    override suspend fun clearSegment(segment: String) {
        snapshots.remove(segment)
        logs.remove(segment)
    }

    override suspend fun truncateLog(segment: String) {
        logs[segment]?.clear()
    }
}