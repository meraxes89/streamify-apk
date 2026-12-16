package com.streamify.brain

import com.streamify.brain.api.AnchorArtist
import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.ArtistNode
import com.streamify.brain.api.AudioFeatures
import com.streamify.brain.api.CandidateItem
import com.streamify.brain.api.ChartSummary
import com.streamify.brain.api.GenreId
import com.streamify.brain.api.GenreMixItem
import com.streamify.brain.api.OriginTag
import com.streamify.brain.api.PlayRecord
import com.streamify.brain.api.PlaylistSummary
import com.streamify.brain.api.ProviderOutcome
import com.streamify.brain.api.Signal
import com.streamify.brain.api.SignalEnvelope
import com.streamify.brain.api.SlotPool
import com.streamify.brain.api.TrackKey
import com.streamify.brain.api.YtmPassthroughSection
import com.streamify.brain.candidate.DefaultIdentityResolver
import com.streamify.brain.config.HomeBrainConfig
import com.streamify.brain.engine.DefaultHomeBrain
import com.streamify.brain.spi.BrainClock
import com.streamify.brain.spi.CachedCandidatePool
import com.streamify.brain.spi.CandidateCachePort
import com.streamify.brain.spi.CatalogPort
import com.streamify.brain.spi.ExposureRecord
import com.streamify.brain.spi.ExposureStorePort
import com.streamify.brain.spi.LibraryPort
import com.streamify.brain.spi.SignalLogPort
import com.streamify.brain.spi.StoredTasteModel
import com.streamify.brain.spi.TasteStorePort
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow

internal class TestClock(
    var epochMs: Long = 1_764_400_000_000L,
    var hourOfDay: Int = 10,
    var region: String = "US",
) : BrainClock {
    override fun nowEpochMs(): Long = epochMs
    override fun localHourOfDay(): Int = hourOfDay
    override fun regionCode(): String = region

    fun advanceMinutes(minutes: Long) {
        epochMs += minutes * 60_000L
        hourOfDay = ((hourOfDay + (minutes / 60).toInt()) % 24)
    }

    fun advanceHours(hours: Long) {
        epochMs += hours * 3_600_000L
        hourOfDay = ((hourOfDay + hours.toInt()) % 24)
    }

    fun advanceDays(days: Long) {
        epochMs += days * 86_400_000L
    }
}

internal class FakeSignalLogPort : SignalLogPort {
    private val entries = ArrayList<SignalEnvelope>()
    private val flow = MutableSharedFlow<SignalEnvelope>(extraBufferCapacity = 64)
    private var cursor = 0L

    override suspend fun append(signal: Signal): Long {
        cursor++
        val env = SignalEnvelope(cursor, signal)
        entries.add(env)
        flow.tryEmit(env)
        return cursor
    }

    override suspend fun readAfter(cursor: Long, limit: Int): List<SignalEnvelope> =
        entries.asSequence().filter { it.cursor > cursor }.take(limit).toList()

    override suspend fun latestCursor(): Long = cursor

    override fun tail(): Flow<SignalEnvelope> = flow.asSharedFlow()

    override suspend fun clear() {
        entries.clear()
        cursor = 0L
    }
}

internal class FakeLibraryPort : LibraryPort {
    var favoritesList: List<CandidateItem> = emptyList()
    var historyList: List<PlayRecord> = emptyList()
    var analyticsList: List<CandidateItem> = emptyList()
    var playlistsList: List<PlaylistSummary> = emptyList()
    var followedList: List<ArtistNode> = emptyList()
    var featuresMap: Map<TrackKey, AudioFeatures> = emptyMap()

    override suspend fun favorites(): List<CandidateItem> = favoritesList
    override suspend fun history(limit: Int): List<PlayRecord> = historyList.take(limit)
    override suspend fun analyticsTopTracks(limit: Int): List<CandidateItem> = analyticsList.take(limit)
    override suspend fun playlists(): List<PlaylistSummary> = playlistsList
    override suspend fun followedArtists(): List<ArtistNode> = followedList
    override suspend fun audioFeatures(trackIds: List<TrackKey>): Map<TrackKey, AudioFeatures> =
        trackIds.mapNotNull { id -> featuresMap[id]?.let { id to it } }.toMap()
}

internal class FakeCatalogPort : CatalogPort {
    var loggedIn: Boolean = false
    var artistTopTracksProvider: suspend (ArtistId, String, Int, OriginTag) -> ProviderOutcome<List<CandidateItem>> =
        { _, _, _, _ -> ProviderOutcome.Ok(emptyList()) }
    var relatedArtistsProvider: suspend (ArtistId, String, Int) -> ProviderOutcome<List<ArtistNode>> =
        { _, _, _ -> ProviderOutcome.Ok(emptyList()) }
    var trackRadioProvider: suspend (List<TrackKey>, Int) -> ProviderOutcome<List<CandidateItem>> =
        { _, _ -> ProviderOutcome.Ok(emptyList()) }
    var genreMixesProvider: suspend (List<GenreId>, String?, Int) -> ProviderOutcome<List<GenreMixItem>> =
        { _, _, _ -> ProviderOutcome.Ok(emptyList()) }
    var regionalChartsProvider: suspend (String, Int) -> ProviderOutcome<ChartSummary> =
        { region, _ -> ProviderOutcome.Ok(ChartSummary(regionCode = region)) }
    var ytmShelvesProvider: suspend (String?) -> ProviderOutcome<List<YtmPassthroughSection>> =
        { _ -> ProviderOutcome.Ok(emptyList()) }
    var newReleasesProvider: suspend (Set<ArtistId>?, Set<String>?, Int) -> ProviderOutcome<List<CandidateItem>> =
        { _, _, _ -> ProviderOutcome.Ok(emptyList()) }
    var mixTracksProvider: suspend (List<GenreMixItem>, Int) -> ProviderOutcome<List<CandidateItem>> =
        { _, _ -> ProviderOutcome.Ok(emptyList()) }
    var trackRadioWithContinuationProvider: suspend (TrackKey, Int) -> ProviderOutcome<List<CandidateItem>> =
        { seed, limit -> trackRadioProvider(listOf(seed), limit) }
    var searchArtistsList: List<ArtistNode> = emptyList()
    var searchGenresList: List<GenreMixItem> = emptyList()

    override suspend fun isYouTubeLoggedIn(): Boolean = loggedIn

    override suspend fun fetchArtistTopTracks(
        artistId: ArtistId,
        artistName: String,
        limit: Int,
        originTag: OriginTag,
    ): ProviderOutcome<List<CandidateItem>> = artistTopTracksProvider(artistId, artistName, limit, originTag)

    override suspend fun fetchRelatedArtists(
        artistId: ArtistId,
        artistName: String,
        limit: Int,
    ): ProviderOutcome<List<ArtistNode>> = relatedArtistsProvider(artistId, artistName, limit)

    override suspend fun fetchTrackRadio(
        seedTrackIds: List<TrackKey>,
        perSeed: Int,
    ): ProviderOutcome<List<CandidateItem>> = trackRadioProvider(seedTrackIds, perSeed)

    override suspend fun fetchGenreMixes(
        preferredGenres: List<GenreId>,
        moodParams: String?,
        limit: Int,
    ): ProviderOutcome<List<GenreMixItem>> = genreMixesProvider(preferredGenres, moodParams, limit)

    override suspend fun fetchRegionalCharts(
        regionCode: String,
        limit: Int,
    ): ProviderOutcome<ChartSummary> = regionalChartsProvider(regionCode, limit)

    override suspend fun fetchNewReleases(
        artistFilter: Set<ArtistId>?,
        artistNameFilter: Set<String>?,
        limit: Int,
    ): ProviderOutcome<List<CandidateItem>> = newReleasesProvider(artistFilter, artistNameFilter, limit)

    override suspend fun fetchMixTracks(
        mixes: List<GenreMixItem>,
        perMix: Int,
    ): ProviderOutcome<List<CandidateItem>> = mixTracksProvider(mixes, perMix)

    override suspend fun fetchYtmHomeShelves(
        moodParams: String?,
    ): ProviderOutcome<List<YtmPassthroughSection>> = ytmShelvesProvider(moodParams)

    override suspend fun searchArtists(query: String): ProviderOutcome<List<ArtistNode>> =
        ProviderOutcome.Ok(searchArtistsList.filter { it.name.contains(query, ignoreCase = true) })

    override suspend fun searchGenres(): ProviderOutcome<List<GenreMixItem>> =
        ProviderOutcome.Ok(searchGenresList)

    override suspend fun fetchTrackRadioWithContinuation(
        seedTrackId: TrackKey,
        limit: Int,
    ): ProviderOutcome<List<CandidateItem>> = trackRadioWithContinuationProvider(seedTrackId, limit)
}

internal class FakeExposureStorePort : ExposureStorePort {
    val records = ArrayList<ExposureRecord>()
    var flushCalls: Int = 0

    override suspend fun readRecent(sinceEpochMs: Long): List<ExposureRecord> =
        records.filter { it.atEpochMs >= sinceEpochMs }

    override suspend fun append(record: ExposureRecord) {
        records.add(record)
    }

    override suspend fun pruneBefore(cutoffEpochMs: Long) {
        records.removeAll { it.atEpochMs < cutoffEpochMs }
    }

    override suspend fun clearDismissed(
        trackKey: TrackKey?,
        artistIds: List<ArtistId>,
    ) {
        records.removeAll { it.matchesDismissal(trackKey, artistIds) }
    }

    override suspend fun flush() {
        flushCalls++
    }
}

internal class FakeCandidateCachePort : CandidateCachePort {
    var stored: CachedCandidatePool? = null

    override suspend fun read(maxAgeMs: Long, nowEpochMs: Long): CachedCandidatePool? {
        val pool = stored ?: return null
        return if (nowEpochMs - pool.cachedAtEpochMs <= maxAgeMs) pool else null
    }

    override suspend fun write(pool: CachedCandidatePool) {
        stored = pool
    }
}

internal class FakeTasteStorePort : TasteStorePort {
    var stored: StoredTasteModel? = null

    override suspend fun read(): StoredTasteModel? = stored

    override suspend fun write(stored: StoredTasteModel) {
        this.stored = stored
    }

    override suspend fun clear() {
        stored = null
    }
}

internal class BrainTestHarness(
    val clock: TestClock = TestClock(),
    val signalLog: FakeSignalLogPort = FakeSignalLogPort(),
    val library: FakeLibraryPort = FakeLibraryPort(),
    val catalog: FakeCatalogPort = FakeCatalogPort(),
    val exposureStore: FakeExposureStorePort = FakeExposureStorePort(),
    val candidateCache: FakeCandidateCachePort = FakeCandidateCachePort(),
    val tasteStore: FakeTasteStorePort = FakeTasteStorePort(),
    val config: HomeBrainConfig = HomeBrainConfig(),
    scope: CoroutineScope,
    seedSalt: Long = 42L,
    computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    val brain = DefaultHomeBrain(
        signalLog = signalLog,
        library = library,
        catalog = catalog,
        exposureStore = exposureStore,
        candidateCache = candidateCache,
        tasteStore = tasteStore,
        clock = clock,
        identityResolver = DefaultIdentityResolver(),
        initialConfig = config,
        scope = scope,
        seedSalt = seedSalt,
        computeDispatcher = computeDispatcher,
    )
}

internal fun testCandidate(
    id: String,
    artistId: String = "art_$id",
    artistName: String = "Artist $artistId",
    title: String = "Track $id",
    pool: SlotPool = SlotPool.FAMILIAR,
    origin: OriginTag = OriginTag.LISTENING_HISTORY,
    originLabel: String? = null,
    genres: List<String> = listOf("indie"),
    videoType: String? = DefaultIdentityResolver.MUSIC_VIDEO_TYPE_ATV,
    isLive: Boolean = false,
    playCount: Int = 0,
    recencyEpochMs: Long? = null,
    ytmRank: Int? = null,
): CandidateItem = CandidateItem(
    trackKey = TrackKey(id),
    videoId = id,
    title = title,
    artistIds = listOf(ArtistId(artistId)),
    artistNames = listOf(artistName),
    genres = genres.map { GenreId(it) },
    videoType = videoType,
    isLive = isLive,
    sourcePool = pool,
    originTag = origin,
    originLabel = originLabel,
    analyticsPlayCount = playCount,
    recencyEpochMs = recencyEpochMs,
    ytmRank = ytmRank,
)

internal fun testAnchor(
    id: String,
    name: String = "Anchor $id",
    genres: List<String> = listOf("indie"),
    related: List<String> = emptyList(),
): AnchorArtist = AnchorArtist(
    artistId = ArtistId(id),
    name = name,
    genres = genres.map { GenreId(it) },
    relatedArtistIds = related.map { ArtistId(it) },
)
