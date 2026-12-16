package com.streamify.brain.adapter

import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.data.model.browse.artist.ArtistBrowse
import com.maxrave.domain.data.model.browse.artist.ResultSong
import com.maxrave.domain.data.model.home.Content
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.manager.DataStoreManager.Values.TRUE
import com.maxrave.domain.repository.ArtistRepository
import com.maxrave.domain.repository.HomeRepository
import com.maxrave.domain.repository.PlaylistRepository
import com.maxrave.domain.repository.SearchRepository
import com.maxrave.domain.repository.SongRepository
import com.maxrave.domain.utils.Resource
import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.ArtistNode
import com.streamify.brain.api.CandidateItem
import com.streamify.brain.api.ChartSummary
import com.streamify.brain.api.GenreId
import com.streamify.brain.api.GenreMixItem
import com.streamify.brain.api.OriginTag
import com.streamify.brain.api.PlaylistId
import com.streamify.brain.api.PlaylistSummary
import com.streamify.brain.api.ProviderOutcome
import com.streamify.brain.api.SlotPool
import com.streamify.brain.api.TrackKey
import com.streamify.brain.api.YtmPassthroughItem
import com.streamify.brain.api.YtmPassthroughSection
import com.streamify.brain.spi.CatalogPort
import com.streamify.brain.candidate.DefaultIdentityResolver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jetbrains.compose.resources.getString
import simpmusic.composeapp.generated.resources.Res
import simpmusic.composeapp.generated.resources.music_video
import simpmusic.composeapp.generated.resources.new_release
import simpmusic.composeapp.generated.resources.song
import simpmusic.composeapp.generated.resources.view_count
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

/**
 * Read-only [CatalogPort] bridging YouTube Music & catalog repositories (`core/domain`)
 * into pure-KMP `:streamify-home-brain` domain items without letting exceptions cross port boundaries.
 */
@OptIn(ExperimentalTime::class)
class HybridCatalogAdapter(
    private val dataStoreManager: DataStoreManager,
    private val artistRepository: ArtistRepository,
    private val songRepository: SongRepository,
    private val homeRepository: HomeRepository,
    private val searchRepository: SearchRepository,
    private val playlistRepository: PlaylistRepository,
    private val homeSingleFlight: HomeSingleFlightCache? = null,
) : CatalogPort {
    private val artistCacheMutex = Mutex()
    private val artistBrowseCache = LinkedHashMap<String, Pair<Long, ArtistBrowse>>()

    private suspend fun getArtistBrowseShared(
        provider: String,
        artistChannelId: String,
    ): ProviderOutcome<ArtistBrowse> {
        val now = Clock.System.now().toEpochMilliseconds()
        val cached = artistCacheMutex.withLock {
            val entry = artistBrowseCache[artistChannelId]
            if (entry != null && (now - entry.first) <= ARTIST_CACHE_TTL_MS) {
                entry.second
            } else {
                artistBrowseCache.remove(artistChannelId)
                null
            }
        }
        if (cached != null) return ProviderOutcome.Ok(cached)

        val res = awaitResource(provider, artistRepository.getArtistData(artistChannelId))
        if (res is ProviderOutcome.Ok) {
            artistCacheMutex.withLock {
                if (artistBrowseCache.size >= MAX_ARTIST_CACHE_ENTRIES) {
                    val oldest = artistBrowseCache.entries.firstOrNull()?.key
                    if (oldest != null) artistBrowseCache.remove(oldest)
                }
                artistBrowseCache[artistChannelId] = Clock.System.now().toEpochMilliseconds() to res.data
            }
        }
        return res
    }

    override suspend fun isYouTubeLoggedIn(): Boolean =
        runCatching { dataStoreManager.loggedIn.firstOrNull() == TRUE }
            .onFailure { if (it is CancellationException) throw it }
            .getOrDefault(false)

    override suspend fun fetchArtistTopTracks(
        artistId: ArtistId,
        artistName: String,
        limit: Int,
        originTag: OriginTag,
    ): ProviderOutcome<List<CandidateItem>> {
        if (artistId.value.isBlank()) return ProviderOutcome.Ok(emptyList())
        return when (val res = getArtistBrowseShared("artistTopTracks", artistId.value)) {
            is ProviderOutcome.Ok -> {
                val pool = if (originTag == OriginTag.ANCHOR_ARTIST_TOP) SlotPool.FAMILIAR else SlotPool.DISCOVERY
                val songs = res.data.songs?.results.orEmpty()
                    .take(limit)
                    .mapNotNull { it.toCandidate(pool, originTag, artistName) }
                ProviderOutcome.Ok(songs)
            }
            is ProviderOutcome.Partial -> ProviderOutcome.Ok(emptyList())
            is ProviderOutcome.TimedOut -> res
            is ProviderOutcome.Failed -> res
        }
    }

    override suspend fun fetchRelatedArtists(
        artistId: ArtistId,
        artistName: String,
        limit: Int,
    ): ProviderOutcome<List<ArtistNode>> {
        if (artistId.value.isBlank()) return ProviderOutcome.Ok(emptyList())
        return when (val res = getArtistBrowseShared("relatedArtists", artistId.value)) {
            is ProviderOutcome.Ok -> {
                val related = res.data.related?.results.orEmpty()
                    .take(limit)
                    .mapNotNull { rel ->
                        if (rel.browseId.isBlank()) return@mapNotNull null
                        ArtistNode(
                            artistId = ArtistId(rel.browseId),
                            name = rel.title,
                            thumbnailUrl = rel.thumbnails.lastOrNull()?.url,
                            originTag = OriginTag.RELATED_ARTIST_TOP,
                            originLabel = artistName,
                        )
                    }
                ProviderOutcome.Ok(related)
            }
            is ProviderOutcome.Partial -> ProviderOutcome.Ok(emptyList())
            is ProviderOutcome.TimedOut -> res
            is ProviderOutcome.Failed -> res
        }
    }

    override suspend fun fetchTrackRadio(
        seedTrackIds: List<TrackKey>,
        perSeed: Int,
    ): ProviderOutcome<List<CandidateItem>> = coroutineScope {
        val validSeeds = seedTrackIds.asSequence().filter { it.value.isNotBlank() }.take(3).toList()
        if (validSeeds.isEmpty()) return@coroutineScope ProviderOutcome.Ok(emptyList())

        val outcomes = validSeeds.map { seed ->
            async { awaitResource("trackRadio", songRepository.getRelatedData(seed.value)) }
        }.awaitAll()

        val collected = ArrayList<CandidateItem>()
        var anySuccess = false
        var lastError: String? = null

        for (res in outcomes) {
            when (res) {
                is ProviderOutcome.Ok -> {
                    anySuccess = true
                    res.data.first.take(perSeed).mapNotNullTo(collected) { track ->
                        track.toCandidate(
                            pool = SlotPool.DISCOVERY,
                            originTag = OriginTag.RELATED_ARTIST_TOP,
                            originLabel = null,
                        )
                    }
                }
                is ProviderOutcome.Failed -> lastError = res.reason
                is ProviderOutcome.TimedOut -> lastError = res.provider
                is ProviderOutcome.Partial -> Unit
            }
        }

        when {
            anySuccess && lastError != null -> ProviderOutcome.Partial(collected, lastError)
            anySuccess -> ProviderOutcome.Ok(collected)
            lastError != null -> ProviderOutcome.Failed("trackRadio", lastError)
            else -> ProviderOutcome.Ok(emptyList())
        }
    }

    override suspend fun fetchTrackRadioWithContinuation(
        seedTrackId: TrackKey,
        limit: Int,
    ): ProviderOutcome<List<CandidateItem>> {
        if (seedTrackId.value.isBlank()) return ProviderOutcome.Ok(emptyList())
        val initial = awaitResource("trackRadio", songRepository.getRelatedData(seedTrackId.value))
        if (initial !is ProviderOutcome.Ok) {
            return when (initial) {
                is ProviderOutcome.Failed -> initial
                is ProviderOutcome.TimedOut -> initial
                is ProviderOutcome.Partial -> ProviderOutcome.Ok(emptyList())
                is ProviderOutcome.Ok -> error("unreachable")
            }
        }
        val tracks = ArrayList(initial.data.first)
        val continuation = initial.data.second
        if (tracks.size < 20 && !continuation.isNullOrBlank()) {
            val extra = runCatching {
                songRepository.getContinueTrack(
                    playlistId = "RDAMVM${seedTrackId.value}",
                    continuation = continuation,
                    fromPlaylist = false,
                ).firstOrNull()?.first.orEmpty()
            }.onFailure { if (it is CancellationException) throw it }
                .getOrDefault(emptyList())
            tracks.addAll(extra)
        }
        val mapped = tracks
            .asSequence()
            .filter { it.videoId != seedTrackId.value }
            .distinctBy { it.videoId }
            .take(limit)
            .mapNotNull { track ->
                track.toCandidate(
                    pool = SlotPool.DISCOVERY,
                    originTag = OriginTag.RELATED_ARTIST_TOP,
                    originLabel = null,
                )
            }
            .toList()
        return ProviderOutcome.Ok(mapped)
    }

    override suspend fun fetchArtistRadio(
        artistId: ArtistId,
        artistName: String,
        limit: Int,
    ): ProviderOutcome<List<CandidateItem>> {
        val raw = artistId.value.trim()
        if (raw.isBlank() || (!raw.startsWith("RDEM") && !raw.startsWith("UC"))) {
            return ProviderOutcome.Ok(emptyList())
        }
        val radioId = if (raw.startsWith("RDEM")) raw else "RDEM${raw.removePrefix("UC")}"
        return when (
            val res = awaitResource(
                "artistRadio",
                playlistRepository.getRadio(
                    radioId = radioId,
                    defaultDescription = "",
                    radioString = "Radio",
                    viewString = "",
                ),
            )
        ) {
            is ProviderOutcome.Ok -> {
                val items = res.data.first.tracks
                    .take(limit)
                    .mapNotNull { track ->
                        track.toCandidate(
                            pool = SlotPool.DISCOVERY,
                            originTag = OriginTag.RELATED_ARTIST_TOP,
                            originLabel = artistName.ifBlank { null },
                        )
                    }
                ProviderOutcome.Ok(items)
            }
            is ProviderOutcome.Partial -> ProviderOutcome.Ok(emptyList())
            is ProviderOutcome.TimedOut -> res
            is ProviderOutcome.Failed -> res
        }
    }

    override suspend fun fetchCommunityPlaylistCoOccurrence(
        trackATitle: String,
        artistA: String,
        trackBTitle: String,
        artistB: String,
        trackAKey: TrackKey,
        trackBKey: TrackKey,
        limit: Int,
    ): ProviderOutcome<List<CandidateItem>> {
        val primaryQuery = if (trackATitle.isNotBlank() && trackBTitle.isNotBlank()) {
            "\"${trackATitle.trim()}\" \"${trackBTitle.trim()}\""
        } else {
            ""
        }
        val fallbackQuery = if (artistA.isNotBlank() && artistB.isNotBlank()) {
            "\"${artistA.trim()}\" \"${artistB.trim()}\""
        } else {
            ""
        }
        suspend fun findFirstPlaylistBrowseId(query: String): String? {
            if (query.isBlank()) return null
            val res = awaitResource("playlistSearch", searchRepository.getSearchDataPlaylist(query))
            if (res !is ProviderOutcome.Ok) return null
            return res.data.firstOrNull { it.browseId.isNotBlank() }?.browseId
        }
        val browseId = findFirstPlaylistBrowseId(primaryQuery)
            ?: findFirstPlaylistBrowseId(fallbackQuery)
            ?: return ProviderOutcome.Ok(emptyList())

        return when (
            val plRes = awaitResource(
                "coOccurrencePlaylist",
                playlistRepository.getPlaylistData(browseId, ""),
            )
        ) {
            is ProviderOutcome.Ok -> {
                val tracks = plRes.data.first.tracks
                if (tracks.size !in 20..100) return ProviderOutcome.Ok(emptyList())
                val matchedIndices = tracks.indices.filter { idx ->
                    val t = tracks[idx]
                    t.videoId == trackAKey.value ||
                        t.videoId == trackBKey.value ||
                        t.title.equals(trackATitle, ignoreCase = true) ||
                        t.title.equals(trackBTitle, ignoreCase = true)
                }
                if (matchedIndices.isEmpty()) return ProviderOutcome.Ok(emptyList())
                val neighborSet = LinkedHashSet<Track>()
                for (center in matchedIndices) {
                    val start = (center - 5).coerceAtLeast(0)
                    val end = (center + 5).coerceAtMost(tracks.lastIndex)
                    for (i in start..end) {
                        val t = tracks[i]
                        if (t.videoId != trackAKey.value && t.videoId != trackBKey.value) {
                            neighborSet.add(t)
                        }
                    }
                }
                val candidates = neighborSet
                    .take(limit)
                    .mapNotNull { track ->
                        track.toCandidate(
                            pool = SlotPool.DISCOVERY,
                            originTag = OriginTag.RELATED_ARTIST_TOP,
                            originLabel = plRes.data.first.title.ifBlank { null },
                        )
                    }
                ProviderOutcome.Ok(candidates)
            }
            is ProviderOutcome.Partial -> ProviderOutcome.Ok(emptyList())
            is ProviderOutcome.TimedOut -> plRes
            is ProviderOutcome.Failed -> plRes
        }
    }

    override suspend fun fetchGenreMixes(
        preferredGenres: List<GenreId>,
        moodParams: String?,
        limit: Int,
    ): ProviderOutcome<List<GenreMixItem>> {
        val moodFlow = homeSingleFlight?.moodAndMoments { homeRepository.getMoodAndMomentsData() }
            ?: homeRepository.getMoodAndMomentsData()
        return when (val res = awaitResource("genreMixes", moodFlow)) {
            is ProviderOutcome.Ok -> {
                val preferredLower = preferredGenres.map { it.value.trim().lowercase() }.toSet()
                val allItems = res.data.sections.flatMap { sec ->
                    sec.items.map { item -> sec.title to item }
                }
                val prioritized = allItems.sortedByDescending { (_, item) ->
                    val lower = item.title.lowercase()
                    when {
                        moodParams != null && item.params == moodParams -> 3
                        preferredLower.any { pg -> lower.contains(pg) || pg.contains(lower) } -> 2
                        else -> 1
                    }
                }.take(limit).map { (sectionTitle, item) ->
                    GenreMixItem(
                        id = item.params.ifBlank { item.title },
                        title = item.title,
                        subtitle = sectionTitle,
                        browseParams = item.params,
                        genreIds = listOf(GenreId(item.title)),
                        originTag = OriginTag.GENRE_MIX,
                    )
                }
                ProviderOutcome.Ok(prioritized)
            }
            is ProviderOutcome.Partial -> ProviderOutcome.Ok(emptyList())
            is ProviderOutcome.TimedOut -> res
            is ProviderOutcome.Failed -> res
        }
    }

    override suspend fun fetchRegionalCharts(
        regionCode: String,
        limit: Int,
    ): ProviderOutcome<ChartSummary> {
        val code = regionCode.trim().uppercase().ifBlank { "US" }
        val chartFlow = homeSingleFlight?.chartData(code) { homeRepository.getChartData(code) }
            ?: homeRepository.getChartData(code)
        return when (val res = awaitResource("regionalCharts", chartFlow)) {
            is ProviderOutcome.Ok -> {
                val chart = res.data
                val chartArtists = chart.artists.itemArtists.take(limit).mapNotNull { artist ->
                    if (artist.browseId.isBlank()) return@mapNotNull null
                    ArtistNode(
                        artistId = ArtistId(artist.browseId),
                        name = artist.title,
                        thumbnailUrl = artist.thumbnails.lastOrNull()?.url,
                        popularityHint = (1.0 - (artist.rank.toIntOrNull() ?: 50) * 0.01).coerceIn(0.1, 1.0),
                        originTag = OriginTag.REGIONAL_CHART,
                        originLabel = code,
                    )
                }
                val chartPlaylists = chart.listChartItem.flatMap { group ->
                    group.playlists.map { pl ->
                        PlaylistSummary(
                            playlistId = PlaylistId(pl.id),
                            title = pl.title,
                            thumbnailUrl = pl.thumbnails.lastOrNull()?.url,
                        )
                    }
                }.take(limit)

                // Hydrate tracks from the leading regional chart playlist so Quick Picks FRESHNESS pool has tracks.
                val topPlaylistId = chartPlaylists.firstOrNull()?.playlistId?.value
                val chartTracks = if (!topPlaylistId.isNullOrBlank()) {
                    val viewStr = resolveViewString()
                    when (val plRes = awaitResource("chartTracks", playlistRepository.getPlaylistData(topPlaylistId, viewStr))) {
                        is ProviderOutcome.Ok -> plRes.data.first.tracks.take(limit).mapNotNull { track ->
                            track.toCandidate(
                                pool = SlotPool.FRESHNESS,
                                originTag = OriginTag.REGIONAL_CHART,
                                originLabel = code,
                            )
                        }
                        else -> emptyList()
                    }
                } else {
                    emptyList()
                }

                ProviderOutcome.Ok(
                    ChartSummary(
                        regionCode = code,
                        tracks = chartTracks,
                        artists = chartArtists,
                        playlists = chartPlaylists,
                    ),
                )
            }
            is ProviderOutcome.Partial -> ProviderOutcome.Ok(ChartSummary(regionCode = code))
            is ProviderOutcome.TimedOut -> res
            is ProviderOutcome.Failed -> res
        }
    }

    override suspend fun fetchNewReleases(
        artistFilter: Set<ArtistId>?,
        artistNameFilter: Set<String>?,
        limit: Int,
    ): ProviderOutcome<List<CandidateItem>> {
        val resolver = DefaultIdentityResolver()
        val newReleaseStr = safeString(Res.string.new_release, "New releases")
        val musicVideoStr = safeString(Res.string.music_video, "Music videos")
        val newReleaseFlow = homeSingleFlight?.newRelease(newReleaseStr, musicVideoStr) {
            homeRepository.getNewRelease(newReleaseStr, musicVideoStr)
        } ?: homeRepository.getNewRelease(newReleaseStr, musicVideoStr)
        val res = awaitResource("newReleases", newReleaseFlow)
        return when (res) {
            is ProviderOutcome.Ok -> {
                val filterIds = artistFilter.orEmpty()
                val filterNames = artistNameFilter.orEmpty().map { resolver.normalizeArtist(it) }.toSet()
                val out = ArrayList<CandidateItem>()
                outer@ for (item in res.data) {
                    if (out.size >= limit) break
                    for (content in item.contents.filterNotNull()) {
                        if (out.size >= limit) break@outer
                        val candidate = content.toNewReleaseCandidate(item.title) ?: continue
                        // Personalize: keep releases whose primary artist is known (by id or
                        // normalized name) when a filter was supplied; without a filter the
                        // provider list stays as-is (top new releases overall).
                        val matches = if (filterIds.isEmpty() && filterNames.isEmpty()) {
                            true
                        } else {
                            candidate.artistIds.any { it in filterIds } ||
                                candidate.artistNames.any { resolver.normalizeArtist(it) in filterNames }
                        }
                        if (matches) out.add(candidate)
                    }
                }
                ProviderOutcome.Ok(out)
            }
            is ProviderOutcome.Partial -> ProviderOutcome.Ok(emptyList())
            is ProviderOutcome.TimedOut -> res
            is ProviderOutcome.Failed -> res
        }
    }

    override suspend fun fetchMixTracks(
        mixes: List<GenreMixItem>,
        perMix: Int,
    ): ProviderOutcome<List<CandidateItem>> {
        if (mixes.isEmpty()) return ProviderOutcome.Ok(emptyList())
        return coroutineScope {
            val outcomes = mixes.map { mix ->
                async {
                    val params = mix.browseParams?.takeIf { it.isNotBlank() } ?: return@async null
                    val fetch = when {
                        mix.subtitle.equals("Genres", ignoreCase = true) ->
                            awaitResource("genreTracks(${mix.title})", homeRepository.getGenreData(params))
                        else -> awaitResource("moodTracks(${mix.title})", homeRepository.getMoodData(params))
                    }
                    when (fetch) {
                        is ProviderOutcome.Ok -> {
                            val mixName = mix.title
                            val items = when (val data = fetch.data) {
                                is com.maxrave.domain.data.model.mood.genre.GenreObject -> {
                                    val songItems = data.itemsSong.orEmpty()
                                        .take(perMix)
                                        .mapNotNull { song ->
                                            if (song.videoId.isBlank()) return@mapNotNull null
                                            CandidateItem(
                                                trackKey = TrackKey(song.videoId),
                                                videoId = song.videoId,
                                                title = song.title,
                                                artistIds = song.artist.orEmpty().mapNotNull { a ->
                                                    a.id?.takeIf { it.isNotBlank() }?.let { ArtistId(it) }
                                                },
                                                artistNames = song.artist.orEmpty().map { it.name }.filter { it.isNotBlank() },
                                                sourcePool = SlotPool.DISCOVERY,
                                                originTag = OriginTag.GENRE_MIX,
                                                originLabel = mixName,
                                            )
                                        }
                                    songItems
                                }
                                is com.maxrave.domain.data.model.mood.moodmoments.MoodsMomentObject -> {
                                    data.items.asSequence()
                                        .flatMap { it.contents }
                                        .filter { !it.videoId.isNullOrBlank() }
                                        .take(perMix)
                                        .mapNotNull { content ->
                                            val vid = content.videoId!!
                                            // Subtitle format is typically "Artist1, Artist2 • Album • Year"; take only the artist segment.
                                            val parsedNames = content.subtitle
                                                .substringBefore(" • ")
                                                .substringBefore(" · ")
                                                .split(", ", " & ")
                                                .map { it.trim() }
                                                .filter { it.isNotBlank() }
                                            CandidateItem(
                                                trackKey = TrackKey(vid),
                                                videoId = vid,
                                                title = content.title,
                                                artistNames = parsedNames,
                                                sourcePool = SlotPool.DISCOVERY,
                                                originTag = OriginTag.GENRE_MIX,
                                                originLabel = mixName,
                                            )
                                        }
                                        .toList()
                                }
                                else -> emptyList()
                            }
                            items
                        }
                        else -> null
                    }
                }
            }.awaitAll()

            val collected = ArrayList<CandidateItem>()
            var anySuccess = false
            var lastError: String? = null
            for (result in outcomes) {
                when {
                    result != null -> {
                        anySuccess = true
                        collected.addAll(result)
                    }
                    else -> lastError = "mixTracks"
                }
            }
            val deduped = collected.distinctBy { it.trackKey }
            when {
                anySuccess && lastError != null -> ProviderOutcome.Partial(deduped, lastError)
                anySuccess -> ProviderOutcome.Ok(deduped)
                lastError != null -> ProviderOutcome.Failed("mixTracks", "no_mix_loaded")
                else -> ProviderOutcome.Ok(emptyList())
            }
        }
    }

    private fun Content.toNewReleaseCandidate(shelfTitle: String?): CandidateItem? {
        val vid = videoId?.takeIf { it.isNotBlank() } ?: return null
        return CandidateItem(
            trackKey = TrackKey(vid),
            videoId = vid,
            title = title,
            artistIds = artists.orEmpty().mapNotNull { a -> a.id?.takeIf { it.isNotBlank() }?.let { ArtistId(it) } },
            artistNames = artists.orEmpty().map { it.name }.filter { it.isNotBlank() },
            albumId = album?.id?.takeIf { it.isNotBlank() },
            albumName = album?.name?.takeIf { it.isNotBlank() },
            thumbnailUrl = thumbnails.lastOrNull()?.url,
            durationSeconds = durationSeconds ?: 0,
            videoType = videoType,
            isLive = isLive,
            isExplicit = isExplicit == true,
            sourcePool = SlotPool.FRESHNESS,
            originTag = OriginTag.NEW_RELEASE,
            originLabel = album?.name?.takeIf { it.isNotBlank() } ?: shelfTitle,
        )
    }

    override suspend fun fetchYtmHomeShelves(
        moodParams: String?,
    ): ProviderOutcome<List<YtmPassthroughSection>> {
        val viewStr = resolveViewString()
        val songStr = resolveSongString()
        val homeFlow = homeSingleFlight?.homeData(moodParams, viewStr, songStr) {
            homeRepository.getHomeData(moodParams, viewStr, songStr)
        } ?: homeRepository.getHomeData(moodParams, viewStr, songStr)
        return when (val res = awaitResource("ytmHome", homeFlow)) {
            is ProviderOutcome.Ok -> {
                val sections = res.data.second.mapNotNull { homeItem ->
                    val items = homeItem.contents.filterNotNull().mapNotNull { it.toPassthroughItem() }
                    if (items.isEmpty()) return@mapNotNull null
                    YtmPassthroughSection(
                        title = homeItem.title,
                        subtitle = homeItem.subtitle,
                        thumbnailUrl = homeItem.thumbnail?.lastOrNull()?.url,
                        browseId = homeItem.moreEndpoint?.browseId,
                        params = homeItem.moreEndpoint?.params,
                        items = items,
                    )
                }
                ProviderOutcome.Ok(sections)
            }
            is ProviderOutcome.Partial -> ProviderOutcome.Ok(emptyList())
            is ProviderOutcome.TimedOut -> res
            is ProviderOutcome.Failed -> res
        }
    }

    override suspend fun searchArtists(query: String): ProviderOutcome<List<ArtistNode>> {
        val q = query.trim()
        if (q.isEmpty()) return ProviderOutcome.Ok(emptyList())
        return when (val res = awaitResource("searchArtists", searchRepository.getSearchDataArtist(q))) {
            is ProviderOutcome.Ok -> {
                val artists = res.data.mapNotNull { item ->
                    if (item.browseId.isBlank()) return@mapNotNull null
                    ArtistNode(
                        artistId = ArtistId(item.browseId),
                        name = item.artist,
                        thumbnailUrl = item.thumbnails.lastOrNull()?.url,
                        originTag = OriginTag.ANCHOR_ARTIST_TOP,
                    )
                }
                ProviderOutcome.Ok(artists)
            }
            is ProviderOutcome.Partial -> ProviderOutcome.Ok(emptyList())
            is ProviderOutcome.TimedOut -> res
            is ProviderOutcome.Failed -> res
        }
    }

    override suspend fun searchGenres(): ProviderOutcome<List<GenreMixItem>> =
        fetchGenreMixes(preferredGenres = emptyList(), moodParams = null, limit = 40)

    private fun ResultSong.toCandidate(
        pool: SlotPool,
        originTag: OriginTag,
        originLabel: String?,
    ): CandidateItem? {
        if (videoId.isBlank()) return null
        return CandidateItem(
            trackKey = TrackKey(videoId),
            videoId = videoId,
            title = title,
            artistIds = artists.orEmpty().mapNotNull { a -> a.id?.takeIf { it.isNotBlank() }?.let { ArtistId(it) } },
            artistNames = artists.orEmpty().map { it.name }.filter { it.isNotBlank() },
            albumId = album.id.takeIf { it.isNotBlank() },
            albumName = album.name.takeIf { it.isNotBlank() },
            thumbnailUrl = thumbnails.lastOrNull()?.url,
            durationSeconds = durationSeconds,
            videoType = videoType,
            isLive = isLive,
            isExplicit = isExplicit,
            sourcePool = pool,
            originTag = originTag,
            originLabel = originLabel,
        )
    }

    private fun Track.toCandidate(
        pool: SlotPool,
        originTag: OriginTag,
        originLabel: String?,
    ): CandidateItem? {
        if (videoId.isBlank()) return null
        return CandidateItem(
            trackKey = TrackKey(videoId),
            videoId = videoId,
            title = title,
            artistIds = artists.orEmpty().mapNotNull { a -> a.id?.takeIf { it.isNotBlank() }?.let { ArtistId(it) } },
            artistNames = artists.orEmpty().map { it.name }.filter { it.isNotBlank() },
            albumId = album?.id?.takeIf { it.isNotBlank() },
            albumName = album?.name?.takeIf { it.isNotBlank() },
            thumbnailUrl = thumbnails?.lastOrNull()?.url,
            durationSeconds = durationSeconds ?: 0,
            videoType = videoType,
            isExplicit = isExplicit,
            sourcePool = pool,
            originTag = originTag,
            originLabel = originLabel,
        )
    }

    private fun Content.toPassthroughItem(): YtmPassthroughItem? {
        val vid = videoId?.takeIf { it.isNotBlank() }
        val bid = browseId?.takeIf { it.isNotBlank() }
        val pid = playlistId?.takeIf { it.isNotBlank() }
        val id = vid ?: pid ?: bid ?: return null

        val kind = when {
            vid != null -> YtmPassthroughItem.Kind.TRACK
            bid != null && bid.startsWith("MPRE") -> YtmPassthroughItem.Kind.ALBUM
            bid != null && bid.startsWith("UC") -> YtmPassthroughItem.Kind.ARTIST
            pid != null || bid != null -> YtmPassthroughItem.Kind.PLAYLIST
            else -> return null
        }

        return YtmPassthroughItem(
            itemType = kind,
            id = id,
            title = title,
            subtitle = description ?: album?.name ?: artists?.joinToString(", ") { it.name },
            thumbnailUrl = thumbnails.lastOrNull()?.url,
            artistIds = artists.orEmpty().mapNotNull { a -> a.id?.takeIf { it.isNotBlank() }?.let { ArtistId(it) } },
            artistNames = artists.orEmpty().map { it.name }.filter { it.isNotBlank() },
            albumId = album?.id?.takeIf { it.isNotBlank() },
            browseId = bid,
            playlistId = pid,
            videoType = videoType,
            isExplicit = isExplicit == true,
            isLive = isLive,
        )
    }

    private suspend fun <T> awaitResource(
        provider: String,
        flow: Flow<Resource<T>>,
    ): ProviderOutcome<T> {
        return try {
            when (val res = flow.firstOrNull()) {
                is Resource.Success -> {
                    val data = res.data
                    if (data != null) ProviderOutcome.Ok(data) else ProviderOutcome.Failed(provider, "empty")
                }
                is Resource.Error -> ProviderOutcome.Failed(provider, res.message ?: "error")
                null -> ProviderOutcome.Failed(provider, "no_emission")
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            ProviderOutcome.Failed(provider, t.message ?: "exception")
        }
    }

    private suspend fun safeString(res: org.jetbrains.compose.resources.StringResource, fallback: String): String =
        runCatching { getString(res) }
            .onFailure { if (it is CancellationException) throw it }
            .getOrDefault(fallback)

    private suspend fun resolveViewString(): String =
        safeString(Res.string.view_count, "views")

    private suspend fun resolveSongString(): String =
        safeString(Res.string.song, "Song")

    private companion object {
        private const val ARTIST_CACHE_TTL_MS = 30_000L
        private const val MAX_ARTIST_CACHE_ENTRIES = 24
    }
}
