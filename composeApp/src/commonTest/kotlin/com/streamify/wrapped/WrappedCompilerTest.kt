package com.streamify.wrapped

import com.maxrave.domain.data.model.analytics.AnalyticsPeriodStats
import com.maxrave.domain.data.model.analytics.ListeningFingerprint
import com.streamify.brain.adapter.BrainSegmentWriter
import com.streamify.supabase.v5.PlaneBEventClient
import com.streamify.supabase.v5.SupabaseRpcExecutor
import com.streamify.telemetry.DevicePlatform
import com.streamify.telemetry.ExitReason
import com.streamify.telemetry.FrozenTrackSnapshot
import com.streamify.telemetry.MonthlyTelemetryLedger
import com.streamify.telemetry.PlayOutcome
import com.streamify.telemetry.WrappedPlaybackEvent
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlin.math.max
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.ExperimentalTime

@OptIn(ExperimentalTime::class)
class WrappedCompilerTest {

    private class InMemorySegmentWriter : BrainSegmentWriter {
        val logs = linkedMapOf<String, MutableList<String>>()
        val snapshots = linkedMapOf<String, String>()
        val quarantined = linkedMapOf<String, String>()

        override suspend fun appendLine(segment: String, line: String): Long {
            val list = logs.getOrPut(segment) { mutableListOf() }
            list += line
            return list.size.toLong()
        }

        override suspend fun writeSnapshot(segment: String, json: String) {
            snapshots[segment] = json
        }

        override suspend fun readSnapshot(segment: String): String? = snapshots[segment]

        override suspend fun readLines(segment: String): List<String> = logs[segment]?.toList().orEmpty()

        override suspend fun clearSegment(segment: String) {
            logs.remove(segment)
            snapshots.remove(segment)
        }

        override suspend fun truncateLog(segment: String) {
            logs.remove(segment)
        }

        override suspend fun quarantineCorruptSnapshot(segment: String, raw: String) {
            quarantined["${segment}_corrupt"] = raw
        }
    }

    private class FakePlaneBExecutor(
        private val pages: Map<String?, JsonObject>,
    ) : SupabaseRpcExecutor() {
        var calls = 0

        override suspend fun <T> invoke(
            rpcName: String,
            bodyJson: String,
            deviceId: String?,
            decode: (JsonObject) -> T,
        ): com.streamify.supabase.v5.RpcResult<T> {
            calls++
            val parsedBody = Json.parseToJsonElement(bodyJson).jsonObject
            val cursorId = parsedBody["p_cursor_event_id"]?.jsonPrimitive?.content?.takeIf { it != "null" }
            val page = pages[cursorId] ?: buildJsonObject {
                put("status", "OK")
                put("has_more", false)
                putJsonArray("items") {}
            }
            return com.streamify.supabase.v5.RpcResult.Ok(decode(page))
        }
    }

    private fun utcMs(year: Int, month: Int, day: Int, hour: Int = 12, minute: Int = 0): Long =
        LocalDateTime(year, month, day, hour, minute, 0).toInstant(TimeZone.UTC).toEpochMilliseconds()

    private fun playEvent(
        eventId: String,
        videoId: String,
        utcMs: Long,
        deviceId: String = "phone-1",
        tzOffsetMin: Short = 0,
        listenedMs: Long = 180_000L,
        artistIds: List<String> = listOf("artist-$videoId"),
        albumId: String? = "album-$videoId",
    ): WrappedPlaybackEvent = WrappedPlaybackEvent(
        eventId = eventId,
        utcMs = utcMs,
        tzOffsetMin = tzOffsetMin,
        deviceId = deviceId,
        platform = DevicePlatform.ANDROID,
        videoId = videoId,
        canonicalArtistIds = artistIds,
        albumBrowseId = albumId,
        sessionId = "sess-1",
        sessionSeq = 1,
        outcome = PlayOutcome.COMPLETED,
        exitReason = ExitReason.ENDED,
        listenedMs = listenedMs,
        durationMs = 180_000L,
        qualifiedForCore = true,
    )

    private fun frozen(
        videoId: String,
        title: String = "Track $videoId",
        artist: String = "Artist $videoId",
        albumId: String? = "album-$videoId",
        releaseYear: Int? = 2022,
    ): FrozenTrackSnapshot = FrozenTrackSnapshot(
        videoId = videoId,
        title = title,
        canonicalArtistIds = listOf("artist-$videoId"),
        artistNames = listOf(artist),
        albumId = albumId,
        albumTitle = "Album $videoId",
        releaseYear = releaseYear,
        frozenAtUtcMs = 1_000L,
    )

    @Test
    fun `G1 eliminates S19 100-row cap across 1500 plays from local ledger and paginated Supabase`() = runTest {
        val writer = InMemorySegmentWriter()
        val ledger = MonthlyTelemetryLedger(writer)
        val cacheStore = WrappedCacheStore(writer)

        // Seed 1,250 local plays (including 250 repeats of song-0) across 12 songs.
        for (i in 0 until 250) {
            val day = (i % 28) + 1
            val month = (i % 10) + 1
            ledger.record(playEvent("loc-s0-$i", "song-0", utcMs(2026, month, day, 14)))
        }
        for (i in 0 until 1000) {
            val songIdx = (i % 11) + 1
            val day = (i % 28) + 1
            val month = (i % 10) + 1
            ledger.record(playEvent("loc-other-$i", "song-$songIdx", utcMs(2026, month, day, 15)))
        }

        // Seed 250 additional cloud-only plays across 2 keyset pages (> 100 rows).
        val page1 = buildJsonObject {
            put("status", "OK")
            put("has_more", true)
            putJsonObject("next_cursor") {
                put("played_at", "2026-06-01T10:00:00Z")
                put("client_event_id", "cloud-149")
            }
            putJsonArray("items") {
                for (i in 0 until 150) {
                    add(
                        buildJsonObject {
                            put("client_event_id", "cloud-$i")
                            put("track_id", "song-${(i % 12)}")
                            put("played_at", "2026-06-${((i % 28) + 1).toString().padStart(2, '0')}T10:00:00Z")
                            put("listened_duration_sec", 120)
                            put("track_duration_sec", 180)
                        },
                    )
                }
            }
        }
        val page2 = buildJsonObject {
            put("status", "OK")
            put("has_more", false)
            putJsonArray("items") {
                for (i in 150 until 250) {
                    add(
                        buildJsonObject {
                            put("client_event_id", "cloud-$i")
                            put("track_id", "song-${(i % 12)}")
                            put("played_at", "2026-07-${((i % 28) + 1).toString().padStart(2, '0')}T10:00:00Z")
                            put("listened_duration_sec", 120)
                            put("track_duration_sec", 180)
                        },
                    )
                }
            }
        }
        val executor = FakePlaneBExecutor(mapOf(null to page1, "cloud-149" to page2))
        val client = PlaneBEventClient(executor)

        val catalog = (0 until 12).associate { "song-$it" to frozen("song-$it") }
        val compiler = WrappedCompiler(ledger = ledger, planeBClient = client, cacheStore = cacheStore)
        val snapshot = compiler.compile(year = 2026, frozenCatalog = catalog)

        assertEquals(1500, snapshot.totalPlayCount)
        assertEquals(2, executor.calls)
        val song0 = snapshot.topSongs.first { it.videoId == "song-0" }
        assertTrue(song0.totalPlayCount > 250)
        assertTrue(WrappedSource.LOCAL_TELEMETRY in snapshot.coverage.activeSources)
        assertTrue(WrappedSource.SUPABASE_CLOUD in snapshot.coverage.activeSources)
    }

    @Test
    fun `G1b preserves legacy SQLite history without double-counting and recovers from corrupt caches`() = runTest {
        val writer = InMemorySegmentWriter()
        val ledger = MonthlyTelemetryLedger(writer)
        val cacheStore = WrappedCacheStore(writer)

        // Write corrupt snapshot and mismatched schema version to verify quarantine + clean rebuild.
        writer.writeSnapshot("wrapped-cloud-year-2026", "{not_valid_json")
        writer.writeSnapshot("wrapped-album-years", """{"schemaVersion":99,"albumYears":{"a1":1999}}""")

        ledger.record(playEvent("ev-1", "song-1", utcMs(2026, 5, 10, 12), listenedMs = 120_000L))
        val legacyStats = AnalyticsPeriodStats(
            plays = 10L,
            listenedSeconds = 1200L,
            distinctTracks = 3,
            distinctArtists = 2,
            distinctAlbums = 2,
            activeDays = 6,
            playsByHour = List(24) { if (it == 12) 10 else 0 },
        )

        val compiler = WrappedCompiler(ledger = ledger, cacheStore = cacheStore)
        val snapshot = compiler.compile(
            year = 2026,
            frozenCatalog = mapOf("song-1" to frozen("song-1")),
            legacyStats = legacyStats,
        )

        // Legacy gap is 10 - 1 = 9, so total = 10 (not 11!), and corrupt snapshots were quarantined.
        assertEquals(10, snapshot.totalPlayCount)
        assertEquals(1_200_000L, snapshot.totalMeasuredTimeMs)
        assertTrue(WrappedSource.LOCAL_LEGACY_DB in snapshot.coverage.activeSources)
        assertTrue("wrapped-cloud-year-2026_corrupt" in writer.quarantined)
        assertTrue("wrapped-album-years_corrupt" in writer.quarantined)
    }

    @Test
    fun `G2 enforces two-tier dedup, canonical track bridging, and measured-time ranking integrity`() = runTest {
        val writer = InMemorySegmentWriter()
        val ledger = MonthlyTelemetryLedger(writer)

        // (a) 2 plays on Device A + 2 plays on Device B on Dec 5 (distinct eventIds) -> 4 measured plays.
        val dec5 = utcMs(2026, 12, 5, 10)
        ledger.record(playEvent("devA-1", "song-alpha", dec5, deviceId = "tablet", listenedMs = 30_000L))
        ledger.record(playEvent("devA-2", "song-alpha", dec5 + 60_000L, deviceId = "tablet", listenedMs = 30_000L))
        ledger.record(playEvent("devB-1", "song-alpha", dec5 + 120_000L, deviceId = "phone", listenedMs = 30_000L))
        ledger.record(playEvent("devB-2", "song-alpha", dec5 + 180_000L, deviceId = "phone", listenedMs = 30_000L))

        // (b) 3 Last.fm scrobbles & 2 YTM entries for the SAME track (bridged by artist+title) on Dec 5 -> excess = 0.
        val external = buildList {
            repeat(3) { idx ->
                add(
                    ExternalTrackPlay(
                        source = WrappedSource.LAST_FM,
                        videoId = null,
                        title = "Alpha Song (Remastered)",
                        artistName = "Alpha Artist",
                        utcMs = dec5 + idx * 1_000L,
                    ),
                )
            }
            repeat(2) { idx ->
                add(
                    ExternalTrackPlay(
                        source = WrappedSource.YOUTUBE_MUSIC_HISTORY,
                        videoId = "song-alpha",
                        title = "Alpha Song",
                        artistName = "Alpha Artist",
                        utcMs = dec5 + idx * 1_000L,
                    ),
                )
            }
            // (c) 100 unmeasured Last.fm plays (0 ms) for Beta Song on Dec 6.
            repeat(100) { idx ->
                add(
                    ExternalTrackPlay(
                        source = WrappedSource.LAST_FM,
                        title = "Beta Song",
                        artistName = "Beta Artist",
                        utcMs = utcMs(2026, 12, 6, 11) + idx * 1_000L,
                    ),
                )
            }
        }

        val catalog = mapOf(
            "song-alpha" to frozen("song-alpha", title = "Alpha Song", artist = "Alpha Artist"),
        )
        val compiler = WrappedCompiler(ledger = ledger)
        val snapshot = compiler.compile(year = 2026, frozenCatalog = catalog, externalPlays = external)

        assertEquals(WrappedRankingMode.MEASURED_TIME, snapshot.coverage.rankingMode)
        val alpha = snapshot.topSongs.first { it.videoId == "song-alpha" }
        assertEquals(4, alpha.measuredPlayCount)
        assertEquals(0, alpha.unmeasuredPlayCount)
        assertEquals(120_000L, alpha.measuredPlayTimeMs)

        // Beta has 100 unmeasured plays (0 ms), so Alpha (120,000 ms) must rank #1 above Beta!
        assertEquals("song-alpha", snapshot.topSongs.first().videoId)
        val beta = snapshot.topSongs[1]
        assertEquals(100, beta.unmeasuredPlayCount)
        assertEquals(0L, beta.measuredPlayTimeMs)
    }

    @Test
    fun `G3 enforces progressive eligibility tiers, concurrent 15-album backfill, and patterns`() = runTest {
        val writer = InMemorySegmentWriter()
        val ledger = MonthlyTelemetryLedger(writer)
        val cacheStore = WrappedCacheStore(writer)
        val compiler = WrappedCompiler(ledger = ledger, cacheStore = cacheStore)

        // 0 plays -> EMPTY
        val empty = compiler.compile(year = 2026)
        assertEquals(WrappedEligibilityTier.EMPTY, empty.tier)
        assertTrue(empty.chapters.isEmpty())

        // 1 play / 1 day -> MINI
        ledger.record(playEvent("mini-1", "s-0", utcMs(2026, 2, 1, 9), albumId = "alb-0"))
        val mini = compiler.compile(year = 2026, frozenCatalog = mapOf("s-0" to frozen("s-0", albumId = "alb-0", releaseYear = 2020)))
        assertEquals(WrappedEligibilityTier.MINI, mini.tier)
        assertTrue(WrappedChapterKind.OPENING in mini.chapters)
        assertTrue(WrappedChapterKind.SHARE in mini.chapters)

        // Add 9 more active days -> 10 days -> STANDARD + 15 undated albums for backfill.
        val catalog = mutableMapOf("s-0" to frozen("s-0", albumId = "alb-0", releaseYear = 2020))
        for (i in 1..15) {
            val day = ((i - 1) % 9) + 2
            val vid = "s-$i"
            val alb = "alb-$i"
            catalog[vid] = frozen(vid, albumId = alb, releaseYear = null)
            repeat(3) { r ->
                ledger.record(
                    playEvent(
                        eventId = "std-$i-$r",
                        videoId = vid,
                        utcMs = utcMs(2026, 2, day, 14, r * 4),
                        listenedMs = 180_000L,
                        albumId = alb,
                    ),
                )
            }
        }

        val countMutex = Mutex()
        var inFlight = 0
        var maxInFlight = 0
        val standard = compiler.compile(
            year = 2026,
            frozenCatalog = catalog,
            resolveAlbumYear = { albId ->
                countMutex.withLock {
                    inFlight++
                    maxInFlight = max(maxInFlight, inFlight)
                }
                delay(10L)
                countMutex.withLock {
                    inFlight--
                }
                if (albId.startsWith("alb-")) 2015 else null
            },
        )
        assertEquals(WrappedEligibilityTier.STANDARD, standard.tier)
        assertTrue(
            maxInFlight in 1..WrappedCompiler.MAX_CONCURRENT_ALBUM_LOOKUPS,
            "Expected maxInFlight in 1..${WrappedCompiler.MAX_CONCURRENT_ALBUM_LOOKUPS}, got $maxInFlight",
        )
        assertNotNull(standard.decades)
        assertTrue(
            standard.decades.coverage >= WrappedCompiler.DECADE_COVERAGE_FLOOR,
            "Expected coverage >= ${WrappedCompiler.DECADE_COVERAGE_FLOOR}, got ${standard.decades.coverage}",
        )
        assertEquals(15, cacheStore.readAlbumYears().size)

        // Add 20 more active days -> 30 days -> FULL with TYPE polygon & longest streak.
        for (d in 1..20) {
            ledger.record(
                playEvent(
                    eventId = "full-$d",
                    videoId = "s-0",
                    utcMs = utcMs(2026, 3, d, 20),
                    albumId = "alb-0",
                ),
            )
        }
        val full = compiler.compile(
            year = 2026,
            frozenCatalog = catalog,
            legacyStats = AnalyticsPeriodStats(
                plays = 66L,
                listenedSeconds = 11_880L,
                activeDays = 30,
                fingerprint = ListeningFingerprint(consistency = 0.8f, discovery = 0.4f, diversity = 0.6f, concentration = 0.5f, replay = 0.7f),
            ),
            previousTopArtistId = "artist-s-0",
        )
        assertEquals(WrappedEligibilityTier.FULL, full.tier)
        assertTrue(WrappedChapterKind.TYPE in full.chapters)
        assertTrue(full.patterns.longestDayStreak >= 20)
        assertTrue(full.patterns.longestSessionMs >= 180_000L)
        assertEquals(2016, full.averageReleaseYear)
        assertEquals(kotlinx.datetime.LocalDate(2026, 3, 1), full.patterns.streakStartDate)
        assertEquals(kotlinx.datetime.LocalDate(2026, 3, 20), full.patterns.streakEndDate)
        assertTrue(full.patterns.playsByDay.isNotEmpty())
    }

    // ── Phase 8 (#626): empty history, tie-breaking, top-N bounds, ingestion guards ──

    @Test
    fun `empty history compiles to an EMPTY snapshot with no chapters and a fallback badge`() = runTest {
        val writer = InMemorySegmentWriter()
        val compiler = WrappedCompiler(ledger = MonthlyTelemetryLedger(writer), cacheStore = WrappedCacheStore(writer))

        val snapshot = compiler.compile(year = 2026)

        assertEquals(WrappedEligibilityTier.EMPTY, snapshot.tier)
        assertEquals(0, snapshot.totalPlayCount)
        assertEquals(0, snapshot.distinctTracks)
        assertTrue(snapshot.topSongs.isEmpty())
        assertTrue(snapshot.topArtists.isEmpty())
        assertTrue(snapshot.topAlbums.isEmpty())
        assertTrue(snapshot.chapters.isEmpty())
        assertTrue(snapshot.soundtrackPlan.isEmpty())
        assertEquals(WrappedRankingMode.COUNT_FALLBACK, snapshot.coverage.rankingMode)
        assertEquals("Streamify • 0% timed • 2026", snapshot.coverage.compactBadgeText)
        assertTrue(snapshot.coverage.activeSources.isEmpty())
    }

    @Test
    fun `ties break deterministically by total count then canonical key`() = runTest {
        val writer = InMemorySegmentWriter()
        val ledger = MonthlyTelemetryLedger(writer)
        val compiler = WrappedCompiler(ledger = ledger)

        // Three tracks with IDENTICAL measured time (100s); vid-b gets there with 2 plays.
        ledger.record(playEvent("tie-1", "vid-a", utcMs(2026, 6, 15, 10), listenedMs = 100_000L))
        ledger.record(playEvent("tie-2", "vid-b", utcMs(2026, 6, 15, 11), listenedMs = 50_000L))
        ledger.record(playEvent("tie-3", "vid-b", utcMs(2026, 6, 15, 12), listenedMs = 50_000L))
        ledger.record(playEvent("tie-4", "vid-c", utcMs(2026, 6, 15, 13), listenedMs = 100_000L))

        val snapshot = compiler.compile(year = 2026)

        assertEquals(WrappedRankingMode.MEASURED_TIME, snapshot.coverage.rankingMode)
        // MEASURED_TIME ties fall through to totalPlayCount (vid-b: 2), then canonical key
        // (vid-a < vid-c) — identical inputs must always compile to the identical card order.
        assertEquals(listOf("vid-b", "vid-a", "vid-c"), snapshot.topSongs.map { it.videoId })
        assertEquals(listOf(1, 2, 3), snapshot.topSongs.map { it.rank })
        assertEquals(
            listOf("album-vid-b", "album-vid-a", "album-vid-c"),
            snapshot.topAlbums.map { it.albumId },
            "Albums follow the same deterministic tie-break as tracks",
        )
    }

    @Test
    fun `top-N lists are capped at ten songs, twelve artists, and five albums`() = runTest {
        val writer = InMemorySegmentWriter()
        val ledger = MonthlyTelemetryLedger(writer)
        val compiler = WrappedCompiler(ledger = ledger)

        // 15 tracks with strictly decreasing measured time so the intended order is unambiguous.
        for (i in 1..15) {
            val vid = "vid-" + i.toString().padStart(2, '0')
            ledger.record(
                playEvent(
                    eventId = "cap-$i",
                    videoId = vid,
                    utcMs = utcMs(2026, 7, 10, 12),
                    listenedMs = (16 - i) * 10_000L,
                ),
            )
        }

        val snapshot = compiler.compile(year = 2026)

        assertEquals(WrappedCompiler.TOP_SONGS_LIMIT, snapshot.topSongs.size)
        assertEquals(WrappedCompiler.TOP_ARTISTS_LIMIT, snapshot.topArtists.size)
        assertEquals(WrappedCompiler.TOP_ALBUMS_LIMIT, snapshot.topAlbums.size)
        assertEquals("vid-01", snapshot.topSongs.first().videoId, "The highest measured time ranks first")
        assertEquals("vid-10", snapshot.topSongs.last().videoId, "Only the top 10 survive")
        assertEquals(listOf(1, 2, 3, 4, 5), snapshot.topAlbums.map { it.rank })
        assertEquals((1..WrappedCompiler.TOP_SONGS_LIMIT).toList(), snapshot.topSongs.map { it.rank })
    }

    @Test
    fun `scrub passes, error aborts, and replayed eventIds collapse before compilation`() = runTest {
        val writer = InMemorySegmentWriter()
        val ledger = MonthlyTelemetryLedger(writer)
        val compiler = WrappedCompiler(ledger = ledger)

        // The two-tier gate: sub-1.5s scrub passes and error aborts never reach the shard.
        assertFalse(
            ledger.record(playEvent("gate-scrub", "v-gate", utcMs(2026, 6, 15, 10)).copy(outcome = PlayOutcome.SCRUB_PASS)),
            "Scrub passes must be rejected by the ledger gate",
        )
        assertFalse(
            ledger.record(playEvent("gate-error", "v-gate", utcMs(2026, 6, 15, 11)).copy(outcome = PlayOutcome.ERROR_ABORT)),
            "Error aborts must be rejected by the ledger gate",
        )

        // A replayed row with the SAME eventId (e.g. WAL recovery re-append) counts once.
        assertTrue(ledger.record(playEvent("ev-dup", "v-dup", utcMs(2026, 6, 15, 12))))
        assertTrue(ledger.record(playEvent("ev-dup", "v-dup", utcMs(2026, 6, 15, 12))))
        assertTrue(ledger.record(playEvent("ev-normal", "v-normal", utcMs(2026, 6, 15, 13))))

        // Year-boundary events in the neighbouring shards are filtered by LOCAL time:
        // Dec 31 23:00 UTC at +02:00 is locally Jan 1 2027, and Jan 1 00:30 UTC at -02:00
        // is locally Dec 31 2025 — neither belongs to the 2026 Wrapped.
        assertTrue(ledger.record(playEvent("ev-2027", "v-2027", utcMs(2026, 12, 31, 23), tzOffsetMin = 120)))
        assertTrue(ledger.record(playEvent("ev-2025", "v-2025", utcMs(2026, 1, 1, 0, 30), tzOffsetMin = -120)))

        val snapshot = compiler.compile(year = 2026)

        assertEquals(2, snapshot.totalPlayCount, "Only the deduped pair + the normal play count")
        assertEquals(setOf("v-dup", "v-normal"), snapshot.topSongs.map { it.videoId }.toSet())
        assertTrue("v-2027" !in snapshot.topSongs.map { it.videoId })
        assertTrue("v-2025" !in snapshot.topSongs.map { it.videoId })
    }
}
