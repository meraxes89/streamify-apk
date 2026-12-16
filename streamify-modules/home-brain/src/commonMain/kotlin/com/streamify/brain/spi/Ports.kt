package com.streamify.brain.spi

import com.streamify.brain.api.AnchorArtist
import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.ArtistNode
import com.streamify.brain.api.AudioFeatures
import com.streamify.brain.api.CandidateItem
import com.streamify.brain.api.ChartSummary
import com.streamify.brain.api.CircadianBucket
import com.streamify.brain.api.GenreId
import com.streamify.brain.api.GenreMixItem
import com.streamify.brain.api.OriginTag
import com.streamify.brain.api.OutputRoute
import com.streamify.brain.api.PlayRecord
import com.streamify.brain.api.PlaylistSummary
import com.streamify.brain.api.ProviderOutcome
import com.streamify.brain.api.Signal
import com.streamify.brain.api.SignalEnvelope
import com.streamify.brain.api.TrackKey
import com.streamify.brain.api.YtmPassthroughSection
import com.streamify.brain.candidate.DiscoveryRingBufferSnapshot
import com.streamify.brain.pillar1.Pillar1PersistedState
import com.streamify.brain.pillar2.Pillar2PersistedState
import com.streamify.brain.policy.LearnedUserPolicy
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

interface SignalLogPort {
    suspend fun append(signal: Signal): Long

    suspend fun readAfter(cursor: Long, limit: Int = 500): List<SignalEnvelope>

    suspend fun latestCursor(): Long

    fun tail(): Flow<SignalEnvelope>

    suspend fun clear()
}

interface LibraryPort {
    suspend fun favorites(): List<CandidateItem>

    suspend fun history(limit: Int = 100): List<PlayRecord>

    suspend fun analyticsTopTracks(limit: Int = 50): List<CandidateItem>

    suspend fun playlists(): List<PlaylistSummary>

    suspend fun followedArtists(): List<ArtistNode>

    suspend fun knownArtists(limit: Int = 200): List<ArtistNode> = emptyList()

    suspend fun audioFeatures(trackIds: List<TrackKey>): Map<TrackKey, AudioFeatures>
}

interface CatalogPort {
    suspend fun isYouTubeLoggedIn(): Boolean = false

    suspend fun fetchArtistTopTracks(
        artistId: ArtistId,
        artistName: String,
        limit: Int = 10,
        originTag: OriginTag = OriginTag.RELATED_ARTIST_TOP,
    ): ProviderOutcome<List<CandidateItem>>

    suspend fun fetchRelatedArtists(
        artistId: ArtistId,
        artistName: String,
        limit: Int = 10,
    ): ProviderOutcome<List<ArtistNode>>

    suspend fun fetchTrackRadio(
        seedTrackIds: List<TrackKey>,
        perSeed: Int = 10,
    ): ProviderOutcome<List<CandidateItem>>

    /**
     * Fetches `RDAMVM` track radio for [seedTrackId] and automatically pulls one continuation
     * page when the initial response yields fewer than 20 tracks.
     */
    suspend fun fetchTrackRadioWithContinuation(
        seedTrackId: TrackKey,
        limit: Int = 25,
    ): ProviderOutcome<List<CandidateItem>> = fetchTrackRadio(listOf(seedTrackId), perSeed = limit)

    /**
     * Fetches an `RDEM` artist radio (deep cuts + sonic peers rather than commercial top 8 hits).
     */
    suspend fun fetchArtistRadio(
        artistId: ArtistId,
        artistName: String,
        limit: Int = 20,
    ): ProviderOutcome<List<CandidateItem>> = ProviderOutcome.Ok(emptyList())

    /**
     * Searches community-curated playlists containing both [trackATitle] and [trackBTitle]
     * (falling back to artist names), filters to 20–100 track playlists, and returns ±5
     * neighboring tracks around the matched seeds.
     */
    suspend fun fetchCommunityPlaylistCoOccurrence(
        trackATitle: String,
        artistA: String,
        trackBTitle: String,
        artistB: String,
        trackAKey: TrackKey,
        trackBKey: TrackKey,
        limit: Int = 15,
    ): ProviderOutcome<List<CandidateItem>> = ProviderOutcome.Ok(emptyList())

    suspend fun fetchGenreMixes(
        preferredGenres: List<GenreId>,
        moodParams: String? = null,
        limit: Int = 12,
    ): ProviderOutcome<List<GenreMixItem>>

    suspend fun fetchRegionalCharts(
        regionCode: String,
        limit: Int = 20,
    ): ProviderOutcome<ChartSummary>

    /**
     * Personalized "New releases" — albums fresh from YouTube Music. [artistFilter], when non-null,
     * restricts results to releases whose primary artist matches (by ID or normalized name) one of
     * the given known artists; null means unfiltered. Adapters are free to return
     * [ProviderOutcome.Ok] with an empty list when nothing matches.
     */
    suspend fun fetchNewReleases(
        artistFilter: Set<ArtistId>?,
        artistNameFilter: Set<String>?,
        limit: Int = 12,
    ): ProviderOutcome<List<CandidateItem>> = ProviderOutcome.Ok(emptyList())

    /**
     * Real tracks behind a mood/genre browse page ([GenreMixItem.browseParams]). Adapters pick the
     * playlists to hydrate; the caller decides which mixes to ask for and how many tracks it needs.
     */
    suspend fun fetchMixTracks(
        mixes: List<GenreMixItem>,
        perMix: Int = 10,
    ): ProviderOutcome<List<CandidateItem>> = ProviderOutcome.Ok(emptyList())

    suspend fun fetchYtmHomeShelves(
        moodParams: String? = null,
    ): ProviderOutcome<List<YtmPassthroughSection>>

    suspend fun searchArtists(query: String): ProviderOutcome<List<ArtistNode>>

    suspend fun searchGenres(): ProviderOutcome<List<GenreMixItem>>
}

data class MergedCandidate(
    val primary: CandidateItem,
    val originTags: Set<OriginTag>,
    val originLabels: Map<OriginTag, String>,
    val bestAnalyticsPlayCount: Int,
    val bestYtmRank: Int?,
    val latestRecencyEpochMs: Long?,
)

interface IdentityResolver {
    fun canonicalTrackKey(
        rawVideoId: String?,
        title: String,
        primaryArtist: String?,
    ): TrackKey

    fun normalizeTitle(title: String): String

    fun normalizeArtist(artist: String): String

    /**
     * Canonical cross-ID artist identity: bridges an [ArtistId] (official `UC…` channel, auto
     * generated Topic channel, …) with a normalized artist name so the same human artist matches
     * regardless of which ID variant or bare name a provider happened to return. Pure and stable
     * for a given pair — no persistence.
     */
    fun canonicalArtistKey(
        artistId: ArtistId?,
        artistName: String?,
    ): String

    /**
     * All canonical artist keys a candidate track's identity maps to — its artist IDs plus the
     * normalized primary artist name, deduplicated. Empty when the track carries no artist
     * information at all.
     */
    fun canonicalArtistKeys(
        artistIds: List<ArtistId>,
        artistNames: List<String>,
    ): Set<String>

    fun deduplicateTracks(candidates: List<CandidateItem>): List<MergedCandidate>
}

@Serializable
enum class ExposureKind {
    IMPRESSED,
    PLAYED,
    DISMISSED,
    SHELF_SKIPPED,
}

@Serializable
data class ExposureRecord(
    val trackKey: TrackKey,
    val artistIds: List<ArtistId> = emptyList(),
    val shelfId: String,
    val slotIndex: Int = 0,
    val atEpochMs: Long,
    val kind: ExposureKind,
    val visibleFraction: Float = 1.0f,
    val dwellMs: Long = 0L,
) {
    /** True when this record is a dismissal matching the un-vetoed track or artist IDs. */
    fun matchesDismissal(
        targetTrackKey: TrackKey? = null,
        targetArtistIds: List<ArtistId> = emptyList(),
    ): Boolean {
        if (kind != ExposureKind.DISMISSED) return false
        if (targetTrackKey != null && trackKey == targetTrackKey) return true
        if (targetArtistIds.isNotEmpty() && trackKey.value.isEmpty() && artistIds.any { it in targetArtistIds }) {
            return true
        }
        return false
    }
}

interface ExposureStorePort {
    suspend fun readRecent(sinceEpochMs: Long): List<ExposureRecord>

    suspend fun append(record: ExposureRecord)

    suspend fun pruneBefore(cutoffEpochMs: Long)

    /** Removes any [ExposureKind.DISMISSED] records matching [trackKey] or [artistIds] when un-vetoed. */
    suspend fun clearDismissed(
        trackKey: TrackKey? = null,
        artistIds: List<ArtistId> = emptyList(),
    ) {}

    /** Flushes any buffered records to durable storage; no-op for unbuffered implementations. */
    suspend fun flush() {}

    /** Cancels pending flushes and clears buffered/persisted exposure records. */
    suspend fun clear() {}
}

@Serializable
data class CachedCandidatePool(
    val cachedAtEpochMs: Long,
    val regionCode: String,
    val candidates: List<CandidateItem> = emptyList(),
    val artists: List<ArtistNode> = emptyList(),
    val mixes: List<GenreMixItem> = emptyList(),
    val chart: ChartSummary? = null,
    val discoveryRingBuffer: DiscoveryRingBufferSnapshot? = null,
)

interface CandidateCachePort {
    suspend fun read(maxAgeMs: Long, nowEpochMs: Long): CachedCandidatePool?

    suspend fun write(pool: CachedCandidatePool)
}

@Serializable
data class PersistedAcousticAccumulator(
    val bpmSum: Double = 0.0,
    val bpmCount: Int = 0,
    val bpmMin: Int? = null,
    val bpmMax: Int? = null,
    val loudnessSum: Double = 0.0,
    val loudnessCount: Int = 0,
    val keyCounts: Map<String, Int> = emptyMap(),
)

@Serializable
data class PersistedTasteState(
    val cursor: Long = 0L,
    val lastFoldEpochMs: Long = 0L,
    val totalEffectivePlayMass: Double = 0.0,
    val anchorArtists: List<AnchorArtist> = emptyList(),
    val anchorGenres: List<GenreId> = emptyList(),
    val calibrationRevision: Int = 0,
    val trackPlayWeights: Map<TrackKey, Double> = emptyMap(),
    val trackPlayFastWeights: Map<TrackKey, Double> = emptyMap(),
    val trackPlaySlowWeights: Map<TrackKey, Double> = emptyMap(),
    val trackSkipWeights: Map<TrackKey, Double> = emptyMap(),
    val trackFavWeights: Map<TrackKey, Double> = emptyMap(),
    val artistWeights: Map<ArtistId, Double> = emptyMap(),
    val artistFastWeights: Map<ArtistId, Double> = emptyMap(),
    val artistSlowWeights: Map<ArtistId, Double> = emptyMap(),
    val genreWeights: Map<GenreId, Double> = emptyMap(),
    val genreFastWeights: Map<GenreId, Double> = emptyMap(),
    val genreSlowWeights: Map<GenreId, Double> = emptyMap(),
    val albumWeights: Map<String, Double> = emptyMap(),
    val trackArtists: Map<TrackKey, List<ArtistId>> = emptyMap(),
    val trackGenres: Map<TrackKey, List<GenreId>> = emptyMap(),
    val artistGenres: Map<ArtistId, Set<GenreId>> = emptyMap(),
    val relatedArtists: Map<ArtistId, Set<ArtistId>> = emptyMap(),
    val coPlayEdges: Map<TrackKey, Map<TrackKey, Double>> = emptyMap(),
    val recentTrackPlayTimes: Map<TrackKey, Long> = emptyMap(),
    val lastSessionTrack: TrackKey? = null,
    val lastSessionTrackAtMs: Long = 0L,
    val likedTracks: Set<TrackKey> = emptySet(),
    val vetoedTracks: Map<TrackKey, Long> = emptyMap(),
    val vetoedArtists: Map<ArtistId, Long> = emptyMap(),
    val vetoedTrackLabels: Map<TrackKey, String> = emptyMap(),
    val vetoedArtistLabels: Map<ArtistId, String> = emptyMap(),
    val circadianArtists: Map<CircadianBucket, Map<ArtistId, Double>> = emptyMap(),
    val circadianGenres: Map<CircadianBucket, Map<GenreId, Double>> = emptyMap(),
    val circadianAcoustics: Map<CircadianBucket, PersistedAcousticAccumulator> = emptyMap(),
    val circadianAcousticClusters: Map<String, List<PersistedAcousticAccumulator>> = emptyMap(),
    val globalAcoustics: PersistedAcousticAccumulator = PersistedAcousticAccumulator(),
    val acousticEnrichedTracks: Set<TrackKey> = emptySet(),
    val learnedPolicy: LearnedUserPolicy = LearnedUserPolicy(),
    val pillar1State: Pillar1PersistedState? = null,
    val pillar2State: Pillar2PersistedState? = null,
)

@Serializable
data class StoredTasteModel(
    val version: Int,
    val cursor: Long,
    val state: PersistedTasteState,
)

interface TasteStorePort {
    suspend fun read(): StoredTasteModel?

    suspend fun write(stored: StoredTasteModel)

    suspend fun clear()
}

/**
 * Durable, on-device storage for the affect layer. Implementations must never send this data
 * off the device; it is hedonic memory, not telemetry.
 */
interface AffectStorePort {
    suspend fun read(): com.streamify.brain.affect.PersistedAffectState?

    suspend fun write(state: com.streamify.brain.affect.PersistedAffectState)

    suspend fun clear()
}

interface BrainClock {
    fun nowEpochMs(): Long

    /** Monotonic millisecond clock; defaults to [nowEpochMs] so fake clocks remain deterministic. */
    fun monotonicNowMs(): Long = nowEpochMs()

    fun localHourOfDay(): Int

    fun regionCode(): String

    /** ISO day of week (`1` = Monday .. `7` = Sunday). */
    fun localDayOfWeek(): Int = 1

    fun outputRoute(): OutputRoute = OutputRoute.UNKNOWN
}

@Serializable
data class PropensityLedgerQuery(
    val sinceEpochMs: Long = 0L,
    val limit: Int = 15_000,
)

/**
 * Bounded on-device WAL for logged bandit propensities & observed rewards (90-day / 15,000-record cap).
 * Implementations must deduplicate by `token.decisionId` and never transmit records off-device.
 */
interface PriorAssetPort {
    /**
     * Loads and cryptographically verifies (SHA-256 + unified Ed25519 key + anti-rollback)
     * the `SPRA v1` public prior payload, returning raw `SPRA` bytes or `null` on failure.
     */
    suspend fun loadVerifiedBundle(): ByteArray?
}

interface PropensityLedgerPort {
    suspend fun record(entry: com.streamify.brain.policy.PropensityRecord)

    suspend fun window(query: PropensityLedgerQuery = PropensityLedgerQuery()): List<com.streamify.brain.policy.PropensityRecord>

    suspend fun pruneBefore(cutoffEpochMs: Long) {}

    suspend fun clear()
}
