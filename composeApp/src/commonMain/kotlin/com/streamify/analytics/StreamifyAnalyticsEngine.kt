package com.streamify.analytics

import com.maxrave.domain.data.entities.AlbumEntity
import com.maxrave.domain.data.entities.ArtistEntity
import com.maxrave.domain.data.entities.SongEntity
import com.maxrave.domain.data.entities.analytics.PlaybackEventEntity
import com.maxrave.domain.data.entities.analytics.query.TopPlayedAlbum
import com.maxrave.domain.data.entities.analytics.query.TopPlayedArtist
import com.maxrave.domain.data.entities.analytics.query.TopPlayedTracks
import com.maxrave.domain.data.model.analytics.AnalyticsPeriodStats
import com.maxrave.domain.data.model.analytics.DecadePlays
import com.maxrave.domain.data.model.analytics.ListeningFingerprint
import com.maxrave.simpmusic.viewModel.AnalyticsUiState
import kotlinx.datetime.LocalDate
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class AnalyticsSnapshot(
    val window: AnalyticsWindow,
    val stats: AnalyticsPeriodStats,
    val previousStats: AnalyticsPeriodStats?,
    val avgPerDay: Double,
    val previousAvgPerDay: Double?,
    val totalCalendarDays: Int,
    val topTracks: List<Pair<TopPlayedTracks, SongEntity>>,
    val topArtists: List<Pair<TopPlayedArtist, ArtistEntity>>,
    val topAlbums: List<Pair<TopPlayedAlbum, AlbumEntity>>,
    val chartBuckets: List<Pair<AnalyticsUiState.ChartType, Long>>,
    val recentlyRecord: List<Pair<PlaybackEventEntity, SongEntity>>,
    val unattributedArtistPlays: Int = 0,
)

/**
 * Pure-KMP analytics engine that derives every KPI, chart bucket, fingerprint axis, decade
 * distribution, and top list from a single half-open `[startInclusiveMs, endExclusiveMs)` slice
 * of [AnalyticsEventLedger] so all numbers on screen reconcile identically.
 */
class StreamifyAnalyticsEngine(
    private val ledger: AnalyticsEventLedger,
    private val resolveSong: suspend (videoId: String) -> SongEntity?,
    private val resolveArtist: suspend (channelId: String) -> ArtistEntity?,
    private val resolveAlbum: suspend (browseId: String) -> AlbumEntity?,
    private val fetchRecentLocalEvents: suspend (limit: Int) -> List<PlaybackEventEntity>,
    private val enqueueMissingTrackIds: (List<String>) -> Unit = {},
    private val resolveCatalogArtistName: suspend (videoId: String) -> String? = { null },
) {

    suspend fun computeSnapshot(
        dayRange: AnalyticsUiState.DayRange,
        offset: Int,
        today: LocalDate,
    ): AnalyticsSnapshot {
        val window = AnalyticsWindowBuilder.build(dayRange, offset, today)
        val prevWindow = AnalyticsWindowBuilder.build(dayRange, offset + 1, today)
        return computeSnapshot(window = window, prevWindow = prevWindow)
    }

    suspend fun computeSnapshot(
        window: AnalyticsWindow,
        prevWindow: AnalyticsWindow? = null,
    ): AnalyticsSnapshot {
        val currentEvents = ledger.getWindow(window.startInclusiveMs, window.endExclusiveMs)
        val prevEvents = if (prevWindow != null) {
            ledger.getWindow(prevWindow.startInclusiveMs, prevWindow.endExclusiveMs)
        } else {
            emptyList()
        }

        val allNeededVideoIds = (currentEvents.asSequence() + prevEvents.asSequence())
            .map { it.videoId }
            .filter { it.isNotBlank() }
            .distinct()
            .toList()

        val songCache = HashMap<String, SongEntity?>(allNeededVideoIds.size)
        val catalogArtistCache = HashMap<String, String?>()
        val missingVideoIds = mutableListOf<String>()
        for (videoId in allNeededVideoIds) {
            val song = resolveSong(videoId)
            songCache[videoId] = song
            if (song == null) {
                missingVideoIds += videoId
                catalogArtistCache[videoId] = resolveCatalogArtistName(videoId)?.takeIf { it.isNotBlank() }
            }
        }

        val albumIds = (currentEvents.asSequence() + prevEvents.asSequence())
            .mapNotNull { event -> event.albumBrowseId ?: songCache[event.videoId]?.albumId }
            .filter { it.isNotBlank() }
            .distinct()
            .toList()
        val albumCache = HashMap<String, AlbumEntity?>(albumIds.size)
        for (browseId in albumIds) {
            albumCache[browseId] = resolveAlbum(browseId)
        }

        val prevArtistIds = collectArtistIds(prevEvents, songCache, catalogArtistCache, albumCache)
        val currentStats = buildPeriodStats(
            events = currentEvents,
            totalCalendarDays = window.totalCalendarDays,
            songCache = songCache,
            catalogArtistCache = catalogArtistCache,
            albumCache = albumCache,
            priorArtistIds = prevArtistIds,
        )
        val prevStats = if (prevEvents.isEmpty() || prevWindow == null) {
            null
        } else {
            buildPeriodStats(
                events = prevEvents,
                totalCalendarDays = prevWindow.totalCalendarDays,
                songCache = songCache,
                catalogArtistCache = catalogArtistCache,
                albumCache = albumCache,
                priorArtistIds = emptySet(),
            )
        }

        val topTracks = buildTopTracks(currentEvents, songCache)
        val (topArtists, unattributedArtistPlays, unattributedVideoIds) =
            buildTopArtists(currentEvents, songCache, catalogArtistCache, albumCache)
        val topAlbums = buildTopAlbums(currentEvents, songCache, albumCache)
        val chartBuckets = buildChartBuckets(currentEvents, window.buckets)

        val recentEvents = fetchRecentLocalEvents(5)
        val recentPairs = recentEvents.map { event ->
            val song = songCache[event.videoId]
                ?: resolveSong(event.videoId)
                ?: fallbackSongEntity(event.videoId, event.durationSecond)
            event to song
        }

        // Enqueue uncached / undated / unattributed tracks for background Plane D hydration.
        val undatedTopIds = topTracks
            .asSequence()
            .filter { (_, song) ->
                val albumYear = song.albumId?.let { albumCache[it]?.year }
                parsePlausibleYear(albumYear) == null
            }
            .map { (played, _) -> played.videoId }
            .take(MAX_HYDRATION_ENQUEUE)
            .toList()
        val toHydrate = (missingVideoIds + unattributedVideoIds + undatedTopIds)
            .distinct()
            .take(MAX_HYDRATION_ENQUEUE)
        if (toHydrate.isNotEmpty()) {
            enqueueMissingTrackIds(toHydrate)
        }

        val avgPerDay = currentStats.plays.toDouble() / window.totalCalendarDays.coerceAtLeast(1)
        val prevAvgPerDay = if (prevStats != null && prevWindow != null) {
            prevStats.plays.toDouble() / prevWindow.totalCalendarDays.coerceAtLeast(1)
        } else {
            null
        }

        return AnalyticsSnapshot(
            window = window,
            stats = currentStats,
            previousStats = prevStats,
            avgPerDay = avgPerDay,
            previousAvgPerDay = prevAvgPerDay,
            totalCalendarDays = window.totalCalendarDays,
            topTracks = topTracks,
            topArtists = topArtists,
            topAlbums = topAlbums,
            chartBuckets = chartBuckets,
            recentlyRecord = recentPairs,
            unattributedArtistPlays = unattributedArtistPlays,
        )
    }

    private fun resolveArtistRefsForEvent(
        event: PlaybackEventEntity,
        songCache: Map<String, SongEntity?>,
        catalogArtistCache: Map<String, String?>,
        albumCache: Map<String, AlbumEntity?>,
    ): List<Pair<String, String?>> {
        val song = songCache[event.videoId]
        val songIds = song?.artistId.orEmpty()
        val songNames = song?.artistName.orEmpty()
        if (songIds.any { it.isNotBlank() }) {
            return songIds.mapIndexedNotNull { idx, channelId ->
                if (channelId.isBlank()) {
                    null
                } else {
                    channelId to songNames.getOrNull(idx)?.takeIf { it.isNotBlank() }
                }
            }.distinctBy { it.first }
        }
        val catalogName = catalogArtistCache[event.videoId]
        if (!catalogName.isNullOrBlank()) {
            return listOf("$SYNTHETIC_ARTIST_PREFIX${catalogName.lowercase()}" to catalogName)
        }
        val albumId = event.albumBrowseId ?: song?.albumId
        val album = albumId?.let { albumCache[it] }
        val albumIds = album?.artistId.orEmpty()
        val albumNames = album?.artistName.orEmpty()
        if (albumIds.any { !it.isNullOrBlank() }) {
            return albumIds.mapIndexedNotNull { idx, channelId ->
                if (channelId.isNullOrBlank()) {
                    null
                } else {
                    channelId to albumNames.getOrNull(idx)?.takeIf { it.isNotBlank() }
                }
            }.distinctBy { it.first }
        }
        return emptyList()
    }

    private fun buildPeriodStats(
        events: List<PlaybackEventEntity>,
        totalCalendarDays: Int,
        songCache: Map<String, SongEntity?>,
        catalogArtistCache: Map<String, String?>,
        albumCache: Map<String, AlbumEntity?>,
        priorArtistIds: Set<String>,
    ): AnalyticsPeriodStats {
        if (events.isEmpty()) return AnalyticsPeriodStats()

        val hours = IntArray(24)
        val perDay = HashMap<LocalDate, Int>()
        val distinctTracks = HashSet<String>()
        val distinctAlbums = HashSet<String>()
        val artistCounts = HashMap<String, Int>()
        val decadeCounts = HashMap<Int, Int>()
        var datedPlays = 0
        var totalListenedSeconds = 0L

        for (event in events) {
            hours[event.timestamp.hour]++
            val date = event.timestamp.date
            perDay[date] = (perDay[date] ?: 0) + 1

            if (event.videoId.isNotBlank()) {
                distinctTracks += event.videoId
            }

            val song = songCache[event.videoId]
            val effectiveSec = effectiveSeconds(event, song?.durationSeconds?.toLong() ?: 0L)
            totalListenedSeconds += effectiveSec

            val albumId = event.albumBrowseId ?: song?.albumId
            if (!albumId.isNullOrBlank()) {
                distinctAlbums += albumId
                val year = parsePlausibleYear(albumCache[albumId]?.year)
                if (year != null) {
                    val decade = (year / 10) * 10
                    decadeCounts[decade] = (decadeCounts[decade] ?: 0) + 1
                    datedPlays++
                }
            }

            for ((channelId, _) in resolveArtistRefsForEvent(event, songCache, catalogArtistCache, albumCache)) {
                artistCounts[channelId] = (artistCounts[channelId] ?: 0) + 1
            }
        }

        val busiest = perDay.maxByOrNull { it.value }
        val sortedArtistCounts = artistCounts.values.sortedDescending()
        val distinctArtists = artistCounts.size
        val newArtists = if (priorArtistIds.isEmpty()) {
            distinctArtists
        } else {
            artistCounts.keys.count { it !in priorArtistIds }
        }

        val decades = decadeCounts.entries
            .sortedBy { it.key }
            .map { (decade, count) -> DecadePlays(decade = decade, plays = count) }

        return AnalyticsPeriodStats(
            plays = events.size.toLong(),
            listenedSeconds = totalListenedSeconds,
            distinctTracks = distinctTracks.size,
            distinctAlbums = distinctAlbums.size,
            distinctArtists = distinctArtists,
            newArtists = newArtists,
            activeDays = perDay.size,
            busiestDay = busiest?.key,
            busiestDayPlays = busiest?.value ?: 0,
            playsByHour = hours.toList(),
            decades = decades,
            datedPlays = datedPlays,
            fingerprint = computeFingerprint(
                activeDayCounts = perDay.values.toList(),
                totalCalendarDays = totalCalendarDays,
                artistPlaysDesc = sortedArtistCounts,
                newArtists = newArtists,
                distinctArtists = distinctArtists,
                distinctTracks = distinctTracks.size,
                plays = events.size,
            ),
        )
    }

    private fun buildTopTracks(
        events: List<PlaybackEventEntity>,
        songCache: Map<String, SongEntity?>,
    ): List<Pair<TopPlayedTracks, SongEntity>> {
        val grouped = HashMap<String, Pair<Int, Long>>()
        val fallbackDuration = HashMap<String, Long>()
        for (event in events) {
            if (event.videoId.isBlank()) continue
            val song = songCache[event.videoId]
            val eff = effectiveSeconds(event, song?.durationSeconds?.toLong() ?: 0L)
            val prev = grouped[event.videoId]
            grouped[event.videoId] = if (prev == null) {
                1 to eff
            } else {
                (prev.first + 1) to (prev.second + eff)
            }
            if (event.durationSecond > 0L && event.videoId !in fallbackDuration) {
                fallbackDuration[event.videoId] = event.durationSecond
            }
        }
        return grouped.entries
            .sortedWith(
                compareByDescending<Map.Entry<String, Pair<Int, Long>>> { it.value.first }
                    .thenByDescending { it.value.second },
            )
            .take(TOP_LIMIT)
            .map { (videoId, stats) ->
                val song = songCache[videoId] ?: fallbackSongEntity(videoId, fallbackDuration[videoId] ?: 0L)
                TopPlayedTracks(
                    videoId = videoId,
                    playCount = stats.first,
                    totalListeningTime = stats.second,
                ) to song
            }
    }

    private suspend fun buildTopArtists(
        events: List<PlaybackEventEntity>,
        songCache: Map<String, SongEntity?>,
        catalogArtistCache: Map<String, String?>,
        albumCache: Map<String, AlbumEntity?>,
    ): Triple<List<Pair<TopPlayedArtist, ArtistEntity>>, Int, List<String>> {
        val counts = HashMap<String, Int>()
        val fallbackNames = HashMap<String, String>()
        var unattributedCount = 0
        val unattributedIds = LinkedHashSet<String>()

        for (event in events) {
            val refs = resolveArtistRefsForEvent(event, songCache, catalogArtistCache, albumCache)
            if (refs.isEmpty()) {
                unattributedCount++
                if (event.videoId.isNotBlank()) {
                    unattributedIds += event.videoId
                }
                continue
            }
            for ((channelId, name) in refs) {
                counts[channelId] = (counts[channelId] ?: 0) + 1
                if (channelId !in fallbackNames && !name.isNullOrBlank()) {
                    fallbackNames[channelId] = name
                }
            }
        }

        val top = counts.entries
            .sortedByDescending { it.value }
            .take(TOP_LIMIT)
            .mapNotNull { (channelId, playCount) ->
                val resolved = if (channelId.startsWith(SYNTHETIC_ARTIST_PREFIX)) {
                    null
                } else {
                    resolveArtist(channelId)
                }
                val artist = resolved ?: fallbackNames[channelId]?.let { name ->
                    ArtistEntity(
                        channelId = channelId,
                        name = name,
                        thumbnails = null,
                    )
                } ?: return@mapNotNull null
                TopPlayedArtist(channelId = channelId, playCount = playCount) to artist
            }

        return Triple(top, unattributedCount, unattributedIds.toList())
    }

    private fun buildTopAlbums(
        events: List<PlaybackEventEntity>,
        songCache: Map<String, SongEntity?>,
        albumCache: Map<String, AlbumEntity?>,
    ): List<Pair<TopPlayedAlbum, AlbumEntity>> {
        val counts = HashMap<String, Int>()
        val sampleSongByAlbum = HashMap<String, SongEntity>()
        for (event in events) {
            val song = songCache[event.videoId]
            val browseId = event.albumBrowseId ?: song?.albumId
            if (!browseId.isNullOrBlank()) {
                counts[browseId] = (counts[browseId] ?: 0) + 1
                if (song != null && browseId !in sampleSongByAlbum) {
                    sampleSongByAlbum[browseId] = song
                }
            }
        }
        return counts.entries
            .sortedByDescending { it.value }
            .take(TOP_LIMIT)
            .map { (browseId, playCount) ->
                val sample = sampleSongByAlbum[browseId]
                val album = albumCache[browseId] ?: AlbumEntity(
                    browseId = browseId,
                    artistId = sample?.artistId,
                    artistName = sample?.artistName,
                    audioPlaylistId = "",
                    description = "",
                    duration = null,
                    durationSeconds = 0,
                    thumbnails = sample?.thumbnails,
                    title = sample?.albumName?.takeIf { it.isNotBlank() } ?: "Album",
                    trackCount = 0,
                    type = "ALBUM",
                    year = null,
                )
                TopPlayedAlbum(albumBrowseId = browseId, playCount = playCount) to album
            }
    }

    private fun buildChartBuckets(
        events: List<PlaybackEventEntity>,
        buckets: List<AnalyticsBucketSpec>,
    ): List<Pair<AnalyticsUiState.ChartType, Long>> {
        val counts = LongArray(buckets.size)
        for (event in events) {
            val tsMs = AnalyticsWindowBuilder.localDateTimeToKeyMs(event.timestamp)
            for (i in buckets.indices) {
                val b = buckets[i]
                if (tsMs >= b.startInclusiveMs && tsMs < b.endExclusiveMs) {
                    counts[i]++
                    break
                }
            }
        }
        return buckets.mapIndexed { i, spec -> spec.chartType to counts[i] }
    }

    private fun collectArtistIds(
        events: List<PlaybackEventEntity>,
        songCache: Map<String, SongEntity?>,
        catalogArtistCache: Map<String, String?>,
        albumCache: Map<String, AlbumEntity?>,
    ): Set<String> {
        val ids = HashSet<String>()
        for (event in events) {
            for ((channelId, _) in resolveArtistRefsForEvent(event, songCache, catalogArtistCache, albumCache)) {
                ids += channelId
            }
        }
        return ids
    }

    companion object {
        private const val TOP_LIMIT = 100
        private const val MAX_HYDRATION_ENQUEUE = 20
        private const val SYNTHETIC_ARTIST_PREFIX = "name:"

        fun effectiveSeconds(
            event: PlaybackEventEntity,
            songDurationSeconds: Long,
        ): Long = when {
            event.listenedSecond > 0L -> event.listenedSecond
            songDurationSeconds > 0L -> songDurationSeconds
            else -> 0L
        }

        fun parsePlausibleYear(raw: String?): Int? {
            if (raw.isNullOrBlank()) return null
            val prefix = raw.trim().take(4).toIntOrNull() ?: return null
            return prefix.takeIf { it in 1901..2100 }
        }

        /**
         * Dense-vector habit consistency over all [totalCalendarDays] in the window:
         * `(activeDays / totalDays) * (1 / (1 + CV_active))`.
         */
        fun computeFingerprint(
            activeDayCounts: List<Int>,
            totalCalendarDays: Int,
            artistPlaysDesc: List<Int>,
            newArtists: Int,
            distinctArtists: Int,
            distinctTracks: Int,
            plays: Int,
        ): ListeningFingerprint {
            val activeDays = activeDayCounts.size
            val consistency = if (plays <= 0 || activeDays == 0 || totalCalendarDays <= 0) {
                0f
            } else {
                val coverage = activeDays.toDouble() / totalCalendarDays.toDouble()
                val cv = if (activeDays < 2) {
                    0.0
                } else {
                    val mean = activeDayCounts.average()
                    if (mean <= 0.0) {
                        0.0
                    } else {
                        val variance = activeDayCounts.sumOf { (it - mean) * (it - mean) } / activeDays
                        sqrt(variance) / mean
                    }
                }
                (coverage * (1.0 / (1.0 + cv))).coerceIn(0.0, 1.0).toFloat()
            }

            val artistTotal = artistPlaysDesc.sum()
            val diversity = if (artistTotal <= 0 || artistPlaysDesc.size < 2) {
                0f
            } else {
                val entropy = artistPlaysDesc.sumOf { count ->
                    val p = count.toDouble() / artistTotal
                    if (p > 0.0) -p * ln(p) else 0.0
                }
                (entropy / ln(artistPlaysDesc.size.toDouble())).coerceIn(0.0, 1.0).toFloat()
            }

            val concentration = if (artistTotal <= 0) {
                0f
            } else {
                (artistPlaysDesc.take(5).sum().toFloat() / artistTotal).coerceIn(0f, 1f)
            }

            return ListeningFingerprint(
                consistency = consistency,
                discovery = if (distinctArtists <= 0) 0f else (newArtists.toFloat() / distinctArtists).coerceIn(0f, 1f),
                diversity = diversity,
                concentration = concentration,
                replay = if (plays <= 0) 0f else (1f - distinctTracks.toFloat() / plays).coerceIn(0f, 1f),
            )
        }

        fun normalizedRatioSweep(count: Int, maxCount: Int): Float {
            if (count <= 0 || maxCount <= 0) return 0f
            val raw = (ln(1.0 + count.toDouble()) / ln(1.0 + maxCount.toDouble())).toFloat()
            return raw.coerceIn(0.14f, 1.0f)
        }

        fun formatOneDecimal(value: Double): String {
            val tenths = (value * 10.0).roundToInt().coerceAtLeast(0)
            return "${tenths / 10}.${tenths % 10}"
        }

        fun fallbackSongEntity(videoId: String, durationSeconds: Long): SongEntity =
            SongEntity(
                videoId = videoId,
                duration = "",
                durationSeconds = durationSeconds.toInt().coerceAtLeast(0),
                isAvailable = true,
                isExplicit = false,
                likeStatus = "",
                thumbnails = "https://i.ytimg.com/vi/$videoId/mqdefault.jpg",
                title = "Loading track…",
                videoType = "",
                category = null,
                resultType = null,
            )
    }
}
