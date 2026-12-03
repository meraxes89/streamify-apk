package com.streamify.telemetry

import com.streamify.brain.adapter.BrainSegmentWriter
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.Serializable
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

@Serializable
data class MonthlyTelemetryRollup(
    val v: Int = 1,
    val yearMonth: String,
    val sealedAtUtcMs: Long,
    val playCount: Long = 0L,
    val totalListenedMs: Long = 0L,
    val skipCount: Long = 0L,
    val bounceSkipCount: Long = 0L,
    val lyricsActiveMs: Long = 0L,
    val seekBackCount: Int = 0,
    val seekForwardCount: Int = 0,
    val maxLoopStreak: Int = 0,
    val maxLoopVideoId: String? = null,
    val mostRewoundVideoId: String? = null,
    val mostRewoundCount: Int = 0,
    val activeDays: Set<String> = emptySet(),
    val playsByHour: List<Int> = List(24) { 0 },
    val trackPlays: Map<String, Long> = emptyMap(),
    val trackListenedMs: Map<String, Long> = emptyMap(),
    val artistPlays: Map<String, Long> = emptyMap(),
    val albumPlays: Map<String, Long> = emptyMap(),
    val surfacePlays: Map<SourceSurface, Long> = emptyMap(),
    val routePlays: Map<TelemetryOutputRoute, Long> = emptyMap(),
    val platformPlays: Map<DevicePlatform, Long> = emptyMap(),
    val jamPeerMs: Map<String, Long> = emptyMap(),
    val interactionCounts: Map<InteractionKind, Long> = emptyMap(),
    val longestSessionMs: Long = 0L,
    val utilityExcludedPlays: Long = 0L,
)

@Serializable
data class SeasonalHighlight(
    val quarter: Int,
    val topArtistId: String?,
    val topGenre: String?,
    val plays: Long,
)

@Serializable
data class AnnualWrappedMetrics(
    val year: Int,
    val totalPlays: Long,
    val totalListenedMs: Long,
    val activeDaysCount: Int,
    val longestDayStreak: Int,
    val longestSessionMs: Long,
    val singAlongMs: Long,
    val skipRate: Float,
    val maxLoopStreak: Int,
    val maxLoopVideoId: String?,
    val mostRewoundVideoId: String?,
    val topTrackIds: List<Pair<String, Long>>,
    val topArtistIds: List<Pair<String, Long>>,
    val topAlbumIds: List<Pair<String, Long>>,
    val topGenres: List<Pair<String, Long>>,
    val topLanguages: List<Pair<String, Long>>,
    val seasons: List<SeasonalHighlight>,
    val topJamPartnerId: String?,
    val topJamPartnerMs: Long,
    val newArtistDiscoveries: Int,
    val averagePopularityLogTier: Float?,
    val playsByHour: List<Int>,
)

/**
 * Seals closed `YYYY-MM` shards into compact `telemetry-rollup-YYYY-MM` JSON summaries so
 * multi-year Wrapped computation reads 11 sealed rollups + 1 live month in `< 20 ms`.
 */
@OptIn(ExperimentalTime::class)
class MonthlyRollupEngine(
    private val ledger: MonthlyTelemetryLedger,
    private val frozenCatalog: FrozenCatalogStore,
    private val firstSeen: FirstSeenIndex,
    private val segmentWriter: BrainSegmentWriter,
) {
    private val mutex = Mutex()

    suspend fun invalidateMonth(yearMonth: String) = mutex.withLock {
        segmentWriter.clearSegment("$ROLLUP_PREFIX$yearMonth")
    }

    suspend fun getOrComputeRollup(
        yearMonth: String,
        currentYearMonth: String,
        nowUtcMs: Long,
    ): MonthlyTelemetryRollup {
        val isClosed = yearMonth < currentYearMonth
        if (isClosed) {
            val cached = mutex.withLock {
                segmentWriter.readSnapshot("$ROLLUP_PREFIX$yearMonth")?.let { raw ->
                    runCatching {
                        TelemetryJson.compact.decodeFromString(MonthlyTelemetryRollup.serializer(), raw)
                    }.getOrNull()
                }
            }
            if (cached != null) return cached
        }

        val records = ledger.readMonth(yearMonth)
        val catalog = frozenCatalog.snapshotAll()
        val computed = aggregateMonth(yearMonth, records, catalog, nowUtcMs)

        if (isClosed) {
            mutex.withLock {
                val raw = TelemetryJson.compact.encodeToString(MonthlyTelemetryRollup.serializer(), computed)
                segmentWriter.writeSnapshot("$ROLLUP_PREFIX$yearMonth", raw)
            }
        }
        return computed
    }

    suspend fun computeAnnualSummary(
        year: Int,
        currentYearMonth: String,
        nowUtcMs: Long,
    ): AnnualWrappedMetrics {
        val catalog = frozenCatalog.snapshotAll()
        val months = (1..12).map { m -> "$year-${m.toString().padStart(2, '0')}" }
        val rollups = months.filter { it <= currentYearMonth }.map { ym ->
            getOrComputeRollup(ym, currentYearMonth, nowUtcMs)
        }

        var totalPlays = 0L
        var totalListenedMs = 0L
        var skipCount = 0L
        var singAlongMs = 0L
        var longestSessionMs = 0L
        var maxLoopStreak = 0
        var maxLoopVideoId: String? = null
        var mostRewoundVideoId: String? = null
        var mostRewoundCount = 0

        val allDays = HashSet<String>()
        val hours = IntArray(24)
        val trackPlays = HashMap<String, Long>()
        val artistPlays = HashMap<String, Long>()
        val albumPlays = HashMap<String, Long>()
        val genrePlays = HashMap<String, Long>()
        val languagePlays = HashMap<String, Long>()
        val jamPeerMs = HashMap<String, Long>()

        val quarterArtistPlays = Array(4) { HashMap<String, Long>() }
        val quarterGenrePlays = Array(4) { HashMap<String, Long>() }
        val quarterTotalPlays = LongArray(4)

        for (rollup in rollups) {
            val monthNum = rollup.yearMonth.substringAfter('-').toIntOrNull() ?: 1
            val qIdx = ((monthNum - 1) / 3).coerceIn(0, 3)

            totalPlays += rollup.playCount
            totalListenedMs += rollup.totalListenedMs
            skipCount += rollup.skipCount
            singAlongMs += rollup.lyricsActiveMs
            if (rollup.longestSessionMs > longestSessionMs) longestSessionMs = rollup.longestSessionMs
            if (rollup.maxLoopStreak > maxLoopStreak) {
                maxLoopStreak = rollup.maxLoopStreak
                maxLoopVideoId = rollup.maxLoopVideoId
            }
            if (rollup.mostRewoundCount > mostRewoundCount) {
                mostRewoundCount = rollup.mostRewoundCount
                mostRewoundVideoId = rollup.mostRewoundVideoId
            }
            allDays.addAll(rollup.activeDays)
            for (h in 0 until 24) {
                hours[h] += rollup.playsByHour.getOrElse(h) { 0 }
            }
            rollup.trackPlays.forEach { (id, count) ->
                trackPlays[id] = (trackPlays[id] ?: 0L) + count
                val snap = catalog[id]
                snap?.genres?.forEach { g ->
                    genrePlays[g] = (genrePlays[g] ?: 0L) + count
                    quarterGenrePlays[qIdx][g] = (quarterGenrePlays[qIdx][g] ?: 0L) + count
                }
                snap?.languageTag?.let { lang ->
                    languagePlays[lang] = (languagePlays[lang] ?: 0L) + count
                }
            }
            rollup.artistPlays.forEach { (id, count) ->
                artistPlays[id] = (artistPlays[id] ?: 0L) + count
                quarterArtistPlays[qIdx][id] = (quarterArtistPlays[qIdx][id] ?: 0L) + count
            }
            rollup.albumPlays.forEach { (id, count) ->
                albumPlays[id] = (albumPlays[id] ?: 0L) + count
            }
            rollup.jamPeerMs.forEach { (peer, ms) ->
                jamPeerMs[peer] = (jamPeerMs[peer] ?: 0L) + ms
            }
            quarterTotalPlays[qIdx] += rollup.playCount
        }

        val yearStartUtc = Instant.parse("$year-01-01T00:00:00Z").toEpochMilliseconds()
        val yearEndUtc = Instant.parse("${year + 1}-01-01T00:00:00Z").toEpochMilliseconds()
        var newDiscoveries = 0
        for (artistId in artistPlays.keys) {
            val seen = firstSeen.firstSeenArtistUtc(artistId)
            if (seen != null && seen in yearStartUtc until yearEndUtc) {
                newDiscoveries++
            }
        }

        var popTierWeightedSum = 0L
        var popTierWeightTotal = 0L
        trackPlays.forEach { (id, count) ->
            val tier = catalog[id]?.popularityLogTier
            if (tier != null) {
                popTierWeightedSum += tier * count
                popTierWeightTotal += count
            }
        }

        val seasons = (0 until 4).map { q ->
            SeasonalHighlight(
                quarter = q + 1,
                topArtistId = quarterArtistPlays[q].maxByOrNull { it.value }?.key,
                topGenre = quarterGenrePlays[q].maxByOrNull { it.value }?.key,
                plays = quarterTotalPlays[q],
            )
        }

        val topJam = jamPeerMs.maxByOrNull { it.value }
        val totalAttempts = totalPlays + skipCount
        val skipRate = if (totalAttempts > 0L) skipCount.toFloat() / totalAttempts.toFloat() else 0f

        return AnnualWrappedMetrics(
            year = year,
            totalPlays = totalPlays,
            totalListenedMs = totalListenedMs,
            activeDaysCount = allDays.size,
            longestDayStreak = computeLongestDayStreak(allDays),
            longestSessionMs = longestSessionMs,
            singAlongMs = singAlongMs,
            skipRate = skipRate,
            maxLoopStreak = maxLoopStreak,
            maxLoopVideoId = maxLoopVideoId,
            mostRewoundVideoId = mostRewoundVideoId,
            topTrackIds = trackPlays.entries.sortedByDescending { it.value }.take(20).map { it.key to it.value },
            topArtistIds = artistPlays.entries.sortedByDescending { it.value }.take(20).map { it.key to it.value },
            topAlbumIds = albumPlays.entries.sortedByDescending { it.value }.take(20).map { it.key to it.value },
            topGenres = genrePlays.entries.sortedByDescending { it.value }.take(10).map { it.key to it.value },
            topLanguages = languagePlays.entries.sortedByDescending { it.value }.take(10).map { it.key to it.value },
            seasons = seasons,
            topJamPartnerId = topJam?.key,
            topJamPartnerMs = topJam?.value ?: 0L,
            newArtistDiscoveries = newDiscoveries,
            averagePopularityLogTier = if (popTierWeightTotal > 0L) {
                popTierWeightedSum.toFloat() / popTierWeightTotal.toFloat()
            } else {
                null
            },
            playsByHour = hours.toList(),
        )
    }

    private fun aggregateMonth(
        yearMonth: String,
        records: List<TelemetryRecord>,
        catalog: Map<String, FrozenTrackSnapshot>,
        nowUtcMs: Long,
    ): MonthlyTelemetryRollup {
        var playCount = 0L
        var totalListenedMs = 0L
        var skipCount = 0L
        var bounceSkipCount = 0L
        var lyricsActiveMs = 0L
        var seekBackCount = 0
        var seekForwardCount = 0
        var maxLoopStreak = 0
        var maxLoopVideoId: String? = null
        var utilityExcludedPlays = 0L

        val activeDays = HashSet<String>()
        val hours = IntArray(24)
        val trackPlays = HashMap<String, Long>()
        val trackListenedMs = HashMap<String, Long>()
        val artistPlays = HashMap<String, Long>()
        val albumPlays = HashMap<String, Long>()
        val surfacePlays = HashMap<SourceSurface, Long>()
        val routePlays = HashMap<TelemetryOutputRoute, Long>()
        val platformPlays = HashMap<DevicePlatform, Long>()
        val jamPeerMs = HashMap<String, Long>()
        val interactionCounts = HashMap<InteractionKind, Long>()
        val sessionDurations = HashMap<String, Long>()
        val trackSeekBacks = HashMap<String, Int>()

        for (record in records) {
            when (record) {
                is WrappedInteractionEvent -> {
                    interactionCounts[record.kind] = (interactionCounts[record.kind] ?: 0L) + 1L
                }
                is WrappedPlaybackEvent -> {
                    val contentType = catalog[record.videoId]?.contentType ?: ContentType.MUSIC
                    if (contentType == ContentType.AMBIENT_UTILITY || contentType == ContentType.PODCAST) {
                        utilityExcludedPlays++
                        continue
                    }

                    if (!record.qualifiedForCore) {
                        skipCount++
                        if (record.outcome == PlayOutcome.BOUNCE_SKIP) {
                            bounceSkipCount++
                        }
                        continue
                    }

                    playCount++
                    totalListenedMs += record.listenedMs
                    lyricsActiveMs += record.lyricsActiveMs
                    seekBackCount += record.seekBackCount
                    seekForwardCount += record.seekForwardCount
                    if (record.seekBackCount > 0) {
                        trackSeekBacks[record.videoId] = (trackSeekBacks[record.videoId] ?: 0) + record.seekBackCount
                    }
                    if (record.consecutiveLoopIndex > maxLoopStreak) {
                        maxLoopStreak = record.consecutiveLoopIndex
                        maxLoopVideoId = record.videoId
                    }

                    val tz: TimeZone = UtcOffset(minutes = record.tzOffsetMin.toInt()).asTimeZone()
                    val localDt = Instant.fromEpochMilliseconds(record.utcMs).toLocalDateTime(tz)
                    activeDays += localDt.date.toString()
                    hours[localDt.hour]++

                    trackPlays[record.videoId] = (trackPlays[record.videoId] ?: 0L) + 1L
                    trackListenedMs[record.videoId] = (trackListenedMs[record.videoId] ?: 0L) + record.listenedMs

                    val artists = record.canonicalArtistIds.ifEmpty {
                        catalog[record.videoId]?.canonicalArtistIds.orEmpty()
                    }
                    artists.forEach { a ->
                        if (a.isNotBlank()) artistPlays[a] = (artistPlays[a] ?: 0L) + 1L
                    }
                    val album = record.albumBrowseId ?: catalog[record.videoId]?.albumId
                    if (!album.isNullOrBlank()) {
                        albumPlays[album] = (albumPlays[album] ?: 0L) + 1L
                    }

                    surfacePlays[record.sourceSurface] = (surfacePlays[record.sourceSurface] ?: 0L) + 1L
                    routePlays[record.outputRoute] = (routePlays[record.outputRoute] ?: 0L) + 1L
                    platformPlays[record.platform] = (platformPlays[record.platform] ?: 0L) + 1L

                    sessionDurations[record.sessionId] = (sessionDurations[record.sessionId] ?: 0L) + record.listenedMs
                    record.jamPeerIds.forEach { peer ->
                        if (peer.isNotBlank()) {
                            jamPeerMs[peer] = (jamPeerMs[peer] ?: 0L) + record.listenedMs
                        }
                    }
                }
            }
        }

        val mostRewound = trackSeekBacks.maxByOrNull { it.value }
        return MonthlyTelemetryRollup(
            yearMonth = yearMonth,
            sealedAtUtcMs = nowUtcMs,
            playCount = playCount,
            totalListenedMs = totalListenedMs,
            skipCount = skipCount,
            bounceSkipCount = bounceSkipCount,
            lyricsActiveMs = lyricsActiveMs,
            seekBackCount = seekBackCount,
            seekForwardCount = seekForwardCount,
            maxLoopStreak = maxLoopStreak,
            maxLoopVideoId = maxLoopVideoId,
            mostRewoundVideoId = mostRewound?.key,
            mostRewoundCount = mostRewound?.value ?: 0,
            activeDays = activeDays,
            playsByHour = hours.toList(),
            trackPlays = trackPlays,
            trackListenedMs = trackListenedMs,
            artistPlays = artistPlays,
            albumPlays = albumPlays,
            surfacePlays = surfacePlays,
            routePlays = routePlays,
            platformPlays = platformPlays,
            jamPeerMs = jamPeerMs,
            interactionCounts = interactionCounts,
            longestSessionMs = sessionDurations.values.maxOrNull() ?: 0L,
            utilityExcludedPlays = utilityExcludedPlays,
        )
    }

    companion object {
        const val ROLLUP_PREFIX = "telemetry-rollup-"

        fun computeLongestDayStreak(isoDates: Set<String>): Int {
            if (isoDates.isEmpty()) return 0
            val sorted = isoDates.mapNotNull { runCatching { LocalDate.parse(it) }.getOrNull() }.sorted()
            if (sorted.isEmpty()) return 0
            var best = 1
            var current = 1
            for (i in 1 until sorted.size) {
                if (sorted[i - 1].plus(DatePeriod(days = 1)) == sorted[i]) {
                    current++
                    if (current > best) best = current
                } else {
                    current = 1
                }
            }
            return best
        }
    }
}
