package com.streamify.brain.candidate

import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.ArtistNode
import com.streamify.brain.api.AudioFeatures
import com.streamify.brain.api.CandidateItem
import com.streamify.brain.api.ChartSummary
import com.streamify.brain.api.CircadianBucket
import com.streamify.brain.api.GenreId
import com.streamify.brain.api.GenreMixItem
import com.streamify.brain.api.OriginTag
import com.streamify.brain.api.PlayRecord
import com.streamify.brain.api.PlaylistSummary
import com.streamify.brain.api.ProviderOutcome
import com.streamify.brain.api.SlotPool
import com.streamify.brain.api.TasteSnapshot
import com.streamify.brain.api.TempoBand
import com.streamify.brain.api.TrackKey
import com.streamify.brain.api.YtmPassthroughItem
import com.streamify.brain.api.YtmPassthroughSection
import com.streamify.brain.config.HomeBrainConfig
import com.streamify.brain.spi.BrainClock
import com.streamify.brain.spi.CachedCandidatePool
import com.streamify.brain.spi.CandidateCachePort
import com.streamify.brain.spi.CatalogPort
import com.streamify.brain.spi.LibraryPort
import com.streamify.brain.taste.SessionContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeoutOrNull

internal data class HarvestedPool(
    val candidates: List<CandidateItem>,
    val artists: List<ArtistNode>,
    val mixes: List<GenreMixItem>,
    val chart: ChartSummary?,
    val playlists: List<PlaylistSummary>,
    val ytmSections: List<YtmPassthroughSection>,
    val followedArtists: List<ArtistNode>,
    val historyRecords: List<PlayRecord>,
    val favoriteTracks: List<CandidateItem>,
    val audioFeatures: Map<TrackKey, AudioFeatures>,
    val discoveredRelatedEdges: Map<ArtistId, Pair<List<ArtistId>, List<GenreId>>>,
    val degradedProviders: List<String>,
)

internal class CandidateHarvester(
    private val library: LibraryPort,
    private val catalog: CatalogPort,
    private val candidateCache: CandidateCachePort,
    private val clock: BrainClock,
) {
    suspend fun harvestLocal(
        taste: TasteSnapshot,
        config: HomeBrainConfig,
        includeCachedRemote: Boolean = true,
        ringBuffer: DiscoveryRingBuffer? = null,
    ): HarvestedPool = supervisorScope {
        val degraded = ArrayList<String>()
        val now = clock.nowEpochMs()
        val budget = config.timeouts.localBudgetMs.coerceAtLeast(100L)

        val favDef = async { runSafeLocal("library.favorites", budget) { library.favorites() } }
        val histDef = async { runSafeLocal("library.history", budget) { library.history(100) } }
        val topDef = async { runSafeLocal("library.analyticsTop", budget) { library.analyticsTopTracks(50) } }
        val plDef = async { runSafeLocal("library.playlists", budget) { library.playlists() } }
        val artDef = async { runSafeLocal("library.followedArtists", budget) { library.followedArtists() } }
        val knownArtDef = async { runSafeLocal("library.knownArtists", budget) { library.knownArtists() } }
        val cacheDef = if (includeCachedRemote) {
            async {
                runSafeLocal("candidateCache.read", budget) {
                    candidateCache.read(config.remoteCandidateCacheTtlMs, now)
                }
            }
        } else {
            null
        }

        val favorites = favDef.await().unwrap(degraded).orEmpty()
        val history = histDef.await().unwrap(degraded).orEmpty()
        val analyticsTop = topDef.await().unwrap(degraded).orEmpty()
        val playlists = plDef.await().unwrap(degraded).orEmpty()
        val followed = artDef.await().unwrap(degraded).orEmpty()
        val knownArtists = knownArtDef.await().unwrap(degraded).orEmpty()
        val cachedPool = cacheDef?.await()?.unwrap(degraded)

        val candidates = ArrayList<CandidateItem>()
        for (fav in favorites) {
            candidates.add(
                fav.copy(
                    sourcePool = SlotPool.FAMILIAR,
                    originTag = OriginTag.FAVORITES,
                ),
            )
        }
        for (rec in history) {
            candidates.add(
                CandidateItem(
                    trackKey = rec.trackKey,
                    videoId = rec.videoId,
                    title = rec.title,
                    artistIds = rec.artistIds,
                    artistNames = rec.artistNames,
                    albumId = rec.albumId,
                    albumName = rec.albumName,
                    thumbnailUrl = rec.thumbnailUrl,
                    durationSeconds = rec.durationSeconds,
                    genres = rec.genres,
                    videoType = rec.videoType,
                    isLive = rec.isLive,
                    sourcePool = SlotPool.FAMILIAR,
                    originTag = OriginTag.LISTENING_HISTORY,
                    recencyEpochMs = rec.playedAtEpochMs,
                    analyticsPlayCount = rec.playCount,
                ),
            )
        }
        for (top in analyticsTop) {
            candidates.add(
                top.copy(
                    sourcePool = SlotPool.FAMILIAR,
                    originTag = OriginTag.ANALYTICS_TOP,
                ),
            )
        }
        for (pl in playlists) {
            for (t in pl.previewTracks) {
                candidates.add(
                    t.copy(
                        sourcePool = SlotPool.FAMILIAR,
                        originTag = OriginTag.PERSONAL_PLAYLIST,
                        originLabel = pl.title,
                    ),
                )
            }
        }
        if (cachedPool != null) {
            cachedPool.discoveryRingBuffer?.let { snap ->
                if (ringBuffer != null) {
                    ringBuffer.restoreIfNeeded(snap)
                }
            }
            for (c in cachedPool.candidates) {
                candidates.add(
                    c.copy(
                        originTag = if (c.originTag == OriginTag.CACHED_REMOTE) {
                            OriginTag.CACHED_REMOTE
                        } else {
                            c.originTag
                        },
                    ),
                )
            }
        }
        if (ringBuffer != null && ringBuffer.size() > 0) {
            val localKeys = history.mapTo(HashSet()) { it.trackKey }
            ringBuffer.evictIfNeeded(localHistoryKeys = localKeys, vetoedKeys = taste.vetoedTracks, nowEpochMs = now)
            candidates.addAll(ringBuffer.candidates())
        }

        val trackKeys = candidates.map { it.trackKey }.distinct()
        val features = if (trackKeys.isNotEmpty()) {
            runSafeLocal("library.audioFeatures", budget) { library.audioFeatures(trackKeys) }
                .unwrap(degraded)
                .orEmpty()
        } else {
            emptyMap()
        }

        val enrichedCandidates = candidates.map { c ->
            val feat = features[c.trackKey]
            if (feat != null) {
                c.copy(
                    audioFeatures = feat,
                    isLive = c.isLive || feat.isLive,
                    videoType = c.videoType ?: feat.videoType,
                )
            } else {
                c
            }
        }

        val allArtists = buildList {
            for (anchor in taste.anchorArtists) {
                add(
                    ArtistNode(
                        artistId = anchor.artistId,
                        name = anchor.name,
                        thumbnailUrl = anchor.thumbnailUrl,
                        genres = anchor.genres,
                        relatedArtistIds = anchor.relatedArtistIds,
                        originTag = OriginTag.ANCHOR_ARTIST_TOP,
                        originLabel = anchor.name,
                    ),
                )
            }
            addAll(followed)
            addAll(knownArtists)
            if (cachedPool != null) addAll(cachedPool.artists)
        }

        HarvestedPool(
            candidates = enrichedCandidates,
            artists = allArtists,
            mixes = cachedPool?.mixes.orEmpty(),
            chart = cachedPool?.chart,
            playlists = playlists,
            ytmSections = emptyList(),
            followedArtists = followed,
            historyRecords = history,
            favoriteTracks = favorites,
            audioFeatures = features,
            discoveredRelatedEdges = emptyMap(),
            degradedProviders = degraded.distinct(),
        )
    }

    suspend fun harvestRemote(
        localPool: HarvestedPool,
        taste: TasteSnapshot,
        moodParams: String?,
        regionCode: String,
        isYouTubeLoggedIn: Boolean,
        config: HomeBrainConfig,
        sessionContext: SessionContext? = null,
        ringBuffer: DiscoveryRingBuffer? = null,
        localHourOfDay: Int = 12,
    ): HarvestedPool = supervisorScope {
        val degraded = ArrayList<String>(localPool.degradedProviders)
        val anchorIds = taste.anchorArtists.map { it.artistId }.toSet()

        val seedArtists = buildList {
            for (a in taste.anchorArtists) {
                if (a.artistId !in taste.vetoedArtists) {
                    add(
                        ArtistSeed(
                            artistId = a.artistId,
                            name = a.name,
                            isAnchor = true,
                        ),
                    )
                }
            }
            val topScoredArtists = taste.artistScores.entries
                .asSequence()
                .filter { it.key !in taste.vetoedArtists && it.value > 0.0 }
                .sortedByDescending { it.value }
                .map { it.key }
                .toList()
            val knownNames = (localPool.artists + localPool.followedArtists)
                .associate { it.artistId to it.name }
            for (id in topScoredArtists) {
                if (none { it.artistId == id }) {
                    add(
                        ArtistSeed(
                            artistId = id,
                            name = knownNames[id] ?: id.value,
                            isAnchor = id in anchorIds,
                        ),
                    )
                }
            }
            for (f in localPool.followedArtists) {
                if (f.artistId !in taste.vetoedArtists && none { it.artistId == f.artistId }) {
                    add(ArtistSeed(f.artistId, f.name, isAnchor = false))
                }
            }
        }.take(6)

        val seedTracks = buildList<Pair<TrackKey, String>> {
            for (t in sessionContext?.activeAnchorTracks.orEmpty()) {
                if (t !in taste.vetoedTracks && none { it.first == t }) add(t to t.value)
            }
            for (rec in localPool.historyRecords) {
                if (rec.trackKey !in taste.vetoedTracks && none { it.first == rec.trackKey }) {
                    add(rec.trackKey to rec.title)
                }
            }
            for (fav in localPool.favoriteTracks) {
                if (fav.trackKey !in taste.vetoedTracks && none { it.first == fav.trackKey }) {
                    add(fav.trackKey to fav.title)
                }
            }
        }.take(3)

        val preferredGenres = buildList {
            for (g in sessionContext?.activeAnchorGenres.orEmpty()) {
                if (g !in this) add(g)
            }
            addAll(taste.anchorGenres)
            taste.genreScores.entries
                .asSequence()
                .filter { it.value > 0.0 }
                .sortedByDescending { it.value }
                .map { it.key }
                .forEach { if (it !in this) add(it) }
        }.take(8)

        val nowMs = clock.nowEpochMs()
        val localHistoryKeys = localPool.historyRecords.mapTo(HashSet()) { it.trackKey }
        val isColdStartUser = localPool.historyRecords.size < 3
        val isRingBufferStarved = ringBuffer != null && (
            ringBuffer.unplayedCount(localHistoryKeys, taste.vetoedTracks) < RING_BUFFER_STARVATION_THRESHOLD ||
                (nowMs - ringBuffer.updatedAtEpochMs) > RING_BUFFER_STALE_MS
            )
        val personaSeeds = if (ringBuffer != null && isRingBufferStarved) {
            selectPersonaSeeds(
                taste = taste,
                localPool = localPool,
                nowEpochMs = nowMs,
                localHourOfDay = localHourOfDay,
            )
        } else {
            emptyList()
        }
        val personaRadioDefs = personaSeeds.map { seed ->
            seed to async {
                runWithTimeout("catalog.personaRadio(${seed.title})", config.timeouts.trackRadioMs) {
                    catalog.fetchTrackRadioWithContinuation(seed.trackKey, limit = 25)
                }
            }
        }
        val rdemArtistSeed = if (ringBuffer != null && isRingBufferStarved) {
            seedArtists.firstOrNull { !it.isAnchor } ?: seedArtists.firstOrNull()
        } else {
            null
        }
        val rdemArtistDef = if (rdemArtistSeed != null) {
            async {
                runWithTimeout("catalog.artistRadio(${rdemArtistSeed.name})", config.timeouts.artistTopTracksMs) {
                    catalog.fetchArtistRadio(rdemArtistSeed.artistId, rdemArtistSeed.name, limit = 20)
                }
            }
        } else {
            null
        }

        // Launch remote providers concurrently (quota-aware by auth state and ring-buffer state).
        val useLegacyArtistTop = isColdStartUser || ringBuffer == null
        val effectiveArtistSeeds = when {
            !useLegacyArtistTop -> emptyList()
            isYouTubeLoggedIn -> seedArtists.take(2)
            else -> seedArtists
        }
        val artistTopDefs = effectiveArtistSeeds.map { seed ->
            seed to async {
                runWithTimeout("catalog.artistTopTracks(${seed.name})", config.timeouts.artistTopTracksMs) {
                    catalog.fetchArtistTopTracks(
                        artistId = seed.artistId,
                        artistName = seed.name,
                        limit = 8,
                        originTag = if (seed.isAnchor) OriginTag.ANCHOR_ARTIST_TOP else OriginTag.RELATED_ARTIST_TOP,
                    )
                }
            }
        }

        val relatedDefs = if (isYouTubeLoggedIn) {
            emptyList()
        } else {
            seedArtists.take(3).map { seed ->
                seed to async {
                    runWithTimeout("catalog.relatedArtists(${seed.name})", config.timeouts.relatedArtistsMs) {
                        catalog.fetchRelatedArtists(seed.artistId, seed.name, limit = 8)
                    }
                }
            }
        }

        val shouldFetchRadio = seedTracks.isNotEmpty() && (!isYouTubeLoggedIn || sessionContext?.isActive == true)
        val radioDef = if (shouldFetchRadio) {
            async {
                runWithTimeout("catalog.trackRadio", config.timeouts.trackRadioMs) {
                    catalog.fetchTrackRadio(seedTracks.map { it.first }, perSeed = 8)
                }
            }
        } else {
            null
        }

        val genreMixDef = if (isColdStartUser || moodParams != null || ringBuffer == null) {
            async {
                runWithTimeout("catalog.genreMixes", config.timeouts.genreMixesMs) {
                    catalog.fetchGenreMixes(preferredGenres, moodParams, limit = 12)
                }
            }
        } else {
            null
        }

        val chartDef = async {
            runWithTimeout("catalog.regionalCharts($regionCode)", config.timeouts.regionalChartsMs) {
                catalog.fetchRegionalCharts(regionCode, limit = 20)
            }
        }

        // Logged-out funnel widening: personalized new releases filtered to known/related/anchor
        // artists, so the pool gains fresh tracks even without a signed-in YTM session.
        val quarantined = sessionContext?.utilityQuarantinedArtists.orEmpty()
        val knownArtistIds = buildSet {
            addAll(anchorIds)
            addAll(taste.artistScores.keys)
            addAll(localPool.followedArtists.map { it.artistId })
            localPool.artists.forEach { add(it.artistId) }
            removeAll(quarantined)
        }
        val knownArtistNames = buildSet {
            addAll(taste.anchorArtists.map { it.name })
            addAll(localPool.followedArtists.map { it.name })
            localPool.artists.forEach { add(it.name) }
        }
        val newReleaseDef = async {
            runWithTimeout("catalog.newReleases", config.timeouts.newReleaseMs) {
                catalog.fetchNewReleases(
                    artistFilter = knownArtistIds.takeIf { it.isNotEmpty() },
                    artistNameFilter = knownArtistNames.takeIf { it.isNotEmpty() },
                    limit = 12,
                )
            }
        }

        val ytmDef = if (isYouTubeLoggedIn) {
            async {
                runWithTimeout("catalog.ytmHomeShelves", config.timeouts.ytmHomeMs) {
                    catalog.fetchYtmHomeShelves(moodParams)
                }
            }
        } else {
            null
        }

        val remoteCandidates = ArrayList<CandidateItem>()
        val remoteArtists = ArrayList<ArtistNode>()
        val discoveredEdges = LinkedHashMap<ArtistId, Pair<List<ArtistId>, List<GenreId>>>()

        for ((seed, def) in artistTopDefs) {
            val items = def.await().unwrap(degraded).orEmpty()
            for (item in items) {
                remoteCandidates.add(
                    item.copy(
                        sourcePool = if (seed.isAnchor) SlotPool.FAMILIAR else SlotPool.DISCOVERY,
                        originTag = if (seed.isAnchor) OriginTag.ANCHOR_ARTIST_TOP else OriginTag.RELATED_ARTIST_TOP,
                        originLabel = item.originLabel ?: seed.name,
                    ),
                )
            }
        }

        val relatedSeedTargets = ArrayList<Pair<ArtistNode, String>>()
        for ((seed, def) in relatedDefs) {
            val nodes = def.await().unwrap(degraded).orEmpty()
            if (nodes.isNotEmpty()) {
                discoveredEdges[seed.artistId] = nodes.map { it.artistId } to emptyList()
            }
            for (node in nodes) {
                if (node.artistId in taste.vetoedArtists) continue
                remoteArtists.add(
                    node.copy(
                        originTag = OriginTag.RELATED_ARTIST_TOP,
                        originLabel = node.originLabel ?: seed.name,
                    ),
                )
                if (seedArtists.none { it.artistId == node.artistId } &&
                    relatedSeedTargets.none { it.first.artistId == node.artistId }
                ) {
                    relatedSeedTargets.add(node to seed.name)
                }
            }
        }

        // Second-hop: fetch top tracks for top 4 discovered related artists
        val relatedTopDefs = relatedSeedTargets.take(4).map { (node, seedName) ->
            seedName to async {
                runWithTimeout("catalog.relatedTopTracks(${node.name})", config.timeouts.artistTopTracksMs) {
                    catalog.fetchArtistTopTracks(
                        artistId = node.artistId,
                        artistName = node.name,
                        limit = 6,
                        originTag = OriginTag.RELATED_ARTIST_TOP,
                    )
                }
            }
        }

        val radioTracks = radioDef?.await()?.unwrap(degraded).orEmpty()
        for (item in radioTracks) {
            remoteCandidates.add(
                item.copy(
                    sourcePool = SlotPool.DISCOVERY,
                    originTag = OriginTag.RELATED_ARTIST_TOP,
                    originLabel = item.originLabel ?: seedTracks.firstOrNull()?.second,
                ),
            )
        }

        for ((seedName, def) in relatedTopDefs) {
            val items = def.await().unwrap(degraded).orEmpty()
            for (item in items) {
                remoteCandidates.add(
                    item.copy(
                        sourcePool = SlotPool.DISCOVERY,
                        originTag = OriginTag.RELATED_ARTIST_TOP,
                        originLabel = item.originLabel ?: seedName,
                    ),
                )
            }
        }

        val remoteMixes = genreMixDef?.await()?.unwrap(degraded)
        val remoteChart = chartDef.await().unwrap(degraded)
        val mixes = remoteMixes ?: localPool.mixes
        val chart = remoteChart ?: localPool.chart
        if (chart != null) {
            for (t in chart.tracks) {
                remoteCandidates.add(
                    t.copy(
                        sourcePool = SlotPool.FRESHNESS,
                        originTag = OriginTag.REGIONAL_CHART,
                        originLabel = t.originLabel ?: chart.regionCode,
                    ),
                )
            }
            for (a in chart.artists) {
                remoteArtists.add(
                    a.copy(
                        originTag = OriginTag.REGIONAL_CHART,
                        originLabel = chart.regionCode,
                    ),
                )
            }
        }

        // New releases from known/related/anchor artists feed the dedicated New Releases shelf and
        // the Quick Picks FRESHNESS pool. Empty when the provider has none matching the filter.
        val newReleaseTracks = newReleaseDef.await().unwrap(degraded).orEmpty()
        for (item in newReleaseTracks) {
            remoteCandidates.add(
                item.copy(
                    sourcePool = SlotPool.FRESHNESS,
                    originTag = OriginTag.NEW_RELEASE,
                    originLabel = item.originLabel,
                ),
            )
        }

        // Real tracks from mood/genre browse pages matching the user's top/anchor genres or the
        // active mood chip: hydrate the 2 most relevant mixes only, bounded per mix.
        val mixesForTracks = (mixes ?: emptyList())
            .filter { !it.browseParams.isNullOrBlank() }
            .take(2)
        val mixTracks = if (mixesForTracks.isNotEmpty()) {
            val res = runWithTimeout("catalog.mixTracks", config.timeouts.mixTracksMs) {
                catalog.fetchMixTracks(mixesForTracks, perMix = 10)
            }
            res.unwrap(degraded).orEmpty()
        } else {
            emptyList()
        }
        for (item in mixTracks) {
            remoteCandidates.add(
                item.copy(
                    sourcePool = SlotPool.DISCOVERY,
                    originTag = OriginTag.GENRE_MIX,
                    originLabel = item.originLabel,
                ),
            )
        }

        if (ringBuffer != null) {
            for ((seed, def) in personaRadioDefs) {
                val items = def.await().unwrap(degraded).orEmpty()
                if (items.isNotEmpty()) {
                    ringBuffer.upsertAll(
                        items = items.map { it.copy(originLabel = it.originLabel ?: seed.title) },
                        sourceType = HarvestSource.RDAMVM_HOP1,
                        seedTrackId = seed.trackKey.value,
                        hopDistance = 1,
                        seedClusterId = seed.clusterId,
                        nowEpochMs = nowMs,
                        localHistoryKeys = localHistoryKeys,
                        vetoedKeys = taste.vetoedTracks,
                    )
                }
            }
            if (rdemArtistDef != null && rdemArtistSeed != null) {
                val rdemItems = rdemArtistDef.await().unwrap(degraded).orEmpty()
                if (rdemItems.isNotEmpty()) {
                    ringBuffer.upsertAll(
                        items = rdemItems,
                        sourceType = HarvestSource.RDEM_ARTIST,
                        seedTrackId = rdemArtistSeed.artistId.value,
                        hopDistance = 1,
                        seedClusterId = 0,
                        nowEpochMs = nowMs,
                        localHistoryKeys = localHistoryKeys,
                        vetoedKeys = taste.vetoedTracks,
                    )
                }
            }
            if (radioTracks.isNotEmpty() && seedTracks.size == 1) {
                ringBuffer.upsertAll(
                    items = radioTracks,
                    sourceType = HarvestSource.RDAMVM_HOP1,
                    seedTrackId = seedTracks.first().first.value,
                    hopDistance = 1,
                    seedClusterId = 1,
                    nowEpochMs = nowMs,
                    localHistoryKeys = localHistoryKeys,
                    vetoedKeys = taste.vetoedTracks,
                )
            }
        }

        val ytmSections = ytmDef?.await()?.unwrap(degraded).orEmpty()
        if (ytmSections.isNotEmpty()) {
            var ytmRank = 0
            for (section in ytmSections) {
                for (ytmItem in section.items) {
                    if (ytmItem.itemType == YtmPassthroughItem.Kind.TRACK) {
                        remoteCandidates.add(
                            CandidateItem(
                                trackKey = TrackKey(ytmItem.id),
                                videoId = ytmItem.id,
                                title = ytmItem.title,
                                artistIds = ytmItem.artistIds,
                                artistNames = ytmItem.artistNames,
                                albumId = ytmItem.albumId,
                                thumbnailUrl = ytmItem.thumbnailUrl,
                                videoType = ytmItem.videoType,
                                isExplicit = ytmItem.isExplicit,
                                isLive = ytmItem.isLive,
                                sourcePool = SlotPool.DISCOVERY,
                                originTag = OriginTag.YTM_PERSONALIZED,
                                originLabel = section.title,
                                ytmRank = ytmRank++,
                            ),
                        )
                    }
                }
            }
        }

        val remoteKeys = remoteCandidates.map { it.trackKey }.distinct()
        val remoteFeatures = if (remoteKeys.isNotEmpty()) {
            runSafeLocal("library.audioFeatures.remote", config.timeouts.localBudgetMs.coerceAtLeast(100L)) {
                library.audioFeatures(remoteKeys)
            }.unwrap(degraded).orEmpty()
        } else {
            emptyMap()
        }

        val mergedFeatures = localPool.audioFeatures + remoteFeatures
        val enrichedRemote = remoteCandidates.map { c ->
            val feat = mergedFeatures[c.trackKey]
            if (feat != null) {
                c.copy(
                    audioFeatures = feat,
                    isLive = c.isLive || feat.isLive,
                    videoType = c.videoType ?: feat.videoType,
                )
            } else {
                c
            }
        }

        // Persist warm remote pool only when fresh remote data arrived so offline failures never wipe cache.
        val hasFreshRemote = enrichedRemote.isNotEmpty() ||
            remoteArtists.isNotEmpty() ||
            !remoteMixes.isNullOrEmpty() ||
            remoteChart != null ||
            newReleaseTracks.isNotEmpty() ||
            mixTracks.isNotEmpty()
        if (hasFreshRemote || (ringBuffer != null && ringBuffer.size() > 0)) {
            runCatching {
                val now = clock.nowEpochMs()
                val prevCache = if (enrichedRemote.isEmpty() || remoteArtists.isEmpty()) {
                    candidateCache.read(config.remoteCandidateCacheTtlMs, now)
                } else {
                    null
                }
                val candidatesToCache = if (enrichedRemote.isNotEmpty()) {
                    enrichedRemote
                } else {
                    prevCache?.candidates.orEmpty()
                }.take(250)
                val artistsToCache = if (remoteArtists.isNotEmpty()) {
                    remoteArtists.distinctBy { it.artistId }
                } else {
                    prevCache?.artists.orEmpty().distinctBy { it.artistId }
                }.take(60)
                candidateCache.write(
                    CachedCandidatePool(
                        cachedAtEpochMs = now,
                        regionCode = regionCode,
                        candidates = candidatesToCache,
                        artists = artistsToCache,
                        mixes = mixes.take(30),
                        chart = chart,
                        discoveryRingBuffer = ringBuffer?.snapshot(now),
                    ),
                )
            }.onFailure { if (it is CancellationException) throw it }
        }

        val ringCandidates = ringBuffer?.candidates().orEmpty()
        HarvestedPool(
            candidates = (localPool.candidates + enrichedRemote + ringCandidates).distinctBy { it.trackKey },
            artists = (localPool.artists + remoteArtists).distinctBy { it.artistId },
            mixes = mixes,
            chart = chart,
            playlists = localPool.playlists,
            ytmSections = ytmSections,
            followedArtists = localPool.followedArtists,
            historyRecords = localPool.historyRecords,
            favoriteTracks = localPool.favoriteTracks,
            audioFeatures = mergedFeatures,
            discoveredRelatedEdges = discoveredEdges,
            degradedProviders = degraded.distinct(),
        )
    }

    suspend fun harvestPositiveSignal(
        seedTrackId: TrackKey,
        seedTitle: String,
        clusterId: Int,
        ringBuffer: DiscoveryRingBuffer,
        localHistoryKeys: Set<TrackKey>,
        vetoedKeys: Set<TrackKey>,
        config: HomeBrainConfig,
        triggerHop2: Boolean,
    ): Boolean {
        val now = clock.nowEpochMs()
        val hop1 = runWithTimeout("catalog.positiveHop1(${seedTrackId.value})", config.timeouts.trackRadioMs) {
            catalog.fetchTrackRadioWithContinuation(seedTrackId, limit = 25)
        }.unwrap(mutableListOf()).orEmpty()
        if (hop1.isEmpty()) return false

        var added = ringBuffer.upsertAll(
            items = hop1.map { it.copy(originLabel = it.originLabel ?: seedTitle.ifBlank { null }) },
            sourceType = HarvestSource.RDAMVM_HOP1,
            seedTrackId = seedTrackId.value,
            hopDistance = 1,
            seedClusterId = clusterId,
            nowEpochMs = now,
            localHistoryKeys = localHistoryKeys,
            vetoedKeys = vetoedKeys,
        )

        if (triggerHop2) {
            // Skip obvious mega-hits at index 0..5; walk from highest-ranked unplayed in 6..12
            val hop2Seed = hop1
                .drop(6)
                .take(7)
                .firstOrNull { it.trackKey !in localHistoryKeys && it.trackKey !in vetoedKeys }
                ?: return added > 0
            val hop2 = runWithTimeout("catalog.positiveHop2(${hop2Seed.trackKey.value})", config.timeouts.trackRadioMs) {
                catalog.fetchTrackRadioWithContinuation(hop2Seed.trackKey, limit = 15)
            }.unwrap(mutableListOf()).orEmpty()
            if (hop2.isNotEmpty()) {
                added += ringBuffer.upsertAll(
                    items = hop2.map { it.copy(originLabel = it.originLabel ?: seedTitle.ifBlank { hop2Seed.title }) },
                    sourceType = HarvestSource.RDAMVM_HOP2,
                    seedTrackId = hop2Seed.trackKey.value,
                    hopDistance = 2,
                    seedClusterId = clusterId,
                    nowEpochMs = clock.nowEpochMs(),
                    localHistoryKeys = localHistoryKeys,
                    vetoedKeys = vetoedKeys,
                )
            }
        }
        return added > 0
    }

    suspend fun harvestCoOccurrencePair(
        trackATitle: String,
        artistA: String,
        trackBTitle: String,
        artistB: String,
        trackAKey: TrackKey,
        trackBKey: TrackKey,
        clusterId: Int,
        ringBuffer: DiscoveryRingBuffer,
        localHistoryKeys: Set<TrackKey>,
        vetoedKeys: Set<TrackKey>,
        config: HomeBrainConfig,
    ): Boolean {
        val neighbors = runWithTimeout("catalog.coOccurrence", config.timeouts.trackRadioMs) {
            catalog.fetchCommunityPlaylistCoOccurrence(
                trackATitle = trackATitle,
                artistA = artistA,
                trackBTitle = trackBTitle,
                artistB = artistB,
                trackAKey = trackAKey,
                trackBKey = trackBKey,
                limit = 15,
            )
        }.unwrap(mutableListOf()).orEmpty()
        if (neighbors.isEmpty()) return false
        return ringBuffer.upsertAll(
            items = neighbors,
            sourceType = HarvestSource.CO_OCCURRENCE_PLAYLIST,
            seedTrackId = trackAKey.value,
            hopDistance = 1,
            seedClusterId = clusterId,
            nowEpochMs = clock.nowEpochMs(),
            localHistoryKeys = localHistoryKeys,
            vetoedKeys = vetoedKeys,
        ) > 0
    }

    internal fun selectPersonaSeeds(
        taste: TasteSnapshot,
        localPool: HarvestedPool,
        nowEpochMs: Long,
        localHourOfDay: Int,
    ): List<PersonaSeed> {
        val poolTracks = (localPool.historyRecords.map { rec ->
            PersonaCandidate(
                trackKey = rec.trackKey,
                title = rec.title,
                artistId = rec.artistIds.firstOrNull(),
                artistName = rec.artistNames.firstOrNull().orEmpty(),
                playedAtMs = rec.playedAtEpochMs,
                playCount = rec.playCount,
                score = (taste.trackScores[rec.trackKey] ?: 0.0) + rec.playCount * 0.25,
                tempoBand = localPool.audioFeatures[rec.trackKey]?.tempoBand ?: TempoBand.UNKNOWN,
            )
        } + localPool.favoriteTracks.map { fav ->
            PersonaCandidate(
                trackKey = fav.trackKey,
                title = fav.title,
                artistId = fav.artistIds.firstOrNull(),
                artistName = fav.artistNames.firstOrNull().orEmpty(),
                playedAtMs = fav.recencyEpochMs ?: 0L,
                playCount = fav.analyticsPlayCount.coerceAtLeast(1),
                score = (taste.trackScores[fav.trackKey] ?: 1.0) + 1.0,
                tempoBand = localPool.audioFeatures[fav.trackKey]?.tempoBand ?: fav.audioFeatures?.tempoBand ?: TempoBand.UNKNOWN,
            )
        })
            .filter { it.trackKey !in taste.vetoedTracks }
            .distinctBy { it.trackKey }

        if (poolTracks.isEmpty()) return emptyList()
        val chosen = ArrayList<PersonaSeed>(4)
        val usedKeys = HashSet<TrackKey>()
        val usedArtists = HashSet<ArtistId>()

        fun pick(cand: PersonaCandidate, clusterId: Int) {
            usedKeys.add(cand.trackKey)
            cand.artistId?.let { usedArtists.add(it) }
            chosen.add(
                PersonaSeed(
                    trackKey = cand.trackKey,
                    title = cand.title,
                    artistId = cand.artistId,
                    artistName = cand.artistName,
                    clusterId = clusterId,
                ),
            )
        }

        // Slot 1: Active Session Anchor (< 6h, or most recent positive track)
        val slot1 = poolTracks
            .filter { it.playedAtMs > 0L && (nowEpochMs - it.playedAtMs) <= 6L * 3_600_000L }
            .maxByOrNull { it.playedAtMs }
            ?: poolTracks.maxByOrNull { it.playedAtMs }
        if (slot1 != null) pick(slot1, clusterId = 1)

        // Slot 2: Circadian Match Anchor (matching hour bucket / TempoBand)
        val targetBucket = CircadianBucket.fromHour(localHourOfDay)
        val preferredTempo = when (targetBucket) {
            CircadianBucket.NIGHT_22_04 -> TempoBand.SLOW
            CircadianBucket.MORNING_05_11, CircadianBucket.AFTERNOON_12_17 -> TempoBand.MID
            CircadianBucket.EVENING_18_21 -> TempoBand.FAST
        }
        val slot2 = poolTracks
            .filter { it.trackKey !in usedKeys && (it.artistId == null || it.artistId !in usedArtists) }
            .maxByOrNull { c ->
                val tempoBonus = if (c.tempoBand == preferredTempo) 1.5 else 0.0
                c.score + tempoBonus
            }
        if (slot2 != null) pick(slot2, clusterId = 2)

        // Slot 3: Contrast Persona Anchor (different TempoBand & distinct artist)
        val existingTempos = setOfNotNull(slot1?.tempoBand, slot2?.tempoBand)
        val slot3 = poolTracks
            .filter { it.trackKey !in usedKeys && (it.artistId == null || it.artistId !in usedArtists) }
            .maxByOrNull { c ->
                val contrastBonus = if (c.tempoBand != TempoBand.UNKNOWN && c.tempoBand !in existingTempos) 2.0 else 0.5
                c.score + contrastBonus
            }
        if (slot3 != null) pick(slot3, clusterId = 3)

        // Slot 4: Dormant Gem Anchor (21-180d untouched, high historical love)
        val dormantMinMs = 21L * 86_400_000L
        val dormantMaxMs = 180L * 86_400_000L
        val slot4 = poolTracks
            .filter { c ->
                c.trackKey !in usedKeys &&
                    c.playedAtMs > 0L &&
                    (nowEpochMs - c.playedAtMs) in dormantMinMs..dormantMaxMs
            }
            .maxByOrNull { it.score }
        if (slot4 != null) pick(slot4, clusterId = 4)

        return chosen
    }

    internal data class PersonaSeed(
        val trackKey: TrackKey,
        val title: String,
        val artistId: ArtistId?,
        val artistName: String,
        val clusterId: Int,
    )

    private data class PersonaCandidate(
        val trackKey: TrackKey,
        val title: String,
        val artistId: ArtistId?,
        val artistName: String,
        val playedAtMs: Long,
        val playCount: Int,
        val score: Double,
        val tempoBand: TempoBand,
    )

    private data class ArtistSeed(
        val artistId: ArtistId,
        val name: String,
        val isAnchor: Boolean,
    )

    companion object {
        private const val RING_BUFFER_STARVATION_THRESHOLD: Int = 120
        private const val RING_BUFFER_STALE_MS: Long = 8L * 3_600_000L
    }

    private class Box<T>(val value: T)

    private suspend fun <T> runSafeLocal(
        name: String,
        timeoutMs: Long,
        block: suspend () -> T,
    ): ProviderOutcome<T> {
        return try {
            val boxed = withTimeoutOrNull(timeoutMs) { Box(block()) }
            if (boxed != null) ProviderOutcome.Ok(boxed.value) else ProviderOutcome.TimedOut(name)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            ProviderOutcome.Failed(name, t.message ?: "unknown")
        }
    }

    private suspend fun <T> runWithTimeout(
        name: String,
        timeoutMs: Long,
        block: suspend () -> ProviderOutcome<T>,
    ): ProviderOutcome<T> {
        return try {
            withTimeoutOrNull(timeoutMs) { block() } ?: ProviderOutcome.TimedOut(name)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            ProviderOutcome.Failed(name, t.message ?: "unknown")
        }
    }

    private fun <T> ProviderOutcome<T>.unwrap(degraded: MutableList<String>): T? = when (this) {
        is ProviderOutcome.Ok -> data
        is ProviderOutcome.Partial -> {
            degraded.add(reason)
            data
        }
        is ProviderOutcome.TimedOut -> {
            degraded.add(provider)
            null
        }
        is ProviderOutcome.Failed -> {
            degraded.add(provider)
            null
        }
    }
}
