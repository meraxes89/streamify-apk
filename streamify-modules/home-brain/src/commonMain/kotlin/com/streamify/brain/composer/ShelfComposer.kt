package com.streamify.brain.composer

import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.ArtistNode
import com.streamify.brain.api.CandidateItem
import com.streamify.brain.api.ChartSummary
import com.streamify.brain.api.DayType
import com.streamify.brain.api.FeedChoiceBudget
import com.streamify.brain.api.FeedDensityTier
import com.streamify.brain.api.GenreId
import com.streamify.brain.api.GenreMixItem
import com.streamify.brain.api.HomeShelf
import com.streamify.brain.api.OriginTag
import com.streamify.brain.api.OutputRoute
import com.streamify.brain.api.PlayRecord
import com.streamify.brain.api.PlaylistSummary
import com.streamify.brain.api.RankedArtistItem
import com.streamify.brain.api.RankedMixItem
import com.streamify.brain.api.RankedPlaylistItem
import com.streamify.brain.api.RankedTrackItem
import com.streamify.brain.api.Reason
import com.streamify.brain.api.ScoreBreakdown
import com.streamify.brain.api.ShelfFramingKey
import com.streamify.brain.api.SlotPool
import com.streamify.brain.api.SpeedDialItem
import com.streamify.brain.api.SpeedDialKind
import com.streamify.brain.api.TasteCore
import com.streamify.brain.api.TasteSnapshot
import com.streamify.brain.api.TrackKey
import com.streamify.brain.api.YtmPassthroughSection
import com.streamify.brain.config.HomeBrainConfig
import com.streamify.brain.config.ShelfSpec
import com.streamify.brain.config.SimilarityPolicy
import com.streamify.brain.config.SlotRule
import com.streamify.brain.config.SpatialShelfPolicy
import com.streamify.brain.config.SpeedDialPlacement
import com.streamify.brain.config.SpeedDialSpec
import com.streamify.brain.spi.ExposureKind
import com.streamify.brain.spi.ExposureRecord
import com.streamify.brain.spi.IdentityResolver
import com.streamify.brain.taste.SessionContext
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.pow

private const val MS_PER_HOUR = 3_600_000.0

internal class ShelfComposer {
    fun compose(
        rankedTracks: List<RankedTrackItem>,
        artists: List<ArtistNode>,
        mixes: List<GenreMixItem>,
        chart: ChartSummary?,
        playlists: List<PlaylistSummary>,
        ytmSections: List<YtmPassthroughSection>,
        taste: TasteSnapshot,
        tasteCore: TasteCore,
        localHourOfDay: Int,
        regionCode: String,
        isYouTubeLoggedIn: Boolean,
        config: HomeBrainConfig,
        identityResolver: IdentityResolver? = null,
        sessionContext: SessionContext? = null,
        outputRoute: OutputRoute = OutputRoute.UNKNOWN,
        dayType: DayType = DayType.WEEKDAY,
        shelfAffinityScores: Map<String, Double> = emptyMap(),
        quickPicksSpec: ShelfSpec = config.quickPicksShelf,
        history: List<PlayRecord> = emptyList(),
        followedArtists: List<ArtistNode> = emptyList(),
        speedDialSpec: SpeedDialSpec = config.speedDialShelf,
        nowEpochMs: Long = 0L,
        speedDialRotationSeed: Long = 0L,
        feedChoiceBudget: FeedChoiceBudget? = null,
        framingKey: ShelfFramingKey? = null,
        exposures: List<ExposureRecord> = emptyList(),
        nowPlayingTrackKey: TrackKey? = null,
        unclickedImpressionsByTrack: Map<TrackKey, Int> = emptyMap(),
    ): List<HomeShelf> {
        val shelves = ArrayList<HomeShelf>()
        val secondaryShelves = ArrayList<HomeShelf>()
        val spatial = if (config.spatialShelves.enabled && nowEpochMs > 0L) {
            buildSpatialContext(
                rankedTracks = rankedTracks,
                history = history,
                exposures = exposures,
                nowEpochMs = nowEpochMs,
                nowPlayingTrackKey = nowPlayingTrackKey,
                policy = config.spatialShelves,
                identityResolver = identityResolver,
            )
        } else {
            SpatialShelfContext.EMPTY
        }
        val activeNowTracks = spatial.activeNowTracks
        val speedDialRanked = if (activeNowTracks.isEmpty()) {
            rankedTracks
        } else {
            rankedTracks.filter { it.candidate.trackKey !in activeNowTracks }
        }
        val speedDialHistory = if (activeNowTracks.isEmpty()) {
            history
        } else {
            history.filter { it.trackKey !in activeNowTracks }
        }

        val knownArtistThumbnails = HashMap<ArtistId, String>(artists.size)
        for (artistNode in artists) {
            val thumb = artistNode.thumbnailUrl?.takeIf { it.isNotBlank() } ?: continue
            knownArtistThumbnails[artistNode.artistId] = thumb
        }
        val speedDialItems = composeSpeedDial(
            rankedTracks = speedDialRanked,
            history = speedDialHistory,
            playlists = playlists,
            artists = followedArtists,
            taste = taste,
            spec = speedDialSpec,
            nowEpochMs = nowEpochMs,
            knownArtistThumbnails = knownArtistThumbnails,
            rotationSeed = speedDialRotationSeed,
            dormantGemTracks = spatial.dormantGemTracks,
            dormantGemQuota = if (config.spatialShelves.enabled) config.spatialShelves.speedDialDormantGemSlots else 0,
        )
        val speedDialIds = speedDialItems.mapTo(HashSet()) { it.id }
        val suppressionAliases = speedDialSpec.ytmTitleSuppressionAliases
            .map { normalizeShelfTitle(it) }
            .filter { it.isNotEmpty() }
            .toSet()
        val suppressedYtmSections = if (isYouTubeLoggedIn) {
            ytmSections.filter { isSpeedDialDuplicate(it, speedDialIds, suppressionAliases) }
        } else {
            emptyList()
        }

        fun addSpeedDial() {
            val budgetedSpeedDial = if (feedChoiceBudget != null) {
                speedDialItems.take(feedChoiceBudget.speedDialVisibleBudget)
            } else {
                speedDialItems
            }
            if (budgetedSpeedDial.isNotEmpty()) {
                shelves.add(
                    HomeShelf.SpeedDialShelf(
                        id = speedDialSpec.id,
                        title = speedDialSpec.title,
                        items = budgetedSpeedDial,
                        suppressedYtmDuplicate = suppressedYtmSections.isNotEmpty(),
                    ),
                )
            }
        }

        if (speedDialSpec.placement == SpeedDialPlacement.BEFORE_QUICK_PICKS) addSpeedDial()

        val effectiveQuickSpec = if (feedChoiceBudget != null) {
            quickPicksSpec.copy(targetCount = minOf(quickPicksSpec.targetCount, feedChoiceBudget.quickPicksVisibleBudget))
        } else {
            quickPicksSpec
        }
        val quickPicksPool = rankedTracks.filter { item ->
            val key = item.candidate.trackKey
            if (key in activeNowTracks) return@filter false
            if (item.breakdown.fatigueMultiplier <= 0.0) return@filter false
            if (config.spatialShelves.enabled && nowEpochMs > 0L) {
                if (key in spatial.quickPicksVetoedTracks) return@filter false
                if (item.candidate.sourcePool == SlotPool.FAMILIAR && key in spatial.activeRotationTracks) {
                    return@filter false
                }
                if (spatial.quickPicksVetoedArtistKeys.isNotEmpty()) {
                    val artistKeys = identityResolver?.canonicalArtistKeys(
                        item.candidate.artistIds,
                        item.candidate.artistNames,
                    ) ?: item.candidate.artistIds.map { "id:${it.value}" }.toSet()
                    if (artistKeys.any { it in spatial.quickPicksVetoedArtistKeys }) return@filter false
                }
                return@filter true
            }
            item.breakdown.fatigueMultiplier > 0.0
        }
        val quickPicksItems = composeQuickPicks(
            ranked = quickPicksPool,
            spec = effectiveQuickSpec,
            identityResolver = identityResolver,
            similarityPolicy = config.similarity,
            forbidFamiliarBackfill = config.spatialShelves.enabled && nowEpochMs > 0L,
            unclickedImpressionsByTrack = unclickedImpressionsByTrack,
        )
        if (quickPicksItems.isNotEmpty()) {
            val quickPicksSubtitle = resolveShelfSubtitleReason(
                items = quickPicksItems,
                sessionContext = sessionContext,
                localHourOfDay = localHourOfDay,
            )
            shelves.add(
                HomeShelf.QuickPicksShelf(
                    id = effectiveQuickSpec.id,
                    title = effectiveQuickSpec.title,
                    items = quickPicksItems,
                    subtitleReason = quickPicksSubtitle,
                    framingKey = framingKey,
                ),
            )
        }

        if (speedDialSpec.placement == SpeedDialPlacement.AFTER_QUICK_PICKS) addSpeedDial()

        if (feedChoiceBudget?.tier == FeedDensityTier.EXHALED) {
            return shelves.take(feedChoiceBudget.maxTotalShelves)
        }

        // When signed into YouTube, YTM's personalized shelves follow immediately after Quick Picks,
        // suppressing YTM's duplicate "Quick picks" and "Speed dial" shelves plus tracks already
        // promoted above.
        if (isYouTubeLoggedIn && ytmSections.isNotEmpty()) {
            val quickPickTrackKeys = quickPicksItems.mapTo(HashSet()) { it.candidate.trackKey.value }
            var ytmIdx = 0
            val maxYtmItems = feedChoiceBudget?.secondaryShelfMaxItems ?: Int.MAX_VALUE
            val maxTotal = feedChoiceBudget?.maxTotalShelves ?: Int.MAX_VALUE
            for (sec in ytmSections) {
                if (shelves.size >= maxTotal) break
                if (sec in suppressedYtmSections) continue
                val isDuplicateQuickPicks =
                    sec.title.equals(config.quickPicksShelf.title, ignoreCase = true) ||
                        sec.title.equals("Quick picks", ignoreCase = true)
                if (isDuplicateQuickPicks) continue
                val filteredItems = sec.items.filterNot { item ->
                    item.itemType == com.streamify.brain.api.YtmPassthroughItem.Kind.TRACK &&
                        item.id in quickPickTrackKeys
                }.take(maxYtmItems)
                if (filteredItems.isEmpty()) continue
                shelves.add(
                    HomeShelf.YtmPassthroughShelf(
                        id = "ytm_${ytmIdx++}_${sec.browseId ?: sec.title.lowercase().replace(' ', '_')}",
                        title = sec.title,
                        subtitle = sec.subtitle,
                        thumbnailUrl = sec.thumbnailUrl,
                        browseId = sec.browseId,
                        params = sec.params,
                        items = filteredItems,
                    ),
                )
            }
        }

        // "New releases for you": fresh releases from known/related/anchor artists. Rendered only
        // when the harvester actually surfaced new-release candidates so logged-out users with an
        // empty funnel see nothing rather than an empty shelf.
        val secItemCap = feedChoiceBudget?.secondaryShelfMaxItems
        val newReleaseItems = rankedTracks
            .filter {
                OriginTag.NEW_RELEASE in it.originTags &&
                    it.breakdown.fatigueMultiplier > 0.0 &&
                    it.candidate.trackKey !in activeNowTracks
            }
            .let { picks -> enforceArtistDiversity(picks, config.newReleasesShelf, identityResolver) }
            .take(minOf(config.newReleasesShelf.targetCount, secItemCap ?: Int.MAX_VALUE))
        if (newReleaseItems.isNotEmpty()) {
            secondaryShelves.add(
                HomeShelf.NewReleasesShelf(
                    id = config.newReleasesShelf.id,
                    title = config.newReleasesShelf.title,
                    items = newReleaseItems,
                ),
            )
        }

        val artistItems = composeArtists(
            artists = artists,
            taste = taste,
            tasteCore = tasteCore,
            localHourOfDay = localHourOfDay,
            regionCode = regionCode,
            spec = config.artistCarouselShelf,
            identityResolver = identityResolver,
        )
        if (artistItems.isNotEmpty()) {
            secondaryShelves.add(
                HomeShelf.ArtistCarouselShelf(
                    id = config.artistCarouselShelf.id,
                    title = config.artistCarouselShelf.title,
                    artists = artistItems,
                ),
            )
        }

        val mixItems = composeMixes(
            mixes = mixes,
            taste = taste,
            spec = config.mixGridShelf,
        )
        if (mixItems.isNotEmpty()) {
            secondaryShelves.add(
                HomeShelf.MixGridShelf(
                    id = config.mixGridShelf.id,
                    title = config.mixGridShelf.title,
                    mixes = mixItems,
                ),
            )
        }

        val chartShelf = composeChartShelf(
            chart = chart,
            rankedTracks = rankedTracks,
            artists = artistItems,
            regionCode = regionCode,
            spec = config.chartShelf,
        )
        if (chartShelf != null) {
            secondaryShelves.add(chartShelf)
        }

        val playlistItems = composePlaylists(
            playlists = playlists,
            taste = taste,
            spec = config.playlistShelf,
        )
        if (playlistItems.isNotEmpty()) {
            val playlistTracks = rankedTracks
                .filter { OriginTag.PERSONAL_PLAYLIST in it.originTags && it.breakdown.fatigueMultiplier > 0.0 }
                .take(10)
            secondaryShelves.add(
                HomeShelf.PlaylistShelf(
                    id = config.playlistShelf.id,
                    title = config.playlistShelf.title,
                    playlists = playlistItems,
                    highlightTracks = playlistTracks,
                ),
            )
        }

        if (config.spatialShelves.enabled && nowEpochMs > 0L) {
            val usedInTopShelves = HashSet<TrackKey>(quickPicksItems.size + speedDialItems.size)
            quickPicksItems.forEach { usedInTopShelves.add(it.candidate.trackKey) }
            speedDialItems.forEach { if (it.kind == SpeedDialKind.TRACK) usedInTopShelves.add(TrackKey(it.id)) }

            val microVibes = composeMicroVibeShelves(
                rankedTracks = rankedTracks,
                excludedTracks = usedInTopShelves + spatial.quickPicksVetoedTracks + activeNowTracks,
                dormantGemTracks = spatial.dormantGemTracks,
                maxShelves = config.spatialShelves.microVibeMaxShelves,
                itemsPerShelf = minOf(config.spatialShelves.microVibeItemsPerShelf, secItemCap ?: Int.MAX_VALUE),
                identityResolver = identityResolver,
            )
            secondaryShelves.addAll(microVibes)

            val jumpBackInItems = rankedTracks
                .filter {
                    it.candidate.trackKey in spatial.jumpBackInTracks &&
                        it.candidate.trackKey !in activeNowTracks
                }
                .take(minOf(12, secItemCap ?: Int.MAX_VALUE))
            if (jumpBackInItems.isNotEmpty()) {
                secondaryShelves.add(
                    HomeShelf.JumpBackInShelf(
                        id = "jump_back_in",
                        title = "Jump back in",
                        items = jumpBackInItems,
                    ),
                )
            }
        }

        val rankedSecondary = secondaryShelves.sortedByDescending { shelf ->
            scoreSecondaryShelf(
                shelf = shelf,
                dayType = dayType,
                outputRoute = outputRoute,
                sessionContext = sessionContext,
                shelfAffinityScores = shelfAffinityScores,
            )
        }
        val remainingSlots = if (feedChoiceBudget != null) {
            (feedChoiceBudget.maxTotalShelves - shelves.size).coerceAtLeast(0)
        } else {
            rankedSecondary.size
        }
        shelves.addAll(rankedSecondary.take(remainingSlots))
        return shelves
    }

    private fun resolveShelfSubtitleReason(
        items: List<RankedTrackItem>,
        sessionContext: SessionContext?,
        localHourOfDay: Int,
    ): Reason? {
        val topReasons = items.take(4).map { it.reason }
        return when {
            Reason.BecauseYouLooped in topReasons -> Reason.BecauseYouLooped
            sessionContext?.isActive == true && Reason.CurrentVibeMatch in topReasons -> Reason.CurrentVibeMatch
            Reason.RestedFavorite in topReasons -> Reason.RestedFavorite
            (localHourOfDay >= 22 || localHourOfDay <= 4) && Reason.LateNightCluster in topReasons -> Reason.LateNightCluster
            else -> null
        }
    }

    private fun scoreSecondaryShelf(
        shelf: HomeShelf,
        dayType: DayType,
        outputRoute: OutputRoute,
        sessionContext: SessionContext?,
        shelfAffinityScores: Map<String, Double>,
    ): Double {
        val basePriority = when (shelf) {
            is HomeShelf.MicroVibeShelf -> 6.0
            is HomeShelf.NewReleasesShelf -> 5.0
            is HomeShelf.ArtistCarouselShelf -> 4.0
            is HomeShelf.MixGridShelf -> 3.0
            is HomeShelf.JumpBackInShelf -> 2.5
            is HomeShelf.ChartShelf -> 2.0
            is HomeShelf.PlaylistShelf -> 1.0
            is HomeShelf.QuickPicksShelf,
            is HomeShelf.SpeedDialShelf,
            is HomeShelf.YtmPassthroughShelf,
            -> 10.0
        }
        val contextBoost = when (shelf) {
            is HomeShelf.MixGridShelf ->
                (if (sessionContext?.skipStreakTemperature ?: 0.0 > 0.3) 2.5 else 0.0) +
                    (if (outputRoute == OutputRoute.CAR_BT || outputRoute == OutputRoute.HEADPHONES) 1.0 else 0.0)
            is HomeShelf.PlaylistShelf ->
                if (outputRoute == OutputRoute.CAR_BT || dayType == DayType.WEEKEND) 1.8 else 0.0
            is HomeShelf.NewReleasesShelf ->
                if (sessionContext?.skipStreakTemperature ?: 0.0 > 0.5) -1.5 else 0.5
            is HomeShelf.ChartShelf ->
                if (dayType == DayType.WEEKEND) 1.2 else 0.0
            else -> 0.0
        }
        val ctrScore = (shelfAffinityScores[shelf.id] ?: 0.0).coerceIn(-4.0, 4.0)
        return basePriority + contextBoost + ctrScore
    }

    /**
     * Mixed-kind "jump back in" shelf: albums grouped from history (only when the album has a
     * structurally valid YTM browse id), direct tracks otherwise, plus personal playlists and
     * followed artists. Every candidate is ranked by taste affinity and recency, then deduped by
     * `(kind, id)` and artwork before the kind-share cap and the item cap are applied.
     */
    internal fun composeSpeedDial(
        rankedTracks: List<RankedTrackItem>,
        history: List<PlayRecord>,
        playlists: List<PlaylistSummary>,
        artists: List<ArtistNode>,
        taste: TasteSnapshot,
        spec: SpeedDialSpec,
        nowEpochMs: Long,
        knownArtistThumbnails: Map<ArtistId, String> = emptyMap(),
        rotationSeed: Long = 0L,
        dormantGemTracks: Set<TrackKey> = emptySet(),
        dormantGemQuota: Int = 0,
    ): List<SpeedDialItem> {
        if (!spec.enabled) return emptyList()
        val byTrack = rankedTracks.associateBy { it.candidate.trackKey }
        val items = ArrayList<SpeedDialItem>()

        // Albums: promote a history group only when albumId is a real YTM album browse id;
        // anything else falls through to a direct TRACK tile so a tap never dead-ends.
        history
            .filter { isValidAlbumBrowseId(it.albumId) }
            .groupBy { it.albumId.orEmpty() }
            .forEach { (albumId, rows) ->
                val latest = rows.maxByOrNull { it.playedAtEpochMs } ?: return@forEach
                val seed = rows.asSequence()
                    .map { byTrack[it.trackKey] ?: it.toFallbackRankedTrack() }
                    .maxByOrNull { it.score }
                items.add(
                    SpeedDialItem(
                        kind = SpeedDialKind.ALBUM,
                        id = albumId,
                        title = latest.albumName?.takeIf { it.isNotBlank() } ?: latest.title,
                        subtitle = latest.artistNames.firstOrNull()?.takeIf { it.isNotBlank() },
                        thumbnailUrl = latest.thumbnailUrl ?: seed?.candidate?.thumbnailUrl,
                        seedTrack = seed,
                        tasteScore = rows.sumOf { (taste.trackScores[it.trackKey] ?: 0.0).coerceAtLeast(0.0) },
                        lastPlayedEpochMs = latest.playedAtEpochMs,
                    ),
                )
            }

        val seenTrackKeys = HashSet<TrackKey>()
        history
            .filter { !isValidAlbumBrowseId(it.albumId) }
            .groupBy { it.trackKey }
            .forEach { (trackKey, rows) ->
                val latest = rows.maxByOrNull { it.playedAtEpochMs } ?: return@forEach
                seenTrackKeys.add(trackKey)
                items.add(
                    SpeedDialItem(
                        kind = SpeedDialKind.TRACK,
                        id = trackKey.value,
                        title = latest.title,
                        subtitle = latest.artistNames.firstOrNull()?.takeIf { it.isNotBlank() },
                        thumbnailUrl = latest.thumbnailUrl ?: byTrack[trackKey]?.candidate?.thumbnailUrl,
                        seedTrack = byTrack[trackKey] ?: latest.toFallbackRankedTrack(),
                        tasteScore = (taste.trackScores[trackKey] ?: 0.0).coerceAtLeast(0.0),
                        lastPlayedEpochMs = latest.playedAtEpochMs,
                    ),
                )
            }

        // Include HomeBrain-ranked tracks not already represented as history tracks when the user
        // has Speed Dial activity (history/playlists/followed artists), so Speed Dial surfaces
        // personalized songs instead of filling up with artists.
        if (history.isNotEmpty() || playlists.isNotEmpty() || artists.isNotEmpty()) {
            rankedTracks.forEach { ranked ->
                val trackKey = ranked.candidate.trackKey
                if (trackKey !in seenTrackKeys) {
                    seenTrackKeys.add(trackKey)
                    items.add(
                        SpeedDialItem(
                            kind = SpeedDialKind.TRACK,
                            id = trackKey.value,
                            title = ranked.candidate.title,
                            subtitle = ranked.candidate.artistNames.firstOrNull()?.takeIf { it.isNotBlank() },
                            thumbnailUrl = ranked.candidate.thumbnailUrl,
                            seedTrack = ranked,
                            tasteScore = maxOf(ranked.score, taste.trackScores[trackKey] ?: 0.0).coerceAtLeast(0.0),
                            lastPlayedEpochMs = ranked.candidate.recencyEpochMs ?: 0L,
                        ),
                    )
                }
            }
        }

        playlists
            .distinctBy { it.playlistId }
            .forEach { pl ->
                val resolvedThumb =
                    pl.thumbnailUrl?.takeIf { it.isNotBlank() }
                        ?: pl.previewTracks.firstOrNull { !it.thumbnailUrl.isNullOrBlank() }?.thumbnailUrl
                items.add(
                    SpeedDialItem(
                        kind = SpeedDialKind.PLAYLIST,
                        id = pl.playlistId.value,
                        title = pl.title,
                        thumbnailUrl = resolvedThumb,
                        tasteScore = pl.trackKeys.sumOf { (taste.trackScores[it] ?: 0.0).coerceAtLeast(0.0) },
                        lastPlayedEpochMs = pl.updatedAtEpochMs,
                    ),
                )
            }

        // Artists: followed artists first, then artists seen in history (never the whole
        // related-artist pool, which is discovery, not "jump back in").
        val artistSeeds = LinkedHashMap<ArtistId, Pair<String, String?>>()
        for (node in artists) {
            val thumb = node.thumbnailUrl?.takeIf { it.isNotBlank() } ?: knownArtistThumbnails[node.artistId]
            artistSeeds[node.artistId] = node.name to thumb
        }
        for (rec in history) {
            for ((index, artistId) in rec.artistIds.withIndex()) {
                if (artistId !in artistSeeds) {
                    // Hydrate from HomeBrain's catalog/artist pool when available; otherwise keep
                    // null rather than reusing the track's cover.
                    artistSeeds[artistId] =
                        (rec.artistNames.getOrNull(index) ?: artistId.value) to knownArtistThumbnails[artistId]
                }
            }
        }
        artistSeeds.forEach { (artistId, seed) ->
            items.add(
                SpeedDialItem(
                    kind = SpeedDialKind.ARTIST,
                    id = artistId.value,
                    title = seed.first,
                    thumbnailUrl = seed.second,
                    tasteScore = (taste.artistScores[artistId] ?: 0.0).coerceAtLeast(0.0),
                ),
            )
        }

        val now = nowEpochMs.takeIf { it > 0L }
            ?: items.maxOfOrNull { it.lastPlayedEpochMs }?.takeIf { it > 0L }
            ?: 0L
        val halfLifeMs = (spec.recencyHalfLifeHours * MS_PER_HOUR).coerceAtLeast(1.0)
        fun rankScore(item: SpeedDialItem): Double {
            val recency = if (item.lastPlayedEpochMs > 0L && now > 0L) {
                val ageMs = (now - item.lastPlayedEpochMs).coerceAtLeast(0L).toDouble()
                exp(-ageMs / halfLifeMs)
            } else {
                0.0
            }
            val kindPrior = when (item.kind) {
                SpeedDialKind.ALBUM -> 0.30
                SpeedDialKind.PLAYLIST -> 0.24
                SpeedDialKind.TRACK -> 0.22
                SpeedDialKind.ARTIST -> 0.08
            }
            val rotationBoost = if (rotationSeed != 0L) {
                deterministicUnitHash(rotationSeed, item.slotKey) * 2.5
            } else {
                0.0
            }
            val missingThumbPenalty = if (item.thumbnailUrl.isNullOrBlank()) -0.25 else 0.0
            return item.tasteScore.coerceAtMost(10.0) * 0.5 + recency * 1.2 + kindPrior + rotationBoost + missingThumbPenalty
        }

        val ranked = items
            .filter { it.id.isNotBlank() && it.title.isNotBlank() }
            .distinctBy { it.kind to it.id }
            .sortedWith(compareByDescending<SpeedDialItem> { rankScore(it) }.thenBy { it.slotKey })
        if (ranked.isEmpty()) return emptyList()

        val target = minOf(spec.maxItems, ranked.size)
        val kindCap = max(1, (target * spec.maxKindShare.toDouble()).toInt())
        val artistCap = max(1, (target * spec.maxArtistShare.toDouble()).toInt())
        val selected = ArrayList<SpeedDialItem>(target)
        val seenThumbnails = HashSet<String>()
        val perKind = HashMap<SpeedDialKind, Int>()

        fun thumbnailAvailable(item: SpeedDialItem): Boolean {
            val thumb = item.thumbnailUrl?.takeIf { it.isNotBlank() } ?: return true
            return thumb !in seenThumbnails
        }

        fun take(item: SpeedDialItem) {
            selected.add(item)
            perKind[item.kind] = (perKind[item.kind] ?: 0) + 1
            item.thumbnailUrl?.takeIf { it.isNotBlank() }?.let { seenThumbnails.add(it) }
        }

        if (dormantGemQuota > 0 && dormantGemTracks.isNotEmpty()) {
            var dormantAdded = 0
            for (item in ranked) {
                if (dormantAdded >= dormantGemQuota || selected.size >= target) break
                val trackKey = item.seedTrack?.candidate?.trackKey
                if (item.kind == SpeedDialKind.TRACK && trackKey != null && trackKey in dormantGemTracks) {
                    if (!thumbnailAvailable(item)) continue
                    if ((perKind[item.kind] ?: 0) >= kindCap) continue
                    take(item)
                    dormantAdded++
                }
            }
        }

        for (item in ranked) {
            if (selected.size >= target) break
            if (item in selected) continue
            if (!thumbnailAvailable(item)) continue
            val capForKind = if (item.kind == SpeedDialKind.ARTIST) artistCap else kindCap
            if ((perKind[item.kind] ?: 0) >= capForKind) continue
            take(item)
        }
        val distinctPoolKinds = ranked.map { it.kind }.distinct().size
        // Trim lowest-ranked excess items only when >= 3 kinds exist in the pool (where
        // maxKindShare + maxKindShare + maxArtistShare >= 1.0 is mathematically satisfiable);
        // for 2-kind pools (e.g. TRACK + ARTIST), fill remaining slots with non-artist items
        // after capping artists so the shelf is never collapsed down to minItemsToDisplay (3).
        if (distinctPoolKinds >= 3 && selected.map { it.kind }.distinct().size >= 3) {
            while (selected.size > spec.minItemsToDisplay) {
                val maxArtists = max(1, (selected.size * spec.maxArtistShare.toDouble()).toInt())
                val maxOther = max(1, (selected.size * spec.maxKindShare.toDouble()).toInt())
                val overArtist = (perKind[SpeedDialKind.ARTIST] ?: 0) > maxArtists
                val overKind =
                    if (overArtist) {
                        SpeedDialKind.ARTIST
                    } else {
                        SpeedDialKind.entries.firstOrNull { kind ->
                            kind != SpeedDialKind.ARTIST && (perKind[kind] ?: 0) > maxOther
                        }
                    }
                if (overKind == null) break
                val idx = selected.indexOfLast { it.kind == overKind }
                if (idx < 0) break
                selected.removeAt(idx)
                perKind[overKind] = ((perKind[overKind] ?: 1) - 1).coerceAtLeast(0)
            }
        } else if (distinctPoolKinds == 2 && selected.size < target) {
            // Fill remaining capacity with non-artist items (or capped artists) so 2-kind libraries
            // still populate a full Speed Dial shelf instead of starving at 3-5 items.
            for (item in ranked) {
                if (selected.size >= target) break
                if (item in selected) continue
                if (!thumbnailAvailable(item)) continue
                if (item.kind == SpeedDialKind.ARTIST) {
                    val maxArtists = max(1, ((selected.size + 1) * spec.maxArtistShare.toDouble()).toInt())
                    if ((perKind[SpeedDialKind.ARTIST] ?: 0) >= maxArtists) continue
                }
                take(item)
            }
            while (selected.size > spec.minItemsToDisplay) {
                val maxArtists = max(1, (selected.size * spec.maxArtistShare.toDouble()).toInt())
                if ((perKind[SpeedDialKind.ARTIST] ?: 0) <= maxArtists) break
                val idx = selected.indexOfLast { it.kind == SpeedDialKind.ARTIST }
                if (idx < 0) break
                selected.removeAt(idx)
                perKind[SpeedDialKind.ARTIST] = ((perKind[SpeedDialKind.ARTIST] ?: 1) - 1).coerceAtLeast(0)
            }
        }
        // The kind cap must never starve the shelf below the minimum: a tiny mixed pool
        // (e.g. 1 track + 2 artists) would otherwise disappear entirely.
        if (selected.size < spec.minItemsToDisplay) {
            for (item in ranked) {
                if (selected.size >= spec.minItemsToDisplay) break
                if (item in selected) continue
                if (!thumbnailAvailable(item)) continue
                take(item)
            }
        }
        // Relax the kind cap only for single-kind libraries, where the cap would starve the shelf.
        if (selected.size < target && ranked.map { it.kind }.distinct().size < 2) {
            for (item in ranked) {
                if (selected.size >= target) break
                if (item in selected) continue
                if (!thumbnailAvailable(item)) continue
                take(item)
            }
        }
        return if (selected.size < spec.minItemsToDisplay) emptyList() else selected
    }

    private fun deterministicUnitHash(seed: Long, key: String): Double {
        var h = seed xor -7046029254386353131L
        for (ch in key) {
            h = (h * 1099511628211L) xor ch.code.toLong()
        }
        h = h xor (h ushr 33)
        h *= -49064778989728563L
        h = h xor (h ushr 33)
        val positive = (h ushr 11) and 0x1FFFFFL
        return positive.toDouble() / 0x1FFFFFL.toDouble()
    }

    private fun normalizeShelfTitle(value: String): String = buildString {
        for (c in value) if (c.isLetterOrDigit()) append(c.lowercaseChar())
    }

    private fun isValidAlbumBrowseId(albumId: String?): Boolean =
        albumId?.trim()?.startsWith("MPRE") == true

    private fun isSpeedDialDuplicate(
        section: YtmPassthroughSection,
        speedDialIds: Set<String>,
        normalizedAliases: Set<String>,
    ): Boolean {
        val normalizedTitle = normalizeShelfTitle(section.title)
        if (normalizedTitle.isNotEmpty() && normalizedTitle in normalizedAliases) return true
        val ids = section.items.map { it.id }.filter { it.isNotBlank() }
        if (ids.isEmpty() || speedDialIds.isEmpty()) return false
        return ids.count { it in speedDialIds }.toDouble() / ids.size >= 0.5
    }

    private fun PlayRecord.toFallbackRankedTrack(): RankedTrackItem = RankedTrackItem(
        candidate = CandidateItem(
            trackKey = trackKey,
            videoId = videoId,
            title = title,
            artistIds = artistIds,
            artistNames = artistNames,
            albumId = albumId,
            albumName = albumName,
            thumbnailUrl = thumbnailUrl,
            durationSeconds = durationSeconds,
            genres = genres,
            videoType = videoType,
            isLive = isLive,
            sourcePool = SlotPool.FAMILIAR,
            originTag = OriginTag.LISTENING_HISTORY,
            recencyEpochMs = playedAtEpochMs,
        ),
        score = 0.0,
        breakdown = ScoreBreakdown(
            total = 0.0,
            components = emptyMap(),
            fatigueMultiplier = 1.0,
            dominantReason = Reason.RecentlyPlayed,
        ),
        reason = Reason.RecentlyPlayed,
    )

    internal fun composeQuickPicks(
        ranked: List<RankedTrackItem>,
        spec: ShelfSpec,
        identityResolver: IdentityResolver? = null,
        similarityPolicy: SimilarityPolicy = SimilarityPolicy(),
        forbidFamiliarBackfill: Boolean = false,
        unclickedImpressionsByTrack: Map<TrackKey, Int> = emptyMap(),
    ): List<RankedTrackItem> {
        if (ranked.isEmpty() || spec.targetCount <= 0) return emptyList()

        val eligibleRaw = ranked.filter { it.candidate.originTag in spec.allowedOrigins || it.originTags.any { o -> o in spec.allowedOrigins } }
        if (eligibleRaw.isEmpty()) return emptyList()
        val eligible = if (unclickedImpressionsByTrack.isEmpty()) {
            eligibleRaw
        } else {
            eligibleRaw
                .map { item ->
                    val count = (unclickedImpressionsByTrack[item.candidate.trackKey] ?: 0).coerceAtLeast(0)
                    if (count == 0) item else item.copy(score = item.score * 0.82.pow(count.toDouble()))
                }
                .sortedByDescending { it.score }
        }

        val target = minOf(spec.targetCount, eligible.size)
        val quotas = allocateQuotasLargestRemainder(target, spec.slotRules)
        val pools = SlotPool.entries.associateWith { pool ->
            eligible.filter { it.candidate.sourcePool == pool }.toMutableList()
        }

        val selected = ArrayList<RankedTrackItem>(target)
        val selectedKeys = HashSet<TrackKey>(target)
        // Canonical artist usage: canonical key -> slots taken. maxPerArtist counts one human
        // artist once regardless of which ID variant (official/Topic) or bare name each item used.
        val artistCounts = HashMap<String, Int>()
        val usedPerPool = SlotPool.entries.associateWith { 0 }.toMutableMap()
        val maxRelevance = eligible.maxOfOrNull { it.score }?.takeIf { it > 0.0 } ?: 1.0

        val slotOrder = interleaveSlotSchedule(quotas, spec.slotRules)
        val rulesByPool = spec.slotRules.associateBy { it.pool }

        fun candidateArtistKeys(item: RankedTrackItem): Set<String> =
            identityResolver?.canonicalArtistKeys(item.candidate.artistIds, item.candidate.artistNames)
                ?: item.candidate.artistIds.map { "id:${it.value}" }.toSet()

        val hasNonFamiliarPool = (pools[SlotPool.DISCOVERY]?.size ?: 0) + (pools[SlotPool.FRESHNESS]?.size ?: 0) > 0
        val effectiveForbidFamiliarBackfill = forbidFamiliarBackfill && hasNonFamiliarPool
        for (desiredPool in slotOrder) {
            if (selected.size >= target) break
            val cascade = buildList {
                add(desiredPool)
                rulesByPool[desiredPool]?.backfillOrder?.forEach { pool ->
                    if (effectiveForbidFamiliarBackfill && desiredPool != SlotPool.FAMILIAR && pool == SlotPool.FAMILIAR) {
                        return@forEach
                    }
                    if (pool !in this) add(pool)
                }
                SlotPool.entries.forEach { pool ->
                    if (effectiveForbidFamiliarBackfill && desiredPool != SlotPool.FAMILIAR && pool == SlotPool.FAMILIAR) {
                        return@forEach
                    }
                    if (pool !in this) add(pool)
                }
            }

            var picked: RankedTrackItem? = null
            var pickedFromPool: SlotPool? = null

            // Pass 1: strict diversity (maxPerArtist + maxConsecutiveSameGenre)
            for (pool in cascade) {
                val list = pools[pool].orEmpty()
                val choice = pickBestMmr(
                    poolCandidates = list,
                    selected = selected,
                    selectedKeys = selectedKeys,
                    artistCounts = artistCounts,
                    maxPerArtist = spec.maxPerArtist,
                    maxConsecutiveSameGenre = spec.maxConsecutiveSameGenre,
                    sameAlbumPenalty = spec.sameAlbumPenalty,
                    mmrLambda = spec.mmrLambda,
                    maxRelevance = maxRelevance,
                    similarityPolicy = similarityPolicy,
                    candidateArtistKeys = ::candidateArtistKeys,
                )
                if (choice != null) {
                    picked = choice
                    pickedFromPool = pool
                    break
                }
            }

            // Pass 2: relax genre streak if needed to avoid starving slots
            if (picked == null) {
                for (pool in cascade) {
                    val choice = pickBestMmr(
                        poolCandidates = pools[pool].orEmpty(),
                        selected = selected,
                        selectedKeys = selectedKeys,
                        artistCounts = artistCounts,
                        maxPerArtist = spec.maxPerArtist,
                        maxConsecutiveSameGenre = Int.MAX_VALUE,
                        sameAlbumPenalty = spec.sameAlbumPenalty,
                        mmrLambda = spec.mmrLambda,
                        maxRelevance = maxRelevance,
                        similarityPolicy = similarityPolicy,
                        candidateArtistKeys = ::candidateArtistKeys,
                    )
                    if (choice != null) {
                        picked = choice
                        pickedFromPool = pool
                        break
                    }
                }
            }

            // Pass 2.5: when FAMILIAR was withheld as a backfill for DISCOVERY/FRESHNESS, prefer an
            // unused-artist Dormant Gem (FAMILIAR) before ever relaxing maxPerArtist.
            if (picked == null && effectiveForbidFamiliarBackfill && desiredPool != SlotPool.FAMILIAR) {
                val famList = pools[SlotPool.FAMILIAR].orEmpty()
                val famChoice = pickBestMmr(
                    poolCandidates = famList,
                    selected = selected,
                    selectedKeys = selectedKeys,
                    artistCounts = artistCounts,
                    maxPerArtist = spec.maxPerArtist,
                    maxConsecutiveSameGenre = Int.MAX_VALUE,
                    sameAlbumPenalty = spec.sameAlbumPenalty,
                    mmrLambda = spec.mmrLambda,
                    maxRelevance = maxRelevance,
                    similarityPolicy = similarityPolicy,
                    candidateArtistKeys = ::candidateArtistKeys,
                )
                if (famChoice != null) {
                    picked = famChoice
                    pickedFromPool = SlotPool.FAMILIAR
                }
            }

            // Pass 3: relax artist cap only as last resort so shelf remains full when offline library is small
            if (picked == null) {
                for (pool in cascade) {
                    val choice = pickBestMmr(
                        poolCandidates = pools[pool].orEmpty(),
                        selected = selected,
                        selectedKeys = selectedKeys,
                        artistCounts = artistCounts,
                        maxPerArtist = Int.MAX_VALUE,
                        maxConsecutiveSameGenre = Int.MAX_VALUE,
                        sameAlbumPenalty = spec.sameAlbumPenalty,
                        mmrLambda = spec.mmrLambda,
                        maxRelevance = maxRelevance,
                        similarityPolicy = similarityPolicy,
                        candidateArtistKeys = ::candidateArtistKeys,
                    )
                    if (choice != null) {
                        picked = choice
                        pickedFromPool = pool
                        break
                    }
                }
            }

            if (picked != null && pickedFromPool != null) {
                selected.add(picked)
                selectedKeys.add(picked.candidate.trackKey)
                for (key in candidateArtistKeys(picked)) {
                    artistCounts[key] = (artistCounts[key] ?: 0) + 1
                }
                pools[pickedFromPool]?.remove(picked)
                usedPerPool[pickedFromPool] = (usedPerPool[pickedFromPool] ?: 0) + 1
            }
        }

        return selected
    }

    /**
     * Lighter diversity pass for non-Quick-Picks track shelves (e.g. New Releases): keep the
     * highest-scoring tracks while enforcing [ShelfSpec.maxPerArtist] over canonical artist keys.
     */
    private fun enforceArtistDiversity(
        picks: List<RankedTrackItem>,
        spec: ShelfSpec,
        identityResolver: IdentityResolver?,
    ): List<RankedTrackItem> {
        if (picks.isEmpty() || spec.maxPerArtist <= 0) return picks
        val counts = HashMap<String, Int>()
        val out = ArrayList<RankedTrackItem>(picks.size)
        for (item in picks) {
            val keys = identityResolver?.canonicalArtistKeys(item.candidate.artistIds, item.candidate.artistNames)
                ?: item.candidate.artistIds.map { "id:${it.value}" }.toSet()
            if (keys.isEmpty() || keys.all { (counts[it] ?: 0) < spec.maxPerArtist }) {
                out.add(item)
                keys.forEach { counts[it] = (counts[it] ?: 0) + 1 }
            }
        }
        return out
    }

    internal fun allocateQuotasLargestRemainder(
        totalSlots: Int,
        rules: List<SlotRule>,
    ): Map<SlotPool, Int> {
        if (totalSlots <= 0) return emptyMap()
        if (rules.isEmpty()) return mapOf(SlotPool.FAMILIAR to totalSlots)
        val totalRatio = rules.sumOf { it.ratio.coerceAtLeast(0.0) }.takeIf { it > 0.0 } ?: 1.0

        val floors = LinkedHashMap<SlotPool, Int>()
        val remainders = ArrayList<Pair<SlotPool, Double>>()
        var assigned = 0

        for (rule in rules) {
            val exact = (rule.ratio.coerceAtLeast(0.0) / totalRatio) * totalSlots
            val f = floor(exact).toInt()
            floors[rule.pool] = f
            assigned += f
            remainders.add(rule.pool to (exact - f))
        }

        var remaining = totalSlots - assigned
        if (remaining > 0) {
            for ((pool, _) in remainders.sortedByDescending { it.second }) {
                if (remaining <= 0) break
                floors[pool] = (floors[pool] ?: 0) + 1
                remaining--
            }
        }
        return floors
    }

    private fun interleaveSlotSchedule(
        quotas: Map<SlotPool, Int>,
        rules: List<SlotRule>,
    ): List<SlotPool> {
        val total = quotas.values.sum()
        if (total <= 0) return emptyList()
        val pools = rules.map { it.pool }.ifEmpty { quotas.keys.toList() }
        val counts = pools.associateWith { 0 }.toMutableMap()
        val schedule = ArrayList<SlotPool>(total)

        for (step in 1..total) {
            var bestPool = pools.first()
            var bestNeed = Double.NEGATIVE_INFINITY
            for (pool in pools) {
                val q = quotas[pool] ?: 0
                val used = counts[pool] ?: 0
                if (used >= q) continue
                // Smooth proportional pacing so FAMILIAR/DISCOVERY/FRESHNESS interleave across the shelf
                val targetSoFar = q.toDouble() * step.toDouble() / total.toDouble()
                val need = targetSoFar - used.toDouble()
                if (need > bestNeed) {
                    bestNeed = need
                    bestPool = pool
                }
            }
            schedule.add(bestPool)
            counts[bestPool] = (counts[bestPool] ?: 0) + 1
        }
        return schedule
    }

    private fun pickBestMmr(
        poolCandidates: List<RankedTrackItem>,
        selected: List<RankedTrackItem>,
        selectedKeys: Set<TrackKey>,
        artistCounts: Map<String, Int>,
        maxPerArtist: Int,
        maxConsecutiveSameGenre: Int,
        sameAlbumPenalty: Double,
        mmrLambda: Double,
        maxRelevance: Double,
        similarityPolicy: SimilarityPolicy,
        candidateArtistKeys: (RankedTrackItem) -> Set<String>,
    ): RankedTrackItem? {
        if (poolCandidates.isEmpty()) return null
        var best: RankedTrackItem? = null
        var bestMmr = Double.NEGATIVE_INFINITY

        val trailingGenre = trailingDominantGenre(selected, maxConsecutiveSameGenre)

        for (item in poolCandidates) {
            val c = item.candidate
            if (c.trackKey in selectedKeys) continue
            if (maxPerArtist < Int.MAX_VALUE) {
                val keys = candidateArtistKeys(item)
                if (keys.isNotEmpty() && keys.any { (artistCounts[it] ?: 0) >= maxPerArtist }) {
                    continue
                }
            }
            if (trailingGenre != null && c.genres.any { it.value.equals(trailingGenre, ignoreCase = true) }) {
                continue
            }

            val normRel = (item.score / maxRelevance).coerceIn(0.0, 1.0)
            val maxSim = if (selected.isEmpty()) {
                0.0
            } else {
                selected.maxOf { prev -> itemSimilarity(item, prev, sameAlbumPenalty, similarityPolicy) }
            }
            val mmr = mmrLambda * normRel - (1.0 - mmrLambda) * maxSim
            if (mmr > bestMmr) {
                bestMmr = mmr
                best = item
            }
        }
        return best
    }

    private fun trailingDominantGenre(
        selected: List<RankedTrackItem>,
        maxConsecutive: Int,
    ): String? {
        if (maxConsecutive <= 0 || maxConsecutive == Int.MAX_VALUE || selected.size < maxConsecutive) {
            return null
        }
        val tail = selected.takeLast(maxConsecutive)
        val firstGenre = tail.first().candidate.genres.firstOrNull()?.value?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
            ?: return null
        val allMatch = tail.all { item ->
            item.candidate.genres.any { it.value.trim().lowercase() == firstGenre }
        }
        return if (allMatch) firstGenre else null
    }

    private fun itemSimilarity(
        a: RankedTrackItem,
        b: RankedTrackItem,
        sameAlbumPenalty: Double,
        similarityPolicy: SimilarityPolicy,
    ): Double {
        var sim = 0.0
        val aArtists = a.candidate.artistIds.toSet()
        val bArtists = b.candidate.artistIds.toSet()
        if (aArtists.isNotEmpty() && aArtists.any { it in bArtists }) {
            sim = max(sim, similarityPolicy.sameArtistSimilarity)
        }
        val aAlbum = a.candidate.albumId
        val bAlbum = b.candidate.albumId
        if (!aAlbum.isNullOrBlank() && aAlbum == bAlbum) {
            sim = max(sim, similarityPolicy.sameAlbumBaseSimilarity + sameAlbumPenalty)
        }
        val aGenres = a.candidate.genres.map { it.value.trim().lowercase() }.toSet()
        val bGenres = b.candidate.genres.map { it.value.trim().lowercase() }.toSet()
        if (aGenres.isNotEmpty() && bGenres.isNotEmpty()) {
            val overlap = aGenres.intersect(bGenres).size.toDouble()
            val union = aGenres.union(bGenres).size.toDouble()
            if (union > 0.0) {
                sim = max(sim, (overlap / union) * similarityPolicy.genreJaccardWeight)
            }
        }
        return sim.coerceIn(0.0, 1.0)
    }

    private fun composeArtists(
        artists: List<ArtistNode>,
        taste: TasteSnapshot,
        tasteCore: TasteCore,
        localHourOfDay: Int,
        regionCode: String,
        spec: ShelfSpec,
        identityResolver: IdentityResolver? = null,
    ): List<RankedArtistItem> {
        if (artists.isEmpty()) return emptyList()
        val anchorMap = taste.anchorArtists.associateBy { it.artistId }
        // Canonical dedup: the same human artist can arrive once per ID variant (official channel,
        // Topic channel, chart entry with a different browse id). Keep the highest-quality node.
        val seenCanonicalKeys = HashSet<String>()
        return artists
            .asSequence()
            .filter { node ->
                val keys = identityResolver?.canonicalArtistKeys(listOf(node.artistId), listOf(node.name))
                    ?: setOf("id:${node.artistId.value}")
                if (keys.isEmpty()) return@filter true
                if (keys.any { it in seenCanonicalKeys }) return@filter false
                seenCanonicalKeys.addAll(keys)
                true
            }
            .filter { it.artistId !in taste.vetoedArtists }
            .map { node ->
                val base = (taste.artistScores[node.artistId] ?: 0.0).coerceAtLeast(0.0)
                val anchorBonus = if (node.artistId in anchorMap) 1.2 * taste.anchorShrinkageFactor else 0.0
                val circadian = tasteCore.circadianBoost(listOf(node.artistId), node.genres, localHourOfDay)
                val total = base + anchorBonus + circadian + node.popularityHint * 0.3
                val reason = when {
                    node.artistId in anchorMap -> Reason.BecauseYouSelected(node.name)
                    node.originTag == OriginTag.RELATED_ARTIST_TOP && !node.originLabel.isNullOrBlank() ->
                        Reason.SimilarTo(node.originLabel)
                    node.originTag == OriginTag.REGIONAL_CHART -> Reason.TrendingIn(node.originLabel ?: regionCode)
                    else -> Reason.RecommendedForYou
                }
                RankedArtistItem(artist = node, score = total, reason = reason)
            }
            .sortedByDescending { it.score }
            .take(spec.targetCount)
            .toList()
    }

    private fun composeMixes(
        mixes: List<GenreMixItem>,
        taste: TasteSnapshot,
        spec: ShelfSpec,
    ): List<RankedMixItem> {
        if (mixes.isEmpty()) return emptyList()
        val anchorGenres = taste.anchorGenres.map { it.value.trim().lowercase() }.toSet()
        return mixes
            .distinctBy { it.id }
            .map { mix ->
                val genreScore = mix.genreIds.sumOf { g ->
                    val norm = GenreId(g.value.trim().lowercase())
                    val gAffinity = (taste.genreScores[norm] ?: 0.0).coerceAtLeast(0.0)
                    val anchorHit = if (norm.value in anchorGenres) 1.0 * taste.anchorShrinkageFactor else 0.0
                    gAffinity + anchorHit
                }
                val titleMatch = if (anchorGenres.any { ag -> mix.title.lowercase().contains(ag) }) {
                    0.8 * taste.anchorShrinkageFactor
                } else {
                    0.0
                }
                val reason = mix.genreIds.firstOrNull()?.value?.takeIf { it.isNotBlank() }?.let {
                    Reason.GenrePick(it)
                } ?: Reason.GenrePick(mix.title)
                RankedMixItem(
                    mix = mix,
                    score = genreScore + titleMatch + 0.1,
                    reason = reason,
                )
            }
            .sortedByDescending { it.score }
            .take(spec.targetCount)
    }

    private fun composeChartShelf(
        chart: ChartSummary?,
        rankedTracks: List<RankedTrackItem>,
        artists: List<RankedArtistItem>,
        regionCode: String,
        spec: ShelfSpec,
    ): HomeShelf.ChartShelf? {
        if (chart == null) return null
        val chartTracks = rankedTracks
            .filter { OriginTag.REGIONAL_CHART in it.originTags && it.breakdown.fatigueMultiplier > 0.0 }
            .take(spec.targetCount)
        val chartArtists = artists
            .filter { it.artist.originTag == OriginTag.REGIONAL_CHART }
            .take(10)
        val chartPlaylists = chart.playlists
            .mapIndexed { idx, pl ->
                RankedPlaylistItem(
                    playlist = pl,
                    score = 1.0 / (1.0 + idx * 0.1),
                    reason = Reason.TrendingIn(chart.regionCode),
                )
            }
            .take(10)
        if (chartTracks.isEmpty() && chartArtists.isEmpty() && chartPlaylists.isEmpty()) return null
        return HomeShelf.ChartShelf(
            id = spec.id,
            title = "${spec.title} · ${chart.regionCode.ifBlank { regionCode }}",
            regionCode = chart.regionCode.ifBlank { regionCode },
            tracks = chartTracks,
            artists = chartArtists,
            playlists = chartPlaylists,
        )
    }

    private fun composePlaylists(
        playlists: List<PlaylistSummary>,
        taste: TasteSnapshot,
        spec: ShelfSpec,
    ): List<RankedPlaylistItem> {
        if (playlists.isEmpty()) return emptyList()
        return playlists
            .distinctBy { it.playlistId }
            .map { pl ->
                val tasteOverlap = pl.trackKeys.sumOf { (taste.trackScores[it] ?: 0.0).coerceAtLeast(0.0) }
                val score = tasteOverlap + (pl.trackCount.coerceAtMost(50) * 0.05) + (pl.updatedAtEpochMs / 1e13)
                RankedPlaylistItem(
                    playlist = pl,
                    score = score,
                    reason = Reason.FromYourPlaylist(pl.title),
                )
            }
            .sortedByDescending { it.score }
            .take(spec.targetCount)
    }

    private fun composeMicroVibeShelves(
        rankedTracks: List<RankedTrackItem>,
        excludedTracks: Set<TrackKey>,
        dormantGemTracks: Set<TrackKey>,
        maxShelves: Int,
        itemsPerShelf: Int,
        identityResolver: IdentityResolver?,
    ): List<HomeShelf.MicroVibeShelf> {
        if (maxShelves <= 0 || itemsPerShelf <= 0) return emptyList()
        val discoveryBySeed = LinkedHashMap<String, MutableList<RankedTrackItem>>()
        for (item in rankedTracks) {
            if (item.candidate.trackKey in excludedTracks) continue
            if (item.candidate.sourcePool == SlotPool.FAMILIAR && item.candidate.trackKey !in dormantGemTracks) continue
            val seedLabel = item.candidate.originLabel?.trim()?.takeIf { it.isNotBlank() } ?: continue
            discoveryBySeed.getOrPut(seedLabel) { ArrayList() }.add(item)
        }
        val out = ArrayList<HomeShelf.MicroVibeShelf>(maxShelves)
        val usedTracks = HashSet<TrackKey>()
        val usedShelfIds = HashSet<String>()
        val sortedGroups = discoveryBySeed.entries
            .filter { (_, list) -> list.count { it.candidate.sourcePool != SlotPool.FAMILIAR } >= 3 }
            .sortedByDescending { (_, list) -> list.take(5).sumOf { it.score } }

        for ((seedLabel, group) in sortedGroups) {
            if (out.size >= maxShelves) break
            val discoveryItems = group.filter {
                it.candidate.sourcePool != SlotPool.FAMILIAR && it.candidate.trackKey !in usedTracks
            }
            val dormantPeers = group.filter {
                it.candidate.sourcePool == SlotPool.FAMILIAR &&
                    it.candidate.trackKey in dormantGemTracks &&
                    it.candidate.trackKey !in usedTracks
            }.take(2)
            val combined = enforceArtistDiversity(
                picks = (discoveryItems + dormantPeers),
                spec = ShelfSpec(
                    id = "micro_vibe",
                    title = seedLabel,
                    targetCount = itemsPerShelf,
                    maxPerArtist = 2,
                ),
                identityResolver = identityResolver,
            ).take(itemsPerShelf)
            if (combined.size < 3) continue
            combined.forEach { usedTracks.add(it.candidate.trackKey) }
            val slug = seedLabel.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').ifEmpty { "seed" }
            val hashSuffix = seedLabel.hashCode().toUInt().toString(16)
            var shelfId = "micro_vibe_${slug}_$hashSuffix"
            if (!usedShelfIds.add(shelfId)) {
                shelfId = "${shelfId}_${out.size}"
                usedShelfIds.add(shelfId)
            }
            out.add(
                HomeShelf.MicroVibeShelf(
                    id = shelfId,
                    title = "More like $seedLabel",
                    items = combined,
                    seedTitle = seedLabel,
                    subtitleReason = combined.firstOrNull()?.reason,
                ),
            )
        }
        return out
    }

    private fun buildSpatialContext(
        rankedTracks: List<RankedTrackItem>,
        history: List<PlayRecord>,
        exposures: List<ExposureRecord>,
        nowEpochMs: Long,
        nowPlayingTrackKey: TrackKey?,
        policy: SpatialShelfPolicy,
        identityResolver: IdentityResolver?,
    ): SpatialShelfContext {
        val activeNowMs = policy.activeNowVetoMinutes.coerceAtLeast(0) * 60_000L
        val trackVetoMs = policy.quickPicksTrackVetoHours.coerceAtLeast(0) * 3_600_000L
        val artistVetoMs = policy.quickPicksArtistVetoHours.coerceAtLeast(0) * 3_600_000L
        val dormantMs = policy.dormantGemMinDays.coerceAtLeast(1) * 86_400_000L
        val jumpMinMs = policy.jumpBackInMinMinutes.coerceAtLeast(0) * 60_000L
        val jumpMaxMs = policy.jumpBackInMaxHours.coerceAtLeast(1) * 3_600_000L

        val activeNow = HashSet<TrackKey>()
        if (nowPlayingTrackKey != null) activeNow.add(nowPlayingTrackKey)
        val quickPicksTracks = HashSet<TrackKey>()
        val quickPicksArtistKeys = HashSet<String>()
        val latestPlayByTrack = HashMap<TrackKey, Long>()
        val latestImpressionByTrack = HashMap<TrackKey, MutableList<Long>>()

        for (rec in exposures) {
            val age = (nowEpochMs - rec.atEpochMs).coerceAtLeast(0L)
            when (rec.kind) {
                ExposureKind.PLAYED -> {
                    val prev = latestPlayByTrack[rec.trackKey]
                    if (prev == null || rec.atEpochMs > prev) latestPlayByTrack[rec.trackKey] = rec.atEpochMs
                    if (age < activeNowMs) activeNow.add(rec.trackKey)
                    if (age < trackVetoMs) quickPicksTracks.add(rec.trackKey)
                    if (age < artistVetoMs) {
                        val keys = identityResolver?.canonicalArtistKeys(rec.artistIds, emptyList())
                            ?: rec.artistIds.map { "id:${it.value}" }.toSet()
                        quickPicksArtistKeys.addAll(keys)
                    }
                }
                ExposureKind.DISMISSED, ExposureKind.SHELF_SKIPPED -> {
                    if (age < trackVetoMs) quickPicksTracks.add(rec.trackKey)
                }
                ExposureKind.IMPRESSED -> {
                    if (age < trackVetoMs && rec.visibleFraction >= 0.50f && rec.dwellMs >= 600L) {
                        latestImpressionByTrack.getOrPut(rec.trackKey) { ArrayList() }.add(rec.atEpochMs)
                    }
                }
                else -> Unit
            }
        }
        for (h in history) {
            if (h.playedAtEpochMs <= 0L) continue
            val prev = latestPlayByTrack[h.trackKey]
            if (prev == null || h.playedAtEpochMs > prev) latestPlayByTrack[h.trackKey] = h.playedAtEpochMs
            val age = (nowEpochMs - h.playedAtEpochMs).coerceAtLeast(0L)
            if (age < activeNowMs) activeNow.add(h.trackKey)
            if (age < trackVetoMs) quickPicksTracks.add(h.trackKey)
            if (age < artistVetoMs) {
                val keys = identityResolver?.canonicalArtistKeys(h.artistIds, h.artistNames)
                    ?: h.artistIds.map { "id:${it.value}" }.toSet()
                quickPicksArtistKeys.addAll(keys)
            }
        }
        for ((trackKey, impressionTimes) in latestImpressionByTrack) {
            val latestPlay = latestPlayByTrack[trackKey] ?: Long.MIN_VALUE
            val unclickedCount = impressionTimes.count { it > latestPlay }
            if (unclickedCount >= policy.quickPicksMaxIgnoredImpressionsToday) {
                quickPicksTracks.add(trackKey)
            }
        }

        val activeRotation = HashSet<TrackKey>()
        val dormantGems = HashSet<TrackKey>()
        val jumpBackIn = HashSet<TrackKey>()
        for (item in rankedTracks) {
            val key = item.candidate.trackKey
            val latestPlay = latestPlayByTrack[key] ?: item.candidate.recencyEpochMs
            val age = if (latestPlay != null && latestPlay > 0L) (nowEpochMs - latestPlay).coerceAtLeast(0L) else null
            if (age != null) {
                if (age < dormantMs) activeRotation.add(key)
                if (age in jumpMinMs..jumpMaxMs) jumpBackIn.add(key)
                if (age >= dormantMs && item.candidate.sourcePool == SlotPool.FAMILIAR) dormantGems.add(key)
            } else if (item.candidate.sourcePool == SlotPool.FAMILIAR) {
                dormantGems.add(key)
            }
        }
        return SpatialShelfContext(
            activeNowTracks = activeNow,
            quickPicksVetoedTracks = quickPicksTracks,
            quickPicksVetoedArtistKeys = quickPicksArtistKeys,
            activeRotationTracks = activeRotation,
            dormantGemTracks = dormantGems,
            jumpBackInTracks = jumpBackIn,
        )
    }

    private data class SpatialShelfContext(
        val activeNowTracks: Set<TrackKey>,
        val quickPicksVetoedTracks: Set<TrackKey>,
        val quickPicksVetoedArtistKeys: Set<String>,
        val activeRotationTracks: Set<TrackKey>,
        val dormantGemTracks: Set<TrackKey>,
        val jumpBackInTracks: Set<TrackKey>,
    ) {
        companion object {
            val EMPTY = SpatialShelfContext(
                activeNowTracks = emptySet(),
                quickPicksVetoedTracks = emptySet(),
                quickPicksVetoedArtistKeys = emptySet(),
                activeRotationTracks = emptySet(),
                dormantGemTracks = emptySet(),
                jumpBackInTracks = emptySet(),
            )
        }
    }
}
