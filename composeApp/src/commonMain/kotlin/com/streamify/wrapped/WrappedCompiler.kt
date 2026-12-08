package com.streamify.wrapped

import com.maxrave.domain.data.model.analytics.AnalyticsPeriodStats
import com.maxrave.domain.data.model.analytics.ListeningFingerprint
import com.streamify.supabase.v5.PlaneBEventClient
import com.streamify.supabase.v5.RpcResult
import com.streamify.telemetry.FrozenTrackSnapshot
import com.streamify.telemetry.MonthlyTelemetryLedger
import com.streamify.telemetry.PlayOutcome
import com.streamify.telemetry.WrappedPlaybackEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.math.max
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/** Normalized external play record (Tier 2: YouTube Music history or Last.fm scrobble). */
data class ExternalTrackPlay(
    val source: WrappedSource,
    val videoId: String? = null,
    val title: String,
    val artistName: String,
    val albumId: String? = null,
    val albumTitle: String? = null,
    val thumbUrl: String? = null,
    val utcMs: Long,
    val tzOffsetMin: Short? = null,
)

/** Resolved metadata lookup hook for tracks/albums not yet present in [FrozenTrackSnapshot]. */
data class WrappedMetadataSnapshot(
    val title: String,
    val artistName: String,
    val artistIds: List<String> = emptyList(),
    val albumId: String? = null,
    val albumTitle: String? = null,
    val thumbUrl: String? = null,
    val releaseYear: Int? = null,
)

/**
 * Pure `commonMain` single-pass compiler producing an immutable [WrappedSnapshot].
 *
 * - Reads existing SQLite stats strictly read-only (zero Room schema changes or writes).
 * - Eliminates S19's 100-row cap by reading lossless [MonthlyTelemetryLedger] shards and
 *   keyset-paginated Supabase history (`pageSize = 1000`).
 * - Unions first-party Streamify events by `(deviceId, eventId)` so same-day multi-device plays
 *   are preserved, while applying per-`(canonicalTrackKey, localDay)` excess-count dedup only
 *   against external Tier 2 imports.
 */
@OptIn(ExperimentalTime::class)
class WrappedCompiler(
    private val ledger: MonthlyTelemetryLedger? = null,
    private val planeBClient: PlaneBEventClient? = null,
    private val cacheStore: WrappedCacheStore? = null,
) {
    suspend fun compile(
        year: Int,
        frozenCatalog: Map<String, FrozenTrackSnapshot> = emptyMap(),
        legacyStats: AnalyticsPeriodStats? = null,
        previousStats: AnalyticsPeriodStats? = null,
        previousTopArtistId: String? = null,
        externalPlays: List<ExternalTrackPlay> = emptyList(),
        localAlbumYears: Map<String, Int> = emptyMap(),
        trackMetadataFallback: suspend (String) -> WrappedMetadataSnapshot? = { null },
        resolveAlbumYear: (suspend (String) -> Int?)? = null,
    ): WrappedSnapshot = withContext(Dispatchers.Default) {
        val defaultTz = TimeZone.currentSystemDefault()
        val sources = linkedSetOf<WrappedSource>()

        // 1. Collect Tier 1 events (Local Telemetry + Supabase Cloud) deduplicated by eventId / fallback key.
        val dedupedTier1 = LinkedHashMap<String, Tier1Play>()

        if (ledger != null) {
            val months = buildMonthKeysForYear(year)
            for (ym in months) {
                val records = runCatching { ledger.readMonth(ym) }.getOrDefault(emptyList())
                for (record in records) {
                    if (record !is WrappedPlaybackEvent) continue
                    if (record.outcome == PlayOutcome.SCRUB_PASS || record.outcome == PlayOutcome.ERROR_ABORT) continue
                    val tz = offsetTimeZone(record.tzOffsetMin)
                    val ldt = Instant.fromEpochMilliseconds(record.utcMs).toLocalDateTime(tz)
                    if (ldt.year != year) continue
                    val key = record.eventId.ifBlank {
                        "${record.deviceId}|${record.videoId}|${record.utcMs / FALLBACK_DEDUP_BUCKET_MS}"
                    }
                    if (key !in dedupedTier1) {
                        dedupedTier1[key] = Tier1Play(
                            eventId = key,
                            deviceId = record.deviceId,
                            videoId = record.videoId,
                            utcMs = record.utcMs,
                            localDate = ldt.date,
                            localHour = ldt.hour,
                            listenedMs = record.listenedMs.coerceAtLeast(0L),
                            artistIds = record.canonicalArtistIds,
                            albumId = record.albumBrowseId,
                        )
                        sources += WrappedSource.LOCAL_TELEMETRY
                    }
                }
            }
        }

        val cloudPlays = loadAndSyncCloudPlays(year, defaultTz)
        for (cloud in cloudPlays) {
            val tz = if (cloud.tzOffsetMin != 0.toShort()) offsetTimeZone(cloud.tzOffsetMin) else defaultTz
            val ldt = Instant.fromEpochMilliseconds(cloud.utcMs).toLocalDateTime(tz)
            if (ldt.year != year) continue
            val key = cloud.eventId.ifBlank {
                "${cloud.deviceId}|${cloud.videoId}|${cloud.utcMs / FALLBACK_DEDUP_BUCKET_MS}"
            }
            if (key !in dedupedTier1) {
                dedupedTier1[key] = Tier1Play(
                    eventId = key,
                    deviceId = cloud.deviceId,
                    videoId = cloud.videoId,
                    utcMs = cloud.utcMs,
                    localDate = ldt.date,
                    localHour = ldt.hour,
                    listenedMs = cloud.listenedMs.coerceAtLeast(0L),
                    fallbackTitle = cloud.trackTitle,
                    fallbackArtist = cloud.artistName,
                    fallbackAlbum = cloud.albumTitle,
                    fallbackThumb = cloud.thumbUrl,
                )
                sources += WrappedSource.SUPABASE_CLOUD
            }
        }

        val tier1Plays = dedupedTier1.values.sortedBy { it.utcMs }

        // 2. Resolve track metadata (FrozenCatalogStore first, then fallback, then cloud payload).
        val trackMeta = HashMap<String, WrappedMetadataSnapshot>()
        for ((videoId, frozen) in frozenCatalog) {
            trackMeta[videoId] = WrappedMetadataSnapshot(
                title = frozen.title,
                artistName = frozen.artistNames.joinToString(", "),
                artistIds = frozen.canonicalArtistIds,
                albumId = frozen.albumId,
                albumTitle = frozen.albumTitle,
                thumbUrl = frozen.thumbUrl,
                releaseYear = frozen.releaseYear?.takeIf { it in MIN_VALID_YEAR..year },
            )
        }
        val missingVideoIds = tier1Plays.map { it.videoId }.distinct().filter { it !in trackMeta }
        for (videoId in missingVideoIds) {
            val resolved = runCatching { trackMetadataFallback(videoId) }.getOrNull()
            if (resolved != null) {
                trackMeta[videoId] = resolved
            }
        }

        // 3. Build canonical track index for Tier 2 bridging & aggregate Tier 1 plays.
        val trackAccumulators = LinkedHashMap<String, MutableTrackAcc>()
        val normPairToVideoId = HashMap<String, String>()
        val streamifyDayCounts = HashMap<Pair<String, LocalDate>, Int>()
        val dailyTotalCounts = HashMap<LocalDate, Int>()
        val dailyTopTrackCounts = HashMap<LocalDate, MutableMap<String, Int>>()
        val playsByHour = IntArray(24)

        for (play in tier1Plays) {
            val meta = trackMeta[play.videoId]
            val title = meta?.title?.takeIf { it.isNotBlank() }
                ?: play.fallbackTitle?.takeIf { it.isNotBlank() }
                ?: play.videoId
            val artistName = meta?.artistName?.takeIf { it.isNotBlank() }
                ?: play.fallbackArtist?.takeIf { it.isNotBlank() }
                ?: ""
            val canonicalKey = play.videoId
            if (artistName.isNotBlank() && title.isNotBlank()) {
                val pairKey = normalizePairKey(artistName, title)
                if (pairKey !in normPairToVideoId) {
                    normPairToVideoId[pairKey] = canonicalKey
                }
            }

            val acc = trackAccumulators.getOrPut(canonicalKey) {
                MutableTrackAcc(
                    canonicalKey = canonicalKey,
                    videoId = play.videoId,
                    title = title,
                    artistName = artistName,
                    artistIds = meta?.artistIds?.takeIf { it.isNotEmpty() } ?: play.artistIds,
                    albumId = meta?.albumId ?: play.albumId,
                    albumTitle = meta?.albumTitle ?: play.fallbackAlbum,
                    thumbUrl = meta?.thumbUrl ?: play.fallbackThumb,
                    releaseYear = meta?.releaseYear,
                )
            }
            acc.measuredPlayCount += 1
            acc.measuredPlayTimeMs += play.listenedMs

            val dayKey = canonicalKey to play.localDate
            streamifyDayCounts[dayKey] = (streamifyDayCounts[dayKey] ?: 0) + 1
            dailyTotalCounts[play.localDate] = (dailyTotalCounts[play.localDate] ?: 0) + 1
            val perDayTracks = dailyTopTrackCounts.getOrPut(play.localDate) { HashMap() }
            perDayTracks[canonicalKey] = (perDayTracks[canonicalKey] ?: 0) + 1
            if (play.localHour in 0..23) playsByHour[play.localHour] += 1
        }

        // 4. Tier 2 merge: YTM History + Last.fm excess-count envelope per (canonicalTrackKey, localDay).
        if (externalPlays.isNotEmpty()) {
            // Pre-register external videoIds by normalized (artist, title) so Last.fm scrobbles bridge
            // to YTM videoIds even when Tier 1 has 0 local plays for that track.
            for (ext in externalPlays) {
                val vid = ext.videoId?.takeIf { it.isNotBlank() } ?: continue
                if (ext.artistName.isNotBlank() && ext.title.isNotBlank()) {
                    val pairKey = normalizePairKey(ext.artistName, ext.title)
                    if (pairKey !in normPairToVideoId) {
                        normPairToVideoId[pairKey] = vid
                    }
                }
            }
            val extGrouped = HashMap<Pair<String, LocalDate>, MutableExternalDayBucket>()
            for (ext in externalPlays) {
                val tz = ext.tzOffsetMin?.let { offsetTimeZone(it) } ?: defaultTz
                val ldt = Instant.fromEpochMilliseconds(ext.utcMs).toLocalDateTime(tz)
                if (ldt.year != year) continue

                val bridgedKey = when {
                    !ext.videoId.isNullOrBlank() && ext.videoId in trackAccumulators -> ext.videoId
                    !ext.videoId.isNullOrBlank() && ext.videoId in trackMeta -> ext.videoId
                    else -> normPairToVideoId[normalizePairKey(ext.artistName, ext.title)]
                        ?: ext.videoId?.takeIf { it.isNotBlank() }
                        ?: "ext:${normalizePairKey(ext.artistName, ext.title)}"
                }

                val bucket = extGrouped.getOrPut(bridgedKey to ldt.date) {
                    MutableExternalDayBucket(sample = ext, localHour = ldt.hour)
                }
                when (ext.source) {
                    WrappedSource.YOUTUBE_MUSIC_HISTORY -> bucket.ytmCount++
                    WrappedSource.LAST_FM -> bucket.lastFmCount++
                    else -> bucket.otherCount++
                }
                sources += ext.source
            }

            for ((keyAndDay, bucket) in extGrouped) {
                val (canonicalKey, localDate) = keyAndDay
                val externalMax = max(max(bucket.ytmCount, bucket.lastFmCount), bucket.otherCount)
                val streamifyCount = streamifyDayCounts[keyAndDay] ?: 0
                val excess = (externalMax - streamifyCount).coerceAtLeast(0)
                if (excess <= 0) continue

                val ext = bucket.sample
                val meta = ext.videoId?.let { trackMeta[it] }
                val acc = trackAccumulators.getOrPut(canonicalKey) {
                    MutableTrackAcc(
                        canonicalKey = canonicalKey,
                        videoId = ext.videoId,
                        title = meta?.title ?: ext.title,
                        artistName = meta?.artistName?.takeIf { it.isNotBlank() } ?: ext.artistName,
                        artistIds = meta?.artistIds.orEmpty(),
                        albumId = meta?.albumId ?: ext.albumId,
                        albumTitle = meta?.albumTitle ?: ext.albumTitle,
                        thumbUrl = meta?.thumbUrl ?: ext.thumbUrl,
                        releaseYear = meta?.releaseYear,
                    )
                }
                acc.unmeasuredPlayCount += excess
                dailyTotalCounts[localDate] = (dailyTotalCounts[localDate] ?: 0) + excess
                val perDayTracks = dailyTopTrackCounts.getOrPut(localDate) { HashMap() }
                perDayTracks[canonicalKey] = (perDayTracks[canonicalKey] ?: 0) + excess
                if (bucket.localHour in 0..23) playsByHour[bucket.localHour] += excess
            }
        }

        // 5. Legacy pre-spine SQLite compatibility envelope (read-only, zero double-counting).
        val tier1MeasuredCount = tier1Plays.size
        val tier1MeasuredMs = tier1Plays.sumOf { it.listenedMs }
        val legacyPlayGap = if (legacyStats != null && legacyStats.plays > tier1MeasuredCount) {
            (legacyStats.plays - tier1MeasuredCount).toInt().coerceAtLeast(0)
        } else {
            0
        }
        val legacyTimeGapMs = if (legacyStats != null && legacyStats.listenedSeconds * 1000L > tier1MeasuredMs) {
            (legacyStats.listenedSeconds * 1000L - tier1MeasuredMs).coerceAtLeast(0L)
        } else {
            0L
        }
        if (legacyPlayGap > 0) {
            sources += WrappedSource.LOCAL_LEGACY_DB
        }

        val totalMeasuredPlayCount = tier1MeasuredCount + legacyPlayGap
        val totalUnmeasuredPlayCount = trackAccumulators.values.sumOf { it.unmeasuredPlayCount }
        val totalPlayCount = totalMeasuredPlayCount + totalUnmeasuredPlayCount
        val totalMeasuredTimeMs = tier1MeasuredMs + legacyTimeGapMs

        // 6. Concurrent album-year backfill (max 15 undated albums, Semaphore(3)) when coverage < 0.50f.
        val cachedAlbumYears = cacheStore?.readAlbumYears().orEmpty()
        val combinedAlbumYears = HashMap<String, Int>(localAlbumYears.size + cachedAlbumYears.size).apply {
            putAll(cachedAlbumYears)
            putAll(localAlbumYears)
        }

        fun trackReleaseYear(acc: MutableTrackAcc): Int? {
            return acc.releaseYear?.takeIf { it in MIN_VALID_YEAR..year }
                ?: acc.albumId?.let { combinedAlbumYears[it] }?.takeIf { it in MIN_VALID_YEAR..year }
        }

        val totalWeight = trackAccumulators.values.sumOf { trackWeight(it) }
        val initialDatedWeight = trackAccumulators.values.sumOf {
            if (trackReleaseYear(it) != null) trackWeight(it) else 0L
        }
        val initialCoverage = if (totalWeight > 0L) initialDatedWeight.toFloat() / totalWeight.toFloat() else 0f

        if (initialCoverage < BACKFILL_TARGET_COVERAGE && resolveAlbumYear != null && totalWeight > 0L) {
            val undatedAlbums = trackAccumulators.values
                .asSequence()
                .filter { trackReleaseYear(it) == null && !it.albumId.isNullOrBlank() }
                .groupBy { it.albumId!! }
                .mapValues { (_, list) -> list.sumOf { trackWeight(it) } }
                .entries
                .sortedByDescending { it.value }
                .take(MAX_ALBUM_YEAR_BACKFILL)
                .map { it.key }

            if (undatedAlbums.isNotEmpty()) {
                val semaphore = Semaphore(MAX_CONCURRENT_ALBUM_LOOKUPS)
                val resolved = coroutineScope {
                    undatedAlbums.map { albumId ->
                        async {
                            semaphore.withPermit {
                                val yr = try {
                                    withTimeoutOrNull(ALBUM_LOOKUP_TIMEOUT_MS) { resolveAlbumYear(albumId) }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    null
                                }
                                yr?.takeIf { it in MIN_VALID_YEAR..year }?.let { albumId to it }
                            }
                        }
                    }.awaitAll().filterNotNull().toMap()
                }
                if (resolved.isNotEmpty()) {
                    combinedAlbumYears.putAll(resolved)
                    cacheStore?.mergeAlbumYears(resolved)
                }
            }
        }

        // 7. Compute DecadeBreakdown (>= 0.35f floor after backfill).
        val decadePlaysMap = HashMap<Int, Int>()
        var datedPlaysCount = 0
        var datedWeightAfter = 0L
        var releaseYearWeightedSum = 0L
        for (acc in trackAccumulators.values) {
            val yr = trackReleaseYear(acc) ?: continue
            datedWeightAfter += trackWeight(acc)
            val plays = acc.totalPlayCount
            datedPlaysCount += plays
            releaseYearWeightedSum += yr.toLong() * plays.toLong()
            val decade = (yr / 10) * 10
            decadePlaysMap[decade] = (decadePlaysMap[decade] ?: 0) + plays
        }
        val averageReleaseYear =
            if (datedPlaysCount > 0 && releaseYearWeightedSum > 0L) {
                (releaseYearWeightedSum / datedPlaysCount.toLong()).toInt()
            } else {
                null
            }
        val datedCoverage = when {
            totalWeight > 0L -> (datedWeightAfter.toFloat() / totalWeight.toFloat()).coerceIn(0f, 1f)
            legacyStats != null && legacyStats.plays > 0L -> (legacyStats.datedPlays / legacyStats.plays.toFloat()).coerceIn(0f, 1f)
            else -> 0f
        }
        val decades: DecadeBreakdown? = when {
            datedCoverage >= DECADE_COVERAGE_FLOOR && datedPlaysCount > 0 -> {
                DecadeBreakdown(
                    coverage = datedCoverage,
                    datedPlays = datedPlaysCount,
                    shares = decadePlaysMap.entries
                        .sortedByDescending { it.value }
                        .map { (decade, plays) ->
                            WrappedDecadeStat(
                                decade = decade,
                                plays = plays,
                                share = plays.toFloat() / datedPlaysCount.toFloat(),
                            )
                        },
                )
            }
            datedCoverage >= DECADE_COVERAGE_FLOOR && legacyStats != null && legacyStats.datedPlays > 0 -> {
                DecadeBreakdown(
                    coverage = datedCoverage,
                    datedPlays = legacyStats.datedPlays,
                    shares = legacyStats.decades
                        .sortedByDescending { it.plays }
                        .map { d ->
                            WrappedDecadeStat(
                                decade = d.decade,
                                plays = d.plays,
                                share = d.plays.toFloat() / legacyStats.datedPlays.toFloat(),
                            )
                        },
                )
            }
            else -> null
        }

        // 8. Deterministic Ranking (MEASURED_TIME primary, COUNT_FALLBACK when 0 ms measured).
        val rankingMode = if (totalMeasuredTimeMs > 0L) {
            WrappedRankingMode.MEASURED_TIME
        } else {
            WrappedRankingMode.COUNT_FALLBACK
        }

        val trackComparator = if (rankingMode == WrappedRankingMode.MEASURED_TIME) {
            compareByDescending<MutableTrackAcc> { it.measuredPlayTimeMs }
                .thenByDescending { it.totalPlayCount }
                .thenBy { it.canonicalKey }
        } else {
            compareByDescending<MutableTrackAcc> { it.totalPlayCount }
                .thenBy { it.canonicalKey }
        }

        val sortedTracks = trackAccumulators.values.sortedWith(trackComparator)
        val topSongs = sortedTracks.take(TOP_SONGS_LIMIT).mapIndexed { idx, acc ->
            WrappedTrackStat(
                rank = idx + 1,
                canonicalKey = acc.canonicalKey,
                videoId = acc.videoId,
                title = acc.title,
                artistName = acc.artistName,
                artistIds = acc.artistIds,
                albumId = acc.albumId,
                albumTitle = acc.albumTitle,
                thumbUrl = acc.thumbUrl,
                releaseYear = trackReleaseYear(acc),
                measuredPlayCount = acc.measuredPlayCount,
                unmeasuredPlayCount = acc.unmeasuredPlayCount,
                measuredPlayTimeMs = acc.measuredPlayTimeMs,
            )
        }

        // Artists aggregation (up to 12 for Artist Mix chapter).
        val artistAccMap = LinkedHashMap<String, MutableArtistAcc>()
        for (acc in trackAccumulators.values) {
            val artistKey = acc.artistIds.firstOrNull()?.takeIf { it.isNotBlank() }
                ?: acc.artistName.trim().lowercase().takeIf { it.isNotBlank() }
                ?: continue
            val artistAcc = artistAccMap.getOrPut(artistKey) {
                MutableArtistAcc(
                    canonicalKey = artistKey,
                    channelId = acc.artistIds.firstOrNull(),
                    name = acc.artistName.ifBlank { artistKey },
                    thumbUrl = acc.thumbUrl,
                )
            }
            artistAcc.measuredPlayCount += acc.measuredPlayCount
            artistAcc.unmeasuredPlayCount += acc.unmeasuredPlayCount
            artistAcc.measuredPlayTimeMs += acc.measuredPlayTimeMs
        }
        val artistComparator = if (rankingMode == WrappedRankingMode.MEASURED_TIME) {
            compareByDescending<MutableArtistAcc> { it.measuredPlayTimeMs }
                .thenByDescending { it.totalPlayCount }
                .thenBy { it.canonicalKey }
        } else {
            compareByDescending<MutableArtistAcc> { it.totalPlayCount }
                .thenBy { it.canonicalKey }
        }
        val sortedArtists = artistAccMap.values.sortedWith(artistComparator)
        val topArtists = sortedArtists.take(TOP_ARTISTS_LIMIT).mapIndexed { idx, a ->
            WrappedArtistStat(
                rank = idx + 1,
                canonicalKey = a.canonicalKey,
                channelId = a.channelId,
                name = a.name,
                thumbUrl = a.thumbUrl,
                measuredPlayCount = a.measuredPlayCount,
                unmeasuredPlayCount = a.unmeasuredPlayCount,
                measuredPlayTimeMs = a.measuredPlayTimeMs,
            )
        }

        // Albums aggregation.
        val albumAccMap = LinkedHashMap<String, MutableAlbumAcc>()
        for (acc in trackAccumulators.values) {
            val albumKey = acc.albumId?.takeIf { it.isNotBlank() }
                ?: acc.albumTitle?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
                ?: continue
            val albumAcc = albumAccMap.getOrPut(albumKey) {
                MutableAlbumAcc(
                    albumId = acc.albumId,
                    title = acc.albumTitle?.takeIf { it.isNotBlank() } ?: albumKey,
                    artistName = acc.artistName,
                    thumbUrl = acc.thumbUrl,
                    releaseYear = trackReleaseYear(acc),
                )
            }
            albumAcc.measuredPlayCount += acc.measuredPlayCount
            albumAcc.unmeasuredPlayCount += acc.unmeasuredPlayCount
            albumAcc.measuredPlayTimeMs += acc.measuredPlayTimeMs
        }
        val albumComparator = if (rankingMode == WrappedRankingMode.MEASURED_TIME) {
            compareByDescending<MutableAlbumAcc> { it.measuredPlayTimeMs }
                .thenByDescending { it.totalPlayCount }
                .thenBy { it.title }
        } else {
            compareByDescending<MutableAlbumAcc> { it.totalPlayCount }
                .thenBy { it.title }
        }
        val sortedAlbums = albumAccMap.values.sortedWith(albumComparator)
        val topAlbums = sortedAlbums.take(TOP_ALBUMS_LIMIT).mapIndexed { idx, al ->
            WrappedAlbumStat(
                rank = idx + 1,
                albumId = al.albumId,
                title = al.title,
                artistName = al.artistName,
                thumbUrl = al.thumbUrl,
                releaseYear = al.releaseYear,
                measuredPlayCount = al.measuredPlayCount,
                unmeasuredPlayCount = al.unmeasuredPlayCount,
                measuredPlayTimeMs = al.measuredPlayTimeMs,
            )
        }

        // 9. Listening patterns (15-min longest session, day streak, peak hour, biggest day).
        val patterns = computePatterns(
            tier1Plays = tier1Plays,
            dailyTotalCounts = dailyTotalCounts,
            dailyTopTrackCounts = dailyTopTrackCounts,
            trackAccumulators = trackAccumulators,
            playsByHour = playsByHour,
            totalPlayCount = totalPlayCount,
            legacyStats = legacyStats,
        )

        // 10. Progressive Eligibility Tier.
        val activeDays = patterns.activeDays
        val tier = when {
            totalPlayCount == 0 -> WrappedEligibilityTier.EMPTY
            activeDays >= FULL_ACTIVE_DAYS -> WrappedEligibilityTier.FULL
            activeDays >= STANDARD_ACTIVE_DAYS || totalPlayCount >= STANDARD_PLAYS_THRESHOLD -> WrappedEligibilityTier.STANDARD
            else -> WrappedEligibilityTier.MINI
        }

        val topArtistStreakYears = if (
            tier == WrappedEligibilityTier.FULL &&
            previousTopArtistId != null &&
            topArtists.firstOrNull()?.channelId == previousTopArtistId
        ) {
            2
        } else {
            1
        }

        val fingerprint = legacyStats?.fingerprint?.takeIf { !legacyStats.isEmpty }
        val previousFingerprint = previousStats?.fingerprint?.takeIf { !previousStats.isEmpty }

        // 11. Chapters & Soundtrack Cues.
        val chapters = buildChapters(
            tier = tier,
            totalMeasuredTimeMs = totalMeasuredTimeMs,
            topSongs = topSongs,
            topArtists = topArtists,
            topAlbums = topAlbums,
            patterns = patterns,
            fingerprint = fingerprint,
            decades = decades,
        )
        val soundtrackPlan = buildSoundtrackPlan(chapters, topSongs)

        val timedPct = if (totalPlayCount > 0) ((totalMeasuredPlayCount * 100f) / totalPlayCount).toInt().coerceIn(0, 100) else 0
        val coverage = DataCoverageDisclosure(
            activeSources = sources,
            measuredPlayCount = totalMeasuredPlayCount,
            unmeasuredPlayCount = totalUnmeasuredPlayCount,
            measuredDurationMs = totalMeasuredTimeMs,
            datedTrackCoverage = datedCoverage,
            rankingMode = rankingMode,
            compactBadgeText = buildCoverageBadge(sources, timedPct, year),
        )

        WrappedSnapshot(
            year = year,
            tier = tier,
            coverage = coverage,
            totalPlayCount = totalPlayCount,
            totalMeasuredTimeMs = totalMeasuredTimeMs,
            distinctTracks = max(trackAccumulators.size, legacyStats?.distinctTracks ?: 0),
            distinctArtists = max(artistAccMap.size, legacyStats?.distinctArtists ?: 0),
            distinctAlbums = max(albumAccMap.size, legacyStats?.distinctAlbums ?: 0),
            topSongs = topSongs,
            topArtists = topArtists,
            topAlbums = topAlbums,
            topArtistStreakYears = topArtistStreakYears,
            fingerprint = fingerprint,
            previousFingerprint = previousFingerprint,
            decades = decades,
            patterns = patterns,
            chapters = chapters,
            soundtrackPlan = soundtrackPlan,
            averageReleaseYear = if (datedCoverage >= DECADE_COVERAGE_FLOOR) averageReleaseYear else null,
        )
    }

    private suspend fun loadAndSyncCloudPlays(
        year: Int,
        defaultTz: TimeZone,
    ): List<CachedCloudPlay> {
        val existingCache = cacheStore?.readCloudYear(year)
        if (planeBClient == null) return existingCache?.events.orEmpty()

        val cachedEvents = existingCache?.events.orEmpty()
        val seenIds = cachedEvents.mapTo(HashSet(cachedEvents.size + 64)) { it.eventId }
        val merged = cachedEvents.toMutableList()
        var cursorPlayedAt = existingCache?.cursorPlayedAt
        var cursorEventId = existingCache?.cursorEventId
        val sinceIso = "${year - 1}-12-31T00:00:00Z"
        var fetchedAny = false

        var page = 0
        while (page < MAX_CLOUD_PAGES) {
            page++
            val res = try {
                planeBClient.fetchListeningHistory(
                    cursorPlayedAt = cursorPlayedAt,
                    cursorEventId = cursorEventId,
                    limit = CLOUD_PAGE_SIZE,
                    since = sinceIso,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                break
            }
            if (res !is RpcResult.Ok) break
            val items = res.data.items
            if (items.isEmpty()) break

            for (item in items) {
                val utcMs = runCatching { Instant.parse(item.playedAt).toEpochMilliseconds() }.getOrNull() ?: continue
                val ldt = Instant.fromEpochMilliseconds(utcMs).toLocalDateTime(defaultTz)
                if (ldt.year != year) continue
                if (seenIds.add(item.clientEventId)) {
                    merged += CachedCloudPlay(
                        eventId = item.clientEventId,
                        deviceId = "cloud",
                        videoId = item.trackId,
                        utcMs = utcMs,
                        tzOffsetMin = 0,
                        listenedMs = item.listenedDurationSec.toLong().coerceAtLeast(0L) * 1000L,
                        durationMs = (item.trackDurationSec ?: 0).toLong().coerceAtLeast(0L) * 1000L,
                        trackTitle = item.trackTitle,
                        artistName = item.artistName,
                        albumTitle = item.albumName,
                        thumbUrl = item.artworkUrl,
                    )
                    fetchedAny = true
                }
            }

            val next = res.data.nextCursor
            if (!res.data.hasMore || next == null) {
                if (next != null) {
                    cursorPlayedAt = next.playedAt
                    cursorEventId = next.clientEventId
                }
                break
            }
            cursorPlayedAt = next.playedAt
            cursorEventId = next.clientEventId
        }

        if (fetchedAny && cacheStore != null) {
            cacheStore.writeCloudYear(
                WrappedCloudYearCache(
                    year = year,
                    cursorPlayedAt = cursorPlayedAt,
                    cursorEventId = cursorEventId,
                    events = merged,
                ),
            )
        }
        return merged
    }

    private fun computePatterns(
        tier1Plays: List<Tier1Play>,
        dailyTotalCounts: Map<LocalDate, Int>,
        dailyTopTrackCounts: Map<LocalDate, Map<String, Int>>,
        trackAccumulators: Map<String, MutableTrackAcc>,
        playsByHour: IntArray,
        totalPlayCount: Int,
        legacyStats: AnalyticsPeriodStats?,
    ): ListeningPatterns {
        // Longest marathon session (15-min pause boundary).
        var bestSessionMs = 0L
        var bestSessionDate: LocalDate? = null
        var bestSessionTracks = 0

        var curSessionMs = 0L
        var curSessionDate: LocalDate? = null
        var curSessionTracks = 0
        var prevEndMs: Long? = null

        for (play in tier1Plays) {
            if (play.listenedMs <= 0L) continue
            val playStartMs = play.utcMs - play.listenedMs
            if (prevEndMs == null || playStartMs - prevEndMs > SESSION_GAP_MS) {
                curSessionMs = play.listenedMs
                curSessionDate = play.localDate
                curSessionTracks = 1
            } else {
                curSessionMs += play.listenedMs
                curSessionTracks += 1
            }
            prevEndMs = play.utcMs
            if (curSessionMs > bestSessionMs) {
                bestSessionMs = curSessionMs
                bestSessionDate = curSessionDate
                bestSessionTracks = curSessionTracks
            }
        }

        // Longest consecutive day streak.
        val sortedDays = dailyTotalCounts.entries.filter { it.value > 0 }.map { it.key }.sorted()
        var bestStreak = 0
        var curStreak = 0
        var curStartDay: LocalDate? = null
        var bestStartDay: LocalDate? = null
        var bestEndDay: LocalDate? = null
        var prevEpochDay: Long? = null
        for (day in sortedDays) {
            val epochDay = day.toEpochDays()
            if (prevEpochDay != null && epochDay == prevEpochDay + 1L) {
                curStreak += 1
            } else {
                curStreak = 1
                curStartDay = day
            }
            if (curStreak > bestStreak) {
                bestStreak = curStreak
                bestStartDay = curStartDay
                bestEndDay = day
            }
            prevEpochDay = epochDay
        }

        val activeDays = max(sortedDays.size, legacyStats?.activeDays ?: 0)
        val busiestEntry = dailyTotalCounts.maxByOrNull { it.value }
        val busiestDay = busiestEntry?.key ?: legacyStats?.busiestDay
        val busiestDayPlays = busiestEntry?.value ?: legacyStats?.busiestDayPlays ?: 0

        val dayTopPair = busiestDay?.let { day ->
            dailyTopTrackCounts[day]?.maxByOrNull { it.value }
        }
        val dayTopTrack = dayTopPair?.key?.let { trackAccumulators[it] }

        val hourList = if (playsByHour.sum() > 0) {
            playsByHour.toList()
        } else {
            legacyStats?.playsByHour ?: List(24) { 0 }
        }
        val hourTotal = hourList.sum()
        val peakHour = hourList.indices.maxByOrNull { hourList[it] } ?: 0
        val peakHourShare = if (hourTotal > 0) hourList[peakHour].toFloat() / hourTotal.toFloat() else 0f
        val playsPerActiveDay = if (activeDays > 0) totalPlayCount / activeDays else 0

        return ListeningPatterns(
            longestSessionMs = bestSessionMs,
            longestSessionDate = bestSessionDate,
            longestSessionTrackCount = bestSessionTracks,
            longestDayStreak = bestStreak,
            peakHourLocal = peakHour,
            peakHourShare = peakHourShare,
            activeDays = activeDays,
            playsByHour = hourList,
            busiestDay = busiestDay,
            busiestDayPlays = busiestDayPlays,
            playsPerActiveDay = playsPerActiveDay,
            biggestDayTopTrackId = dayTopTrack?.videoId,
            biggestDayTopTrackTitle = dayTopTrack?.title,
            biggestDayTopTrackPlays = dayTopPair?.value ?: 0,
            playsByDay = dailyTotalCounts.filterValues { it > 0 },
            streakStartDate = bestStartDay,
            streakEndDate = bestEndDay,
        )
    }

    private fun buildChapters(
        tier: WrappedEligibilityTier,
        totalMeasuredTimeMs: Long,
        topSongs: List<WrappedTrackStat>,
        topArtists: List<WrappedArtistStat>,
        topAlbums: List<WrappedAlbumStat>,
        patterns: ListeningPatterns,
        fingerprint: ListeningFingerprint?,
        decades: DecadeBreakdown?,
    ): List<WrappedChapterKind> {
        if (tier == WrappedEligibilityTier.EMPTY) return emptyList()
        return buildList {
            add(WrappedChapterKind.OPENING)
            if (totalMeasuredTimeMs > 0L) add(WrappedChapterKind.MINUTES)
            if (topSongs.isNotEmpty()) add(WrappedChapterKind.TOP_TRACKS)
            if (tier != WrappedEligibilityTier.MINI &&
                (patterns.longestSessionMs > 0L || patterns.longestDayStreak > 1)
            ) {
                add(WrappedChapterKind.PATTERNS)
            }
            if (topArtists.isNotEmpty()) add(WrappedChapterKind.TOP_ARTISTS)
            if (tier != WrappedEligibilityTier.MINI && topArtists.size >= 4) {
                add(WrappedChapterKind.ARTIST_MIX)
            }
            if (tier != WrappedEligibilityTier.MINI && topAlbums.isNotEmpty()) {
                add(WrappedChapterKind.TOP_ALBUMS)
            }
            if (tier != WrappedEligibilityTier.MINI && patterns.playsByHour.any { it > 0 }) {
                add(WrappedChapterKind.CLOCK)
            }
            if (tier != WrappedEligibilityTier.MINI && patterns.busiestDay != null) {
                add(WrappedChapterKind.BIGGEST_DAY)
            }
            if (tier == WrappedEligibilityTier.FULL && fingerprint != null) {
                add(WrappedChapterKind.TYPE)
            }
            if (tier != WrappedEligibilityTier.MINI && decades != null && decades.shares.isNotEmpty()) {
                add(WrappedChapterKind.DECADES)
            }
            add(WrappedChapterKind.SHARE)
        }
    }

    private fun buildSoundtrackPlan(
        chapters: List<WrappedChapterKind>,
        topSongs: List<WrappedTrackStat>,
    ): Map<String, WrappedAudioCue> {
        val playable = topSongs.mapNotNull { track ->
            track.videoId?.takeIf { it.isNotBlank() }?.let { vid -> vid to track }
        }
        if (playable.isEmpty()) return emptyMap()

        val plan = LinkedHashMap<String, WrappedAudioCue>()
        chapters.forEachIndexed { idx, chapter ->
            val chosen = when (chapter) {
                WrappedChapterKind.TOP_TRACKS, WrappedChapterKind.SHARE -> playable.first().first
                else -> playable[idx % playable.size].first
            }
            plan[chapter.name] = WrappedAudioCue(
                chapterId = chapter.name,
                videoId = chosen,
            )
        }
        return plan
    }

    private fun buildCoverageBadge(
        sources: Set<WrappedSource>,
        timedPct: Int,
        year: Int,
    ): String {
        val sourceLabels = buildList {
            if (WrappedSource.LOCAL_TELEMETRY in sources || WrappedSource.LOCAL_LEGACY_DB in sources) {
                add("Streamify")
            }
            if (WrappedSource.SUPABASE_CLOUD in sources) add("Cloud")
            if (WrappedSource.YOUTUBE_MUSIC_HISTORY in sources) add("YT Music")
            if (WrappedSource.LAST_FM in sources) add("Last.fm")
        }
        val joined = if (sourceLabels.isEmpty()) "Streamify" else sourceLabels.joinToString(" + ")
        return "$joined • $timedPct% timed • $year"
    }

    private fun buildMonthKeysForYear(year: Int): List<String> = buildList(14) {
        add("${year - 1}-12")
        for (m in 1..12) {
            add("$year-${m.toString().padStart(2, '0')}")
        }
        add("${year + 1}-01")
    }

    private fun offsetTimeZone(offsetMin: Short): TimeZone =
        UtcOffset(minutes = offsetMin.toInt()).asTimeZone()

    private fun trackWeight(acc: MutableTrackAcc): Long =
        if (acc.measuredPlayTimeMs > 0L) acc.measuredPlayTimeMs else acc.totalPlayCount.toLong() * 60_000L

    private fun normalizePairKey(artist: String, title: String): String =
        "${normalizeToken(artist)}|${normalizeToken(title)}"

    private fun normalizeToken(raw: String): String =
        raw.lowercase()
            .replace(FEATURE_SUFFIX_REGEX, " ")
            .replace(VERSION_TAG_REGEX, " ")
            .replace(NON_ALNUM_REGEX, " ")
            .trim()
            .replace(WHITESPACE_REGEX, " ")

    private data class Tier1Play(
        val eventId: String,
        val deviceId: String,
        val videoId: String,
        val utcMs: Long,
        val localDate: LocalDate,
        val localHour: Int,
        val listenedMs: Long,
        val artistIds: List<String> = emptyList(),
        val albumId: String? = null,
        val fallbackTitle: String? = null,
        val fallbackArtist: String? = null,
        val fallbackAlbum: String? = null,
        val fallbackThumb: String? = null,
    )

    private data class MutableTrackAcc(
        val canonicalKey: String,
        val videoId: String?,
        val title: String,
        val artistName: String,
        val artistIds: List<String>,
        val albumId: String?,
        val albumTitle: String?,
        val thumbUrl: String?,
        val releaseYear: Int?,
        var measuredPlayCount: Int = 0,
        var unmeasuredPlayCount: Int = 0,
        var measuredPlayTimeMs: Long = 0L,
    ) {
        val totalPlayCount: Int get() = measuredPlayCount + unmeasuredPlayCount
    }

    private data class MutableArtistAcc(
        val canonicalKey: String,
        val channelId: String?,
        val name: String,
        val thumbUrl: String?,
        var measuredPlayCount: Int = 0,
        var unmeasuredPlayCount: Int = 0,
        var measuredPlayTimeMs: Long = 0L,
    ) {
        val totalPlayCount: Int get() = measuredPlayCount + unmeasuredPlayCount
    }

    private data class MutableAlbumAcc(
        val albumId: String?,
        val title: String,
        val artistName: String,
        val thumbUrl: String?,
        val releaseYear: Int?,
        var measuredPlayCount: Int = 0,
        var unmeasuredPlayCount: Int = 0,
        var measuredPlayTimeMs: Long = 0L,
    ) {
        val totalPlayCount: Int get() = measuredPlayCount + unmeasuredPlayCount
    }

    private data class MutableExternalDayBucket(
        val sample: ExternalTrackPlay,
        val localHour: Int,
        var ytmCount: Int = 0,
        var lastFmCount: Int = 0,
        var otherCount: Int = 0,
    )

    companion object {
        const val CLOUD_PAGE_SIZE = 1000
        const val MAX_CLOUD_PAGES = 50
        const val SESSION_GAP_MS = 15L * 60_000L
        const val FALLBACK_DEDUP_BUCKET_MS = 5_000L
        const val MIN_VALID_YEAR = 1920
        const val BACKFILL_TARGET_COVERAGE = 0.50f
        const val DECADE_COVERAGE_FLOOR = 0.35f
        const val MAX_ALBUM_YEAR_BACKFILL = 15
        const val MAX_CONCURRENT_ALBUM_LOOKUPS = 3
        const val ALBUM_LOOKUP_TIMEOUT_MS = 4_000L
        const val STANDARD_ACTIVE_DAYS = 5
        const val STANDARD_PLAYS_THRESHOLD = 25
        const val FULL_ACTIVE_DAYS = 30
        const val TOP_SONGS_LIMIT = 10
        const val TOP_ARTISTS_LIMIT = 12
        const val TOP_ALBUMS_LIMIT = 5

        private val FEATURE_SUFFIX_REGEX = Regex("\\s*[\\[(](feat\\.?|ft\\.?|with)\\s+[^\\])]+[\\])]")
        private val VERSION_TAG_REGEX = Regex("\\s*[\\[(][^\\])]*remaster[^\\])]*[\\])]")
        private val NON_ALNUM_REGEX = Regex("[^a-z0-9\\s]")
        private val WHITESPACE_REGEX = Regex("\\s+")
    }
}
