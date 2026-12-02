package com.streamify.brain.composer

import com.streamify.brain.api.ArtistNode
import com.streamify.brain.api.ChartSummary
import com.streamify.brain.api.DayType
import com.streamify.brain.api.GenreId
import com.streamify.brain.api.GenreMixItem
import com.streamify.brain.api.HomeShelf
import com.streamify.brain.api.OriginTag
import com.streamify.brain.api.OutputRoute
import com.streamify.brain.api.PlaylistSummary
import com.streamify.brain.api.RankedArtistItem
import com.streamify.brain.api.RankedMixItem
import com.streamify.brain.api.RankedPlaylistItem
import com.streamify.brain.api.RankedTrackItem
import com.streamify.brain.api.Reason
import com.streamify.brain.api.SlotPool
import com.streamify.brain.api.TasteCore
import com.streamify.brain.api.TasteSnapshot
import com.streamify.brain.api.TrackKey
import com.streamify.brain.api.YtmPassthroughSection
import com.streamify.brain.config.HomeBrainConfig
import com.streamify.brain.config.ShelfSpec
import com.streamify.brain.config.SimilarityPolicy
import com.streamify.brain.config.SlotRule
import com.streamify.brain.spi.IdentityResolver
import com.streamify.brain.taste.SessionContext
import kotlin.math.floor
import kotlin.math.max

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
    ): List<HomeShelf> {
        val shelves = ArrayList<HomeShelf>()
        val secondaryShelves = ArrayList<HomeShelf>()

        val quickPicksItems = composeQuickPicks(
            ranked = rankedTracks.filter { it.breakdown.fatigueMultiplier > 0.0 },
            spec = quickPicksSpec,
            identityResolver = identityResolver,
            similarityPolicy = config.similarity,
        )
        if (quickPicksItems.isNotEmpty()) {
            val quickPicksSubtitle = resolveShelfSubtitleReason(
                items = quickPicksItems,
                sessionContext = sessionContext,
                localHourOfDay = localHourOfDay,
            )
            shelves.add(
                HomeShelf.QuickPicksShelf(
                    id = quickPicksSpec.id,
                    title = quickPicksSpec.title,
                    items = quickPicksItems,
                    subtitleReason = quickPicksSubtitle,
                ),
            )
        }

        // When signed into YouTube, YTM's personalized shelves follow immediately after Quick Picks,
        // suppressing YTM's duplicate "Quick picks" shelf and tracks already promoted above.
        if (isYouTubeLoggedIn && ytmSections.isNotEmpty()) {
            val quickPickTrackKeys = quickPicksItems.mapTo(HashSet()) { it.candidate.trackKey.value }
            var ytmIdx = 0
            for (sec in ytmSections) {
                val isDuplicateQuickPicks =
                    sec.title.equals(config.quickPicksShelf.title, ignoreCase = true) ||
                        sec.title.equals("Quick picks", ignoreCase = true)
                if (isDuplicateQuickPicks) continue
                val filteredItems = sec.items.filterNot { item ->
                    item.itemType == com.streamify.brain.api.YtmPassthroughItem.Kind.TRACK &&
                        item.id in quickPickTrackKeys
                }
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
        val newReleaseItems = rankedTracks
            .filter { OriginTag.NEW_RELEASE in it.originTags && it.breakdown.fatigueMultiplier > 0.0 }
            .let { picks -> enforceArtistDiversity(picks, config.newReleasesShelf, identityResolver) }
            .take(config.newReleasesShelf.targetCount)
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

        val rankedSecondary = secondaryShelves.sortedByDescending { shelf ->
            scoreSecondaryShelf(
                shelf = shelf,
                dayType = dayType,
                outputRoute = outputRoute,
                sessionContext = sessionContext,
                shelfAffinityScores = shelfAffinityScores,
            )
        }
        shelves.addAll(rankedSecondary)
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
            is HomeShelf.NewReleasesShelf -> 5.0
            is HomeShelf.ArtistCarouselShelf -> 4.0
            is HomeShelf.MixGridShelf -> 3.0
            is HomeShelf.ChartShelf -> 2.0
            is HomeShelf.PlaylistShelf -> 1.0
            is HomeShelf.QuickPicksShelf,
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

    internal fun composeQuickPicks(
        ranked: List<RankedTrackItem>,
        spec: ShelfSpec,
        identityResolver: IdentityResolver? = null,
        similarityPolicy: SimilarityPolicy = SimilarityPolicy(),
    ): List<RankedTrackItem> {
        if (ranked.isEmpty() || spec.targetCount <= 0) return emptyList()

        val eligible = ranked.filter { it.candidate.originTag in spec.allowedOrigins || it.originTags.any { o -> o in spec.allowedOrigins } }
        if (eligible.isEmpty()) return emptyList()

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

        for (desiredPool in slotOrder) {
            if (selected.size >= target) break
            val cascade = buildList {
                add(desiredPool)
                rulesByPool[desiredPool]?.backfillOrder?.forEach { if (it !in this) add(it) }
                SlotPool.entries.forEach { if (it !in this) add(it) }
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
}
