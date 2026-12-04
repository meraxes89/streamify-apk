package com.maxrave.simpmusic.data.discography

import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.data.model.browse.artist.ArtistBrowse
import com.maxrave.domain.repository.AlbumRepository
import com.maxrave.domain.repository.ArtistRepository
import com.maxrave.domain.utils.Resource
import com.maxrave.domain.utils.toTrack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlin.random.Random

data class IndexingProgress(
    val done: Int,
    val total: Int,
)

data class DiscographyStreamState(
    val channelId: String = "",
    val artistName: String = "",
    val artworkUrl: String? = null,
    val tracks: List<MergedDiscographyTrack> = emptyList(),
    val isLoading: Boolean = true,
    val isIndexing: Boolean = false,
    val indexingProgress: IndexingProgress? = null,
    val remainingPausedCount: Int = 0,
    val yearRangeLabel: String? = null,
    val error: String? = null,
)

class ArtistDiscographyEngine(
    private val artistRepository: ArtistRepository,
    private val albumRepository: AlbumRepository,
    private val cache: ArtistDiscographyCache,
    private val clockMs: () -> Long = {
        kotlin.time.Clock.System
            .now()
            .toEpochMilliseconds()
    },
    private val spacingDelayMs: () -> Long = { 120L + Random.nextLong(-30L, 31L) },
    private val backoffDelayMs: (Int) -> Long = { attempt -> (1000L shl attempt.coerceAtMost(3)) },
) {
    private val _state = MutableStateFlow(DiscographyStreamState())
    val state: StateFlow<DiscographyStreamState> = _state.asStateFlow()

    private var activeJob: Job? = null
    private var activeChannelId: String? = null
    private var activeStubs: List<CachedReleaseStub> = emptyList()
    private var activeNextIndex: Int = 0
    private var activeHeadIds: List<String> = emptyList()
    private var discoveryCounter: Int = 0

    fun start(
        scope: CoroutineScope,
        channelId: String,
        artistName: String = "",
        sortMode: DiscographySort = DiscographySort.POPULAR,
        forceRefresh: Boolean = false,
    ) {
        if (channelId.isBlank()) return
        if (!forceRefresh && activeChannelId == channelId && _state.value.tracks.isNotEmpty()) {
            return
        }
        activeJob?.cancel()
        activeChannelId = channelId
        activeStubs = emptyList()
        activeNextIndex = 0
        activeHeadIds = emptyList()
        discoveryCounter = 0

        activeJob =
            scope.launch {
                runPipeline(
                    channelId = channelId,
                    fallbackName = artistName,
                    sortMode = sortMode,
                    forceRefresh = forceRefresh,
                )
            }
    }

    fun loadRemainingReleases(
        scope: CoroutineScope,
        sortMode: DiscographySort = DiscographySort.POPULAR,
    ) {
        val chId = activeChannelId ?: return
        if (_state.value.isIndexing || activeNextIndex >= activeStubs.size) return
        activeJob?.cancel()
        activeJob =
            scope.launch {
                expandRemainingReleases(
                    channelId = chId,
                    sortMode = sortMode,
                )
            }
    }

    private suspend fun runPipeline(
        channelId: String,
        fallbackName: String,
        sortMode: DiscographySort,
        forceRefresh: Boolean,
    ) {
        _state.value =
            DiscographyStreamState(
                channelId = channelId,
                artistName = fallbackName,
                isLoading = true,
            )

        // Phase 0: Instant cache check
        val cached = if (!forceRefresh) cache.readIfValid(channelId) else null
        if (cached != null && cached.tracks.isNotEmpty()) {
            activeStubs = cached.allReleaseStubs
            activeNextIndex = cached.nextPendingReleaseIndex
            activeHeadIds = cached.headReleaseIds
            val remaining = (cached.allReleaseStubs.size - cached.nextPendingReleaseIndex).coerceAtLeast(0)
            _state.value =
                DiscographyStreamState(
                    channelId = channelId,
                    artistName = cached.artistName.ifBlank { fallbackName },
                    artworkUrl = cached.artworkUrl,
                    tracks = cached.tracks,
                    isLoading = false,
                    isIndexing = false,
                    remainingPausedCount = if (cached.isComplete) 0 else remaining,
                    yearRangeLabel = computeYearRange(cached.tracks),
                )
        }

        // Fetch ArtistBrowse to validate head release IDs (or seed fresh load)
        val artistRes =
            runCatching {
                artistRepository.getArtistData(channelId).first { it is Resource.Success || it is Resource.Error }
            }.getOrNull()

        val artist = (artistRes as? Resource.Success)?.data
        if (artist == null) {
            if (_state.value.tracks.isEmpty()) {
                _state.update {
                    it.copy(
                        isLoading = false,
                        error = (artistRes as? Resource.Error)?.message ?: "Failed to load artist",
                    )
                }
            }
            return
        }

        val resolvedName = artist.name.ifBlank { fallbackName }
        val resolvedArt = artist.thumbnails?.lastOrNull()?.url ?: _state.value.artworkUrl
        val overviewHeadIds = extractHeadReleaseIds(artist)
        activeHeadIds = overviewHeadIds

        // Phase 0 validation: if cache is complete and head release IDs match, 0 album HTTP calls needed!
        if (cached != null && cached.isComplete && overviewHeadIds.isNotEmpty() && cached.headReleaseIds == overviewHeadIds) {
            _state.update {
                it.copy(
                    artistName = resolvedName,
                    artworkUrl = resolvedArt,
                    isLoading = false,
                )
            }
            return
        }

        // Incremental delta when cache is complete/partial and only 1+ new releases appeared at head
        if (cached != null && cached.tracks.isNotEmpty() && overviewHeadIds.isNotEmpty() && cached.headReleaseIds.isNotEmpty()) {
            val knownSet = cached.allReleaseStubs.mapTo(HashSet()) { it.browseId }
            val newReleases = extractOverviewStubs(artist).filter { it.browseId !in knownSet }
            if (newReleases.isNotEmpty() && newReleases.size <= 3 && cached.isComplete) {
                activeStubs = newReleases + cached.allReleaseStubs
                activeNextIndex = 0
                expandBatch(
                    channelId = channelId,
                    artistName = resolvedName,
                    artworkUrl = resolvedArt,
                    stubsToFetch = newReleases,
                    totalStubCount = activeStubs.size,
                    completedBefore = cached.allReleaseStubs.size,
                    isCompleteAfter = true,
                    nextIndexAfter = activeStubs.size,
                )
                return
            }
        }

        // Phase 1: Parallel 3-lane seeding (Lane A songs + Lane B albums + Lane C singles)
        val initialTracks =
            artist.songs
                ?.results
                ?.mapIndexed { idx, song ->
                    MergedDiscographyTrack(
                        track = song.toTrack(),
                        sourceKind = TrackSourceKind.SONGS_SHELF_FALLBACK,
                        popularRank = idx,
                        discoveryOrder = discoveryCounter++,
                    )
                }.orEmpty()

        if (initialTracks.isNotEmpty()) {
            val merged = DiscographyTrackMerger.merge(_state.value.tracks, initialTracks)
            _state.update {
                it.copy(
                    artistName = resolvedName,
                    artworkUrl = resolvedArt,
                    tracks = merged,
                    isLoading = false,
                    isIndexing = true,
                    yearRangeLabel = computeYearRange(merged),
                )
            }
        } else {
            _state.update {
                it.copy(
                    artistName = resolvedName,
                    artworkUrl = resolvedArt,
                    isLoading = false,
                    isIndexing = true,
                )
            }
        }

        val (laneATracks, albumPages, singlePages) =
            coroutineScope {
                val laneA =
                    async {
                        fetchLaneASongs(artist.songs?.continuation)
                    }
                val laneB =
                    async {
                        val browseId =
                            artist.albums
                                ?.browseId
                                ?.toString()
                                ?.takeIf { it.isNotBlank() }
                        val params = artist.albums?.params?.takeIf { it.isNotBlank() }
                        if (browseId != null) {
                            paginateArtistItems(browseId = browseId, params = params, isSingle = false)
                        } else {
                            emptyList()
                        }
                    }
                val laneC =
                    async {
                        val browseId = artist.singles?.browseId?.takeIf { it.isNotBlank() }
                        val params = artist.singles?.params?.takeIf { it.isNotBlank() }
                        if (browseId != null) {
                            paginateArtistItems(browseId = browseId, params = params, isSingle = true)
                        } else {
                            emptyList()
                        }
                    }
                Triple(laneA.await(), laneB.await(), laneC.await())
            }

        if (laneATracks.isNotEmpty()) {
            val merged = DiscographyTrackMerger.merge(_state.value.tracks, laneATracks)
            _state.update {
                it.copy(
                    tracks = merged,
                    yearRangeLabel = computeYearRange(merged),
                )
            }
        }

        // Merge overview carousel + Lane B + Lane C, deduplicate by browseId
        val overviewStubs = extractOverviewStubs(artist)
        val combinedStubs =
            (overviewStubs + albumPages + singlePages)
                .filter { it.browseId.isNotBlank() }
                .distinctBy { it.browseId }

        activeStubs = orderStubsForSort(combinedStubs, sortMode)
        activeNextIndex = 0

        if (activeStubs.isEmpty()) {
            _state.update {
                it.copy(
                    isLoading = false,
                    isIndexing = false,
                    indexingProgress = null,
                    remainingPausedCount = 0,
                )
            }
            return
        }

        expandRemainingReleases(
            channelId = channelId,
            sortMode = sortMode,
        )
    }

    private suspend fun expandRemainingReleases(
        channelId: String,
        sortMode: DiscographySort,
    ) {
        val total = activeStubs.size
        val start = activeNextIndex.coerceIn(0, total)
        val end = (start + MAX_UNCACHED_PER_RUN).coerceAtMost(total)
        val batch = activeStubs.subList(start, end)
        val isCompleteAfter = end >= total
        expandBatch(
            channelId = channelId,
            artistName = _state.value.artistName,
            artworkUrl = _state.value.artworkUrl,
            stubsToFetch = batch,
            totalStubCount = total,
            completedBefore = start,
            isCompleteAfter = isCompleteAfter,
            nextIndexAfter = end,
        )
    }

    private suspend fun expandBatch(
        channelId: String,
        artistName: String,
        artworkUrl: String?,
        stubsToFetch: List<CachedReleaseStub>,
        totalStubCount: Int,
        completedBefore: Int,
        isCompleteAfter: Boolean,
        nextIndexAfter: Int,
    ) {
        if (stubsToFetch.isEmpty()) {
            _state.update {
                it.copy(
                    isLoading = false,
                    isIndexing = false,
                    indexingProgress = null,
                    remainingPausedCount = (totalStubCount - nextIndexAfter).coerceAtLeast(0),
                )
            }
            return
        }

        _state.update {
            it.copy(
                isIndexing = true,
                indexingProgress = IndexingProgress(done = completedBefore, total = totalStubCount),
            )
        }

        val mutex = Mutex()
        var currentPermits = MAX_CONCURRENCY
        var semaphore = Semaphore(currentPermits)
        val pendingBuffer = ArrayList<MergedDiscographyTrack>()
        var completedInBatch = 0
        var lastFlushMs = clockMs()

        coroutineScope {
            stubsToFetch
                .mapIndexed { idx, stub ->
                    async {
                        val delayMs = spacingDelayMs()
                        if (delayMs > 0 && idx > 0) delay(delayMs)

                        val tracksFromAlbum =
                            fetchAlbumWithBackoff(
                                stub = stub,
                                semaphoreProvider = { semaphore },
                                onThrottle = {
                                    mutex.withLock {
                                        if (currentPermits > 1) {
                                            currentPermits = if (currentPermits == 4) 2 else 1
                                            semaphore = Semaphore(currentPermits)
                                        }
                                    }
                                },
                            )

                        mutex.withLock {
                            completedInBatch++
                            pendingBuffer.addAll(tracksFromAlbum)
                            val now = clockMs()
                            val shouldFlush =
                                (now - lastFlushMs >= COALESCE_MS) ||
                                    (completedInBatch % COALESCE_RELEASES == 0) ||
                                    (completedInBatch == stubsToFetch.size)
                            if (shouldFlush) {
                                val merged = DiscographyTrackMerger.merge(_state.value.tracks, pendingBuffer)
                                pendingBuffer.clear()
                                lastFlushMs = now
                                _state.update {
                                    it.copy(
                                        tracks = merged,
                                        isLoading = false,
                                        indexingProgress =
                                            IndexingProgress(
                                                done = completedBefore + completedInBatch,
                                                total = totalStubCount,
                                            ),
                                        yearRangeLabel = computeYearRange(merged),
                                    )
                                }
                            }
                        }
                    }
                }.awaitAll()
        }

        activeNextIndex = nextIndexAfter
        val finalTracks = _state.value.tracks
        val remaining = (totalStubCount - nextIndexAfter).coerceAtLeast(0)

        cache.save(
            CachedArtistDiscography(
                channelId = channelId,
                artistName = artistName,
                artworkUrl = artworkUrl,
                updatedAtMs = clockMs(),
                headReleaseIds = activeHeadIds,
                isComplete = isCompleteAfter,
                nextPendingReleaseIndex = nextIndexAfter,
                allReleaseStubs = activeStubs,
                tracks = finalTracks,
            ),
        )

        _state.update {
            it.copy(
                isLoading = false,
                isIndexing = false,
                indexingProgress = null,
                remainingPausedCount = if (isCompleteAfter) 0 else remaining,
                yearRangeLabel = computeYearRange(finalTracks),
            )
        }
    }

    private suspend fun fetchAlbumWithBackoff(
        stub: CachedReleaseStub,
        semaphoreProvider: () -> Semaphore,
        onThrottle: suspend () -> Unit,
    ): List<MergedDiscographyTrack> {
        var attempt = 0
        while (attempt <= MAX_RETRIES) {
            val res =
                semaphoreProvider().withPermit {
                    runCatching {
                        albumRepository.getAlbumData(stub.browseId).first { it is Resource.Success || it is Resource.Error }
                    }.getOrNull()
                }
            if (res is Resource.Success && res.data != null) {
                val album = res.data!!
                val year = album.year?.toIntOrNull() ?: stub.year
                val kind = classifySourceKind(stub = stub, trackCount = album.tracks.size)
                return album.tracks
                    .mapIndexed { idx, track ->
                        val enriched =
                            if (track.year == null && year != null) {
                                track.copy(year = year.toString())
                            } else {
                                track
                            }
                        MergedDiscographyTrack(
                            track = enriched,
                            sourceKind = kind,
                            releaseYear = year,
                            popularRank = null,
                            discoveryOrder = discoveryCounter + idx,
                        )
                    }.also {
                        discoveryCounter += album.tracks.size.coerceAtLeast(1)
                    }
            }
            val msg = (res as? Resource.Error)?.message.orEmpty()
            val isRateLimited = msg.contains("429") || msg.contains("503") || msg.contains("rate", ignoreCase = true)
            if (!isRateLimited || attempt == MAX_RETRIES) {
                return emptyList()
            }
            onThrottle()
            delay(backoffDelayMs(attempt))
            attempt++
        }
        return emptyList()
    }

    private suspend fun fetchLaneASongs(initialContinuation: String?): List<MergedDiscographyTrack> {
        val collected = ArrayList<MergedDiscographyTrack>()
        var token = initialContinuation?.takeIf { it.isNotBlank() }
        var pages = 0
        var rankOffset = _state.value.tracks.size
        while (token != null && pages < MAX_CONTINUATION_PAGES) {
            val res = artistRepository.getArtistSongsContinuation(token)
            if (res !is Resource.Success || res.data == null) break
            val page = res.data!!
            for (track in page.tracks) {
                collected.add(
                    MergedDiscographyTrack(
                        track = track,
                        sourceKind = TrackSourceKind.SONGS_SHELF_FALLBACK,
                        popularRank = rankOffset++,
                        discoveryOrder = discoveryCounter++,
                    ),
                )
            }
            token = page.continuation?.takeIf { it.isNotBlank() }
            pages++
        }
        return collected
    }

    private suspend fun paginateArtistItems(
        browseId: String,
        params: String?,
        isSingle: Boolean,
    ): List<CachedReleaseStub> {
        val collected = ArrayList<CachedReleaseStub>()
        var cont: String? = null
        var pages = 0
        do {
            val res =
                artistRepository.browseArtistItemsPage(
                    browseId = browseId,
                    params = params,
                    continuation = cont,
                )
            val page = res.getOrNull() ?: break
            for (stub in page.items) {
                collected.add(
                    CachedReleaseStub(
                        browseId = stub.browseId,
                        title = stub.title,
                        year = stub.year,
                        isSingle = isSingle,
                        isCompilation = isLikelyCompilation(stub.title),
                    ),
                )
            }
            cont = page.continuation?.takeIf { it.isNotBlank() }
            pages++
        } while (cont != null && pages < MAX_CONTINUATION_PAGES)
        return collected
    }

    private fun extractHeadReleaseIds(artist: ArtistBrowse): List<String> =
        extractOverviewStubs(artist)
            .map { it.browseId }
            .filter { it.isNotBlank() }
            .distinct()
            .take(3)

    private fun extractOverviewStubs(artist: ArtistBrowse): List<CachedReleaseStub> {
        val albums =
            artist.albums?.results.orEmpty().map {
                CachedReleaseStub(
                    browseId = it.browseId,
                    title = it.title,
                    year = it.year.toIntOrNull(),
                    isSingle = false,
                    isCompilation = isLikelyCompilation(it.title),
                )
            }
        val singles =
            artist.singles?.results.orEmpty().map {
                CachedReleaseStub(
                    browseId = it.browseId,
                    title = it.title,
                    year = it.year.toIntOrNull(),
                    isSingle = true,
                    isCompilation = isLikelyCompilation(it.title),
                )
            }
        return albums + singles
    }

    private fun orderStubsForSort(
        stubs: List<CachedReleaseStub>,
        sortMode: DiscographySort,
    ): List<CachedReleaseStub> =
        when (sortMode) {
            DiscographySort.OLDEST -> stubs.sortedBy { it.year ?: Int.MAX_VALUE }
            DiscographySort.POPULAR,
            DiscographySort.NEWEST,
            DiscographySort.TITLE,
            -> stubs.sortedByDescending { it.year ?: Int.MIN_VALUE }
        }

    private fun classifySourceKind(
        stub: CachedReleaseStub,
        trackCount: Int,
    ): TrackSourceKind =
        when {
            stub.isCompilation || isLikelyCompilation(stub.title) -> TrackSourceKind.COMPILATION
            stub.isSingle && trackCount <= 3 -> TrackSourceKind.SINGLE
            stub.isSingle -> TrackSourceKind.EP
            else -> TrackSourceKind.STUDIO_ALBUM
        }

    private fun isLikelyCompilation(title: String): Boolean {
        val lower = title.lowercase()
        return lower.contains("greatest hits") ||
            lower.contains("best of") ||
            lower.contains("anthology") ||
            lower.contains("essential") ||
            lower.contains("collection")
    }

    private fun computeYearRange(tracks: List<MergedDiscographyTrack>): String? {
        val years = tracks.mapNotNull { it.releaseYear }.filter { it in 1900..2100 }
        if (years.isEmpty()) return null
        val minY = years.min()
        val maxY = years.max()
        return if (minY == maxY) "$minY" else "$minY–$maxY"
    }

    companion object {
        const val MAX_CONCURRENCY = 4
        const val MAX_UNCACHED_PER_RUN = 150
        const val MAX_CONTINUATION_PAGES = 30
        const val COALESCE_MS = 250L
        const val COALESCE_RELEASES = 4
        const val MAX_RETRIES = 3
    }
}