package com.streamify.brain.api

import com.streamify.brain.policy.AttributionToken
import com.streamify.brain.policy.LearnedUserPolicy
import kotlinx.serialization.Serializable
import kotlin.jvm.JvmInline

@Serializable
@JvmInline
value class TrackKey(val value: String)

@Serializable
@JvmInline
value class ArtistId(val value: String)

@Serializable
@JvmInline
value class GenreId(val value: String)

@Serializable
@JvmInline
value class PlaylistId(val value: String)

@Serializable
sealed interface SubjectRef {
    @Serializable
    data class Track(val trackKey: TrackKey) : SubjectRef

    @Serializable
    data class Artist(val artistId: ArtistId) : SubjectRef

    @Serializable
    data class Genre(val genreId: GenreId) : SubjectRef
}

@Serializable
enum class VetoReason {
    NOT_INTERESTED,
    BLOCKED_ARTIST,
    DISLIKED,
}

@Serializable
data class AnchorArtist(
    val artistId: ArtistId,
    val name: String,
    val thumbnailUrl: String? = null,
    val relatedArtistIds: List<ArtistId> = emptyList(),
    val genres: List<GenreId> = emptyList(),
)

@Serializable
enum class OriginTag {
    LISTENING_HISTORY,
    ANALYTICS_TOP,
    ANCHOR_ARTIST_TOP,
    FAVORITES,
    RELATED_ARTIST_TOP,
    PERSONAL_PLAYLIST,
    REGIONAL_CHART,
    GENRE_MIX,
    YTM_PERSONALIZED,
    CACHED_REMOTE,
    NEW_RELEASE,
}

@Serializable
enum class SlotPool {
    FAMILIAR,
    DISCOVERY,
    FRESHNESS,
}

@Serializable
enum class TempoBand {
    UNKNOWN,
    SLOW,
    MID,
    FAST,
    ;

    companion object {
        fun fromBpm(bpm: Int?): TempoBand = when {
            bpm == null || bpm !in 20..300 -> UNKNOWN
            bpm < 90 -> SLOW
            bpm < 130 -> MID
            else -> FAST
        }
    }
}

@Serializable
data class AudioFeatures(
    val trackKey: TrackKey,
    val bpm: Int? = null,
    val musicKey: String? = null,
    val keyScale: String? = null,
    val loudnessDb: Float? = null,
    val videoType: String? = null,
    val isLive: Boolean = false,
    /** Normalized arousal estimate in `0..1`, null when unavailable. */
    val energy: Float? = null,
    /** Normalized pleasantness estimate in `0..1`, null when unavailable. */
    val valence: Float? = null,
    val tempoBand: TempoBand = TempoBand.fromBpm(bpm),
    val releaseYear: Int? = null,
    /**
     * Provenance of [energy]/[valence]: `0` missing, `0.3` acoustic heuristic,
     * `0.8+` catalog-enriched. Consumers must gate affective goals on this.
     */
    val affectiveConfidence: Float = 0f,
)

@Serializable
data class CandidateItem(
    val trackKey: TrackKey,
    val videoId: String,
    val title: String,
    val artistIds: List<ArtistId> = emptyList(),
    val artistNames: List<String> = emptyList(),
    val albumId: String? = null,
    val albumName: String? = null,
    val thumbnailUrl: String? = null,
    val durationSeconds: Int = 0,
    val genres: List<GenreId> = emptyList(),
    val videoType: String? = null,
    val isLive: Boolean = false,
    val isExplicit: Boolean = false,
    val sourcePool: SlotPool,
    val originTag: OriginTag,
    val originLabel: String? = null,
    val ytmRank: Int? = null,
    val analyticsPlayCount: Int = 0,
    val recencyEpochMs: Long? = null,
    val audioFeatures: AudioFeatures? = null,
)

@Serializable
data class ArtistNode(
    val artistId: ArtistId,
    val name: String,
    val thumbnailUrl: String? = null,
    val genres: List<GenreId> = emptyList(),
    val relatedArtistIds: List<ArtistId> = emptyList(),
    val popularityHint: Double = 0.0,
    val originTag: OriginTag = OriginTag.RELATED_ARTIST_TOP,
    val originLabel: String? = null,
)

@Serializable
data class GenreMixItem(
    val id: String,
    val title: String,
    val subtitle: String? = null,
    val browseParams: String? = null,
    val thumbnailUrl: String? = null,
    val genreIds: List<GenreId> = emptyList(),
    val originTag: OriginTag = OriginTag.GENRE_MIX,
)

@Serializable
data class PlaylistSummary(
    val playlistId: PlaylistId,
    val title: String,
    val thumbnailUrl: String? = null,
    val trackCount: Int = 0,
    val trackKeys: List<TrackKey> = emptyList(),
    val previewTracks: List<CandidateItem> = emptyList(),
    val updatedAtEpochMs: Long = 0L,
)

@Serializable
data class ChartSummary(
    val regionCode: String,
    val tracks: List<CandidateItem> = emptyList(),
    val artists: List<ArtistNode> = emptyList(),
    val playlists: List<PlaylistSummary> = emptyList(),
)

@Serializable
data class PlayRecord(
    val trackKey: TrackKey,
    val videoId: String,
    val title: String,
    val artistIds: List<ArtistId> = emptyList(),
    val artistNames: List<String> = emptyList(),
    val albumId: String? = null,
    val albumName: String? = null,
    val thumbnailUrl: String? = null,
    val durationSeconds: Int = 0,
    val playedAtEpochMs: Long,
    val playCount: Int = 1,
    val videoType: String? = null,
    val genres: List<GenreId> = emptyList(),
    val isLive: Boolean = false,
)

@Serializable
sealed interface Reason {
    @Serializable
    data object RecentlyPlayed : Reason

    @Serializable
    data object YourTopSong : Reason

    @Serializable
    data class BecauseYouSelected(val artistName: String) : Reason

    @Serializable
    data object FromYourFavorites : Reason

    @Serializable
    data class SimilarTo(val artistName: String) : Reason

    @Serializable
    data class FromYourPlaylist(val playlistName: String) : Reason

    @Serializable
    data class TrendingIn(val region: String) : Reason

    @Serializable
    data class GenrePick(val genre: String) : Reason

    @Serializable
    data object BecauseYouLooped : Reason

    @Serializable
    data object RestedFavorite : Reason

    @Serializable
    data object CurrentVibeMatch : Reason

    @Serializable
    data object LateNightCluster : Reason

    @Serializable
    data object RecommendedForYou : Reason

    // Affect-layer reasons. Deliberately non-clinical: they describe the music, never the
    // listener's inferred mood or mental state.
    @Serializable
    data object EasyFavorite : Reason

    @Serializable
    data object Rediscover : Reason

    @Serializable
    data object SteadyFlow : Reason

    @Serializable
    data object FreshPicks : Reason

    @Serializable
    data object DeepSlowBurn : Reason

    @Serializable
    data object Energize : Reason
}

@Serializable
data class ScoreBreakdown(
    val total: Double,
    val components: Map<String, Double>,
    val fatigueMultiplier: Double,
    val dominantReason: Reason,
)

@Serializable
data class RankedTrackItem(
    val candidate: CandidateItem,
    val score: Double,
    val breakdown: ScoreBreakdown,
    val reason: Reason,
    val originTags: Set<OriginTag> = setOf(candidate.originTag),
    val attribution: AttributionToken? = null,
)

@Serializable
data class RankedArtistItem(
    val artist: ArtistNode,
    val score: Double,
    val reason: Reason,
)

@Serializable
data class RankedMixItem(
    val mix: GenreMixItem,
    val score: Double,
    val reason: Reason,
)

@Serializable
data class RankedPlaylistItem(
    val playlist: PlaylistSummary,
    val score: Double,
    val reason: Reason,
)

@Serializable
data class YtmPassthroughItem(
    val itemType: Kind,
    val id: String,
    val title: String,
    val subtitle: String? = null,
    val thumbnailUrl: String? = null,
    val artistIds: List<ArtistId> = emptyList(),
    val artistNames: List<String> = emptyList(),
    val albumId: String? = null,
    val browseId: String? = null,
    val playlistId: String? = null,
    val videoType: String? = null,
    val isExplicit: Boolean = false,
    val isLive: Boolean = false,
) {
    @Serializable
    enum class Kind {
        TRACK,
        ALBUM,
        PLAYLIST,
        ARTIST,
        PODCAST,
    }
}

/**
 * What a Speed Dial tile stands for. Container kinds open their detail screen; [TRACK] is the
 * fallback for history rows whose album cannot be resolved to a valid browse id, and plays directly.
 */
@Serializable
enum class SpeedDialKind {
    ALBUM,
    PLAYLIST,
    ARTIST,
    TRACK,
}

/**
 * One shortcut tile in [HomeShelf.SpeedDialShelf]. [id] is the album browse id, playlist id,
 * artist channel id or video id for the [kind]. [seedTrack] is the best ranked track behind the
 * tile, used for direct playback of [SpeedDialKind.TRACK] and for future instant-play affordances.
 */
@Serializable
data class SpeedDialItem(
    val kind: SpeedDialKind,
    val id: String,
    val title: String,
    val subtitle: String? = null,
    val thumbnailUrl: String? = null,
    val seedTrack: RankedTrackItem? = null,
    val tasteScore: Double = 0.0,
    val lastPlayedEpochMs: Long = 0L,
) {
    /** Stable per-slot key used by the K6 viewport lock. */
    val slotKey: String
        get() = "${kind.name.lowercase()}:$id"
}

@Serializable
data class YtmPassthroughSection(
    val title: String,
    val subtitle: String? = null,
    val thumbnailUrl: String? = null,
    val browseId: String? = null,
    val params: String? = null,
    val items: List<YtmPassthroughItem> = emptyList(),
)

@Serializable
sealed interface HomeShelf {
    val id: String
    val title: String

    @Serializable
    data class QuickPicksShelf(
        override val id: String,
        override val title: String,
        val items: List<RankedTrackItem>,
        val subtitleReason: Reason? = null,
        val framingKey: ShelfFramingKey? = null,
    ) : HomeShelf

    @Serializable
    data class ArtistCarouselShelf(
        override val id: String,
        override val title: String,
        val artists: List<RankedArtistItem>,
        val subtitleReason: Reason? = null,
    ) : HomeShelf

    @Serializable
    data class MixGridShelf(
        override val id: String,
        override val title: String,
        val mixes: List<RankedMixItem>,
        val subtitleReason: Reason? = null,
    ) : HomeShelf

    @Serializable
    data class ChartShelf(
        override val id: String,
        override val title: String,
        val regionCode: String,
        val tracks: List<RankedTrackItem>,
        val artists: List<RankedArtistItem> = emptyList(),
        val playlists: List<RankedPlaylistItem> = emptyList(),
    ) : HomeShelf

    @Serializable
    data class PlaylistShelf(
        override val id: String,
        override val title: String,
        val playlists: List<RankedPlaylistItem>,
        val highlightTracks: List<RankedTrackItem> = emptyList(),
    ) : HomeShelf

    @Serializable
    data class YtmPassthroughShelf(
        override val id: String,
        override val title: String,
        val subtitle: String? = null,
        val thumbnailUrl: String? = null,
        val browseId: String? = null,
        val params: String? = null,
        val items: List<YtmPassthroughItem>,
    ) : HomeShelf

    @Serializable
    data class NewReleasesShelf(
        override val id: String,
        override val title: String,
        val items: List<RankedTrackItem>,
        val subtitleReason: Reason? = null,
    ) : HomeShelf

    @Serializable
    data class SpeedDialShelf(
        override val id: String,
        override val title: String,
        val items: List<SpeedDialItem>,
        val suppressedYtmDuplicate: Boolean = false,
    ) : HomeShelf

    @Serializable
    data class MicroVibeShelf(
        override val id: String,
        override val title: String,
        val items: List<RankedTrackItem>,
        val seedTitle: String? = null,
        val subtitleReason: Reason? = null,
    ) : HomeShelf

    @Serializable
    data class JumpBackInShelf(
        override val id: String,
        override val title: String,
        val items: List<RankedTrackItem>,
    ) : HomeShelf
}

@Serializable
enum class FeedPhase {
    INITIAL,
    LOCAL_READY,
    HYDRATED,
}

@Serializable
data class HomeFeedSnapshot(
    val sessionId: String,
    val revision: Long,
    val phase: FeedPhase,
    val needsCalibration: Boolean,
    val shelves: List<HomeShelf>,
    val hasStagedRefresh: Boolean = false,
    val degradedProviders: List<String> = emptyList(),
    val generatedAtEpochMs: Long = 0L,
    val feedChoiceBudget: FeedChoiceBudget? = null,
    val sessionSteeringState: SessionSteeringState = SessionSteeringState(),
    val trustRepairDirective: TrustRepairDirective? = null,
) {
    companion object {
        val Empty = HomeFeedSnapshot(
            sessionId = "initial",
            revision = 0L,
            phase = FeedPhase.INITIAL,
            needsCalibration = false,
            shelves = emptyList(),
        )
    }
}

@Serializable
enum class InitiationSource {
    UNKNOWN,
    SEARCH,
    USER_TAP_SHELF,
    LIBRARY,
    QUEUE_MANUAL,
    AUTOPLAY,
    REPEAT,
}

@Serializable
enum class DayType {
    WEEKDAY,
    WEEKEND,
    ;

    companion object {
        fun fromDayOfWeek(dayOfWeek: Int): DayType =
            if (dayOfWeek == 6 || dayOfWeek == 7) WEEKEND else WEEKDAY
    }
}

@Serializable
enum class OutputRoute {
    UNKNOWN,
    PHONE_SPEAKER,
    HEADPHONES,
    CAR_BT,
    DESKTOP,
    CAST,
}

/**
 * Coarse output classification used to decide whether a volume change is hedonic or
 * environmental. Deliberately separate from [OutputRoute] so the affect layer can evolve
 * without changing the playback routing contract.
 */
@Serializable
enum class AudioRouteClass {
    UNKNOWN,
    PHONE_SPEAKER,
    WIRED_OR_BT_HEADPHONES,
    EXTERNAL_SPEAKER_OR_CAST,
    CAR,
    DESKTOP,
    ;

    companion object {
        fun fromOutputRoute(route: OutputRoute): AudioRouteClass = when (route) {
            OutputRoute.UNKNOWN -> UNKNOWN
            OutputRoute.PHONE_SPEAKER -> PHONE_SPEAKER
            OutputRoute.HEADPHONES -> WIRED_OR_BT_HEADPHONES
            OutputRoute.CAR_BT -> CAR
            OutputRoute.DESKTOP -> DESKTOP
            OutputRoute.CAST -> EXTERNAL_SPEAKER_OR_CAST
        }
    }
}

@Serializable
enum class ExitReason {
    UNKNOWN,
    FINISHED,
    USER_SKIP,
    REPLACED_FROM_PAUSE,
    PLAYBACK_ERROR,
}

sealed interface HomeEvent {
    data class TrackImpression(
        val trackKey: TrackKey,
        val artistIds: List<ArtistId> = emptyList(),
        val shelfId: String,
        val slotIndex: Int,
        val visibleFraction: Float = 1.0f,
        val dwellMs: Long = 0L,
    ) : HomeEvent

    data class ViewportLocked(
        val shelfId: String,
        val lockedTrackKeys: List<TrackKey>,
    ) : HomeEvent

    /**
     * Generic K6 lock for container shelves (Speed Dial): freezes the visible prefix identified by
     * [SpeedDialItem.slotKey] instead of track keys.
     */
    data class ViewportLockedSlots(
        val shelfId: String,
        val lockedSlotKeys: List<String>,
    ) : HomeEvent

    data class PlayFinished(
        val trackKey: TrackKey,
        val artistIds: List<ArtistId>,
        val genres: List<GenreId> = emptyList(),
        val albumId: String? = null,
        val playedMs: Long,
        val durationMs: Long,
        val sourceOrigin: OriginTag? = null,
        val shelfId: String? = null,
        val slotIndex: Int? = null,
        val initiationSource: InitiationSource = InitiationSource.UNKNOWN,
        val outputRoute: OutputRoute = OutputRoute.UNKNOWN,
        val seekBackCount: Int = 0,
        val exitReason: ExitReason = ExitReason.FINISHED,
        val engagedLyrics: Boolean = false,
        val isExplicitReplay: Boolean = false,
        val savedOrQueued: Boolean = false,
        val lyricsEngagedSec: Int = 0,
        val seekBackTargetFraction: Float? = null,
        val stableRouteVolumeDeltaDb: Float? = null,
        val audioRouteClass: AudioRouteClass = AudioRouteClass.UNKNOWN,
        val isPrivateSession: Boolean = false,
        val playbackContext: PlaybackContextFact? = null,
        val lyricsInteraction: LyricsInteractionFact? = null,
        val surfaceFacts: TrackSurfaceFacts? = null,
        val wasAutoResumedOnRouteConnect: Boolean = false,
        val consecutiveSameTrackLoopIndex: Int = 0,
        val origin: PlaybackOriginContext = PlaybackOriginContext.SOLO,
    ) : HomeEvent

    data class TrackSkipped(
        val trackKey: TrackKey,
        val artistIds: List<ArtistId>,
        val genres: List<GenreId> = emptyList(),
        val playedMs: Long,
        val durationMs: Long,
        val sourceOrigin: OriginTag? = null,
        val initiationSource: InitiationSource = InitiationSource.UNKNOWN,
        val outputRoute: OutputRoute = OutputRoute.UNKNOWN,
        val seekBackCount: Int = 0,
        val exitReason: ExitReason = ExitReason.USER_SKIP,
        val engagedLyrics: Boolean = false,
        val isExplicitReplay: Boolean = false,
        val savedOrQueued: Boolean = false,
        val lyricsEngagedSec: Int = 0,
        val seekBackTargetFraction: Float? = null,
        val stableRouteVolumeDeltaDb: Float? = null,
        val audioRouteClass: AudioRouteClass = AudioRouteClass.UNKNOWN,
        val isPrivateSession: Boolean = false,
        val playbackContext: PlaybackContextFact? = null,
        val lyricsInteraction: LyricsInteractionFact? = null,
        val surfaceFacts: TrackSurfaceFacts? = null,
        val wasAutoResumedOnRouteConnect: Boolean = false,
        val consecutiveSameTrackLoopIndex: Int = 0,
        val origin: PlaybackOriginContext = PlaybackOriginContext.SOLO,
    ) : HomeEvent

    data class QueuePromoted(
        val trackKey: TrackKey,
        val artistIds: List<ArtistId> = emptyList(),
        val genres: List<GenreId> = emptyList(),
        val isPlayNext: Boolean = false,
    ) : HomeEvent

    data class QueueEvicted(
        val trackKey: TrackKey,
        val artistIds: List<ArtistId> = emptyList(),
        val genres: List<GenreId> = emptyList(),
    ) : HomeEvent

    data class OutputRouteChanged(
        val outputRoute: OutputRoute,
    ) : HomeEvent

    data class ShelfSkipped(
        val shelfId: String,
    ) : HomeEvent

    data class ConnectivityChanged(
        val isOffline: Boolean,
    ) : HomeEvent

    data class TrackLiked(
        val trackKey: TrackKey,
        val artistIds: List<ArtistId> = emptyList(),
        val genres: List<GenreId> = emptyList(),
        val isLiked: Boolean,
    ) : HomeEvent

    data class PlaylistAdded(
        val trackKey: TrackKey,
        val artistIds: List<ArtistId> = emptyList(),
        val genres: List<GenreId> = emptyList(),
        val playlistId: PlaylistId,
    ) : HomeEvent

    data class PlaylistRemoved(
        val trackKey: TrackKey,
        val artistIds: List<ArtistId> = emptyList(),
        val genres: List<GenreId> = emptyList(),
        val playlistId: PlaylistId,
    ) : HomeEvent

    data class SearchResultSelected(
        val trackKey: TrackKey? = null,
        val artistIds: List<ArtistId> = emptyList(),
        val genres: List<GenreId> = emptyList(),
    ) : HomeEvent

    data class TrackVetoed(
        val trackKey: TrackKey,
        val artistIds: List<ArtistId> = emptyList(),
        val reason: VetoReason = VetoReason.NOT_INTERESTED,
        val trackTitle: String? = null,
    ) : HomeEvent

    data class ArtistVetoed(
        val artistId: ArtistId,
        val artistName: String? = null,
        val reason: VetoReason = VetoReason.BLOCKED_ARTIST,
    ) : HomeEvent

    data class GenreVetoed(
        val genreId: GenreId,
        val reason: VetoReason = VetoReason.DISLIKED,
    ) : HomeEvent

    data class UnvetoTrack(
        val trackKey: TrackKey,
    ) : HomeEvent

    data class UnvetoArtist(
        val artistId: ArtistId,
        val artistName: String? = null,
    ) : HomeEvent

    data class MoodFilterChanged(
        val moodParams: String?,
        val moodLabel: String? = null,
        val moodKey: String? = null,
    ) : HomeEvent

    data class RegionChanged(
        val regionCode: String,
    ) : HomeEvent

    data class YouTubeLoginChanged(
        val isLoggedIn: Boolean,
    ) : HomeEvent

    /** Fired when the user explicitly toggles or cancels a sleep timer. */
    data class SleepTimerStateChanged(
        val active: Boolean,
        val remainingMs: Long?,
        val timestampMs: Long,
    ) : HomeEvent

    /** Fired on route switch with resolved [AcousticSpace] so read-isolation masks update immediately. */
    data class AcousticSpaceChanged(
        val previousSpace: AcousticSpace,
        val currentSpace: AcousticSpace,
        val transitionKind: RouteTransitionKind,
        val wasAutoResumeTriggered: Boolean,
        val timestampMs: Long,
    ) : HomeEvent

    /** Fired on explicit app lifecycle background/idle flush to let staging commit safely. */
    data class SessionBoundaryHint(
        val reason: BoundaryReason,
        val timestampMs: Long,
    ) : HomeEvent

    /** Passed once on engine init / locale change; never persisted in SignalLogPort. */
    data class DeviceEnvironmentUpdated(
        val formFactor: DeviceFormFactor,
        val deviceLocalesIso: List<String>,
    ) : HomeEvent

    data class SessionSteeringChanged(
        val familiarity: FamiliarityNudge? = null,
        val arousal: ArousalNudge? = null,
        val vocal: VocalNudge? = null,
        val timestampMs: Long,
    ) : HomeEvent

    data class RoomDjToggled(
        val enabled: Boolean,
        val timestampMs: Long,
    ) : HomeEvent

    data object ResetSessionSteering : HomeEvent

    /** Emitted by HomeScreen when user browses >= 12s without starting playback. */
    data class HomeBrowsingStalled(
        val dwellMs: Long,
        val scrollReversals: Int,
        val timestampMs: Long,
    ) : HomeEvent

    /** Reversible session/day dismissal (unlike permanent TrackVetoed / ArtistVetoed). */
    data class TrackDeferredForNow(
        val trackId: String,
        val scope: DeferScope,
        val timestampMs: Long,
    ) : HomeEvent
}

sealed interface ProviderOutcome<out T> {
    data class Ok<T>(val data: T) : ProviderOutcome<T>
    data class Partial<T>(val data: T, val reason: String) : ProviderOutcome<T>
    data class TimedOut(val provider: String) : ProviderOutcome<Nothing>
    data class Failed(val provider: String, val reason: String) : ProviderOutcome<Nothing>

    fun valueOrNull(): T? = when (this) {
        is Ok -> data
        is Partial -> data
        is TimedOut, is Failed -> null
    }
}

@Serializable
enum class CircadianBucket {
    MORNING,
    AFTERNOON,
    EVENING,
    NIGHT,
    ;

    companion object {
        fun fromHour(hourOfDay: Int): CircadianBucket = when (((hourOfDay % 24) + 24) % 24) {
            in 5..11 -> MORNING
            in 12..17 -> AFTERNOON
            in 18..21 -> EVENING
            else -> NIGHT
        }
    }
}

@Serializable
data class AcousticProfile(
    val preferredBpmMin: Int? = null,
    val preferredBpmMax: Int? = null,
    val preferredBpmCenter: Double? = null,
    val preferredLoudnessDb: Double? = null,
    val dominantKeys: List<String> = emptyList(),
    val sampleCount: Int = 0,
)

@Serializable
data class TasteSnapshot(
    val cursor: Long = 0L,
    val totalEffectivePlayMass: Double = 0.0,
    val anchorShrinkageFactor: Double = 1.0,
    val hasCalibration: Boolean = false,
    val anchorArtists: List<AnchorArtist> = emptyList(),
    val anchorGenres: List<GenreId> = emptyList(),
    val artistScores: Map<ArtistId, Double> = emptyMap(),
    val genreScores: Map<GenreId, Double> = emptyMap(),
    val trackScores: Map<TrackKey, Double> = emptyMap(),
    val vetoedTracks: Set<TrackKey> = emptySet(),
    val vetoedArtists: Set<ArtistId> = emptySet(),
    val vetoedTrackLabels: Map<TrackKey, String> = emptyMap(),
    val vetoedArtistLabels: Map<ArtistId, String> = emptyMap(),
    val circadianArtistScores: Map<CircadianBucket, Map<ArtistId, Double>> = emptyMap(),
    val circadianGenreScores: Map<CircadianBucket, Map<GenreId, Double>> = emptyMap(),
    val circadianAcousticProfiles: Map<CircadianBucket, AcousticProfile> = emptyMap(),
    val circadianAcousticClusters: Map<String, List<AcousticProfile>> = emptyMap(),
    val globalAcousticProfile: AcousticProfile = AcousticProfile(),
    val coPlayNeighbors: Map<TrackKey, Map<TrackKey, Double>> = emptyMap(),
    val relatedArtistGraph: Map<ArtistId, Set<ArtistId>> = emptyMap(),
    val artistGenres: Map<ArtistId, Set<GenreId>> = emptyMap(),
    val albumScores: Map<String, Double> = emptyMap(),
    val learnedPolicy: LearnedUserPolicy = LearnedUserPolicy(),
    val memoryHorizonMix: Double = 0.5,
)
