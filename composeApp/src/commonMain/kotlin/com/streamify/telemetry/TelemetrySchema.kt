package com.streamify.telemetry

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
enum class DevicePlatform {
    ANDROID,
    DESKTOP,
    IOS,
    WEB,
    UNKNOWN,
}

@Serializable
enum class PlayOutcome {
    COMPLETED,
    QUALIFIED_PARTIAL,
    OUTRO_SKIP,
    MID_SKIP,
    BOUNCE_SKIP,
    SCRUB_PASS,
    ERROR_ABORT,
    UNKNOWN,
}

@Serializable
enum class ExitReason {
    ENDED,
    USER_NEXT,
    USER_PREV,
    USER_REPLACED,
    IDLE_EXPIRED,
    APP_STOP,
    ERROR,
    UNKNOWN,
}

@Serializable
enum class SourceSurface {
    HOME_QUICK_PICKS,
    SEARCH,
    RADIO,
    ALBUM,
    PLAYLIST,
    LIBRARY,
    DOWNLOADS,
    JAM,
    UNKNOWN,
}

@Serializable
enum class InteractionKind {
    LIKED,
    UNLIKED,
    SHARED,
    PLAYLIST_ADDED,
    DOWNLOADED,
    ARTIST_FOLLOWED,
    UNKNOWN,
}

@Serializable
enum class JamRole {
    HOST,
    GUEST,
    NONE,
}

@Serializable
enum class ContentType {
    MUSIC,
    VIDEO,
    PODCAST,
    AMBIENT_UTILITY,
    UNKNOWN,
}

@Serializable
enum class TelemetryOutputRoute {
    HEADPHONES,
    SPEAKER,
    CAR_BT,
    DESKTOP,
    CAST,
    UNKNOWN,
}

object TelemetryInteractionFlags {
    const val LIKED_DURING = 1 shl 0
    const val SHARED_DURING = 1 shl 1
    const val PLAYLIST_ADDED = 1 shl 2
    const val QUEUE_PROMOTED = 1 shl 3
}

@Serializable
sealed interface TelemetryRecord {
    val v: Int
    val eventId: String
    val utcMs: Long
    val tzOffsetMin: Short
    val deviceId: String
    val platform: DevicePlatform
}

@Serializable
@SerialName("play")
data class WrappedPlaybackEvent(
    override val v: Int = 1,
    override val eventId: String,
    override val utcMs: Long,
    override val tzOffsetMin: Short,
    override val deviceId: String,
    override val platform: DevicePlatform,
    val videoId: String,
    val canonicalArtistIds: List<String> = emptyList(),
    val albumBrowseId: String? = null,
    val sessionId: String,
    val sessionSeq: Int,
    val outcome: PlayOutcome,
    val exitReason: ExitReason,
    val listenedMs: Long,
    val durationMs: Long,
    val qualifiedForCore: Boolean,
    val sourceSurface: SourceSurface = SourceSurface.UNKNOWN,
    val sourceEntityId: String? = null,
    val isAutoplay: Boolean = false,
    val isOffline: Boolean = false,
    val outputRoute: TelemetryOutputRoute = TelemetryOutputRoute.UNKNOWN,
    val seekForwardCount: Int = 0,
    val seekBackCount: Int = 0,
    val consecutiveLoopIndex: Int = 1,
    val lyricsActiveMs: Long = 0L,
    val lyricsLineSeekCount: Int = 0,
    val flags: Int = 0,
    val jamRoomId: String? = null,
    val jamPeerIds: List<String> = emptyList(),
    val jamRole: JamRole = JamRole.NONE,
) : TelemetryRecord

@Serializable
@SerialName("interact")
data class WrappedInteractionEvent(
    override val v: Int = 1,
    override val eventId: String,
    override val utcMs: Long,
    override val tzOffsetMin: Short,
    override val deviceId: String,
    override val platform: DevicePlatform,
    val videoId: String,
    val kind: InteractionKind,
    val sourceSurface: SourceSurface = SourceSurface.UNKNOWN,
    val relatedPlayEventId: String? = null,
) : TelemetryRecord

@Serializable
data class FrozenTrackSnapshot(
    val v: Int = 1,
    val videoId: String,
    val metaTier: Int = 1,
    val title: String,
    val canonicalArtistIds: List<String> = emptyList(),
    val artistNames: List<String> = emptyList(),
    val albumId: String? = null,
    val albumTitle: String? = null,
    val thumbUrl: String? = null,
    val durationSec: Int = 0,
    val releaseYear: Int? = null,
    val genres: List<String> = emptyList(),
    val moods: List<String> = emptyList(),
    val languageTag: String? = null,
    val contentType: ContentType = ContentType.MUSIC,
    val bpm: Float? = null,
    val loudnessDb: Float? = null,
    val energy: Float? = null,
    val valence: Float? = null,
    val popularityLogTier: Int? = null,
    val frozenAtUtcMs: Long,
)

@Serializable
data class FirstSeenState(
    val v: Int = 1,
    val tracks: Map<String, Long> = emptyMap(),
    val artists: Map<String, Long> = emptyMap(),
    val seededFromRoom: Boolean = false,
)

object TelemetryJson {
    val compact: Json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        encodeDefaults = false
        classDiscriminator = "type"
    }
}

object PlayOutcomeClassifier {
    const val SCRUB_PASS_MAX_MS = 1_500L
    const val BOUNCE_SKIP_MAX_MS = 15_000L

    fun classify(
        listenedMs: Long,
        durationMs: Long,
        qualifiedForCore: Boolean,
        exitReason: ExitReason,
    ): PlayOutcome {
        if (exitReason == ExitReason.ERROR) return PlayOutcome.ERROR_ABORT
        if (listenedMs < SCRUB_PASS_MAX_MS) return PlayOutcome.SCRUB_PASS
        if (!qualifiedForCore) {
            return if (listenedMs < BOUNCE_SKIP_MAX_MS) PlayOutcome.BOUNCE_SKIP else PlayOutcome.MID_SKIP
        }
        if (exitReason == ExitReason.ENDED) return PlayOutcome.COMPLETED
        if (durationMs > 0L) {
            val ratio = listenedMs.toDouble() / durationMs.toDouble()
            return when {
                ratio >= 0.95 -> PlayOutcome.COMPLETED
                ratio >= 0.60 -> PlayOutcome.OUTRO_SKIP
                else -> PlayOutcome.QUALIFIED_PARTIAL
            }
        }
        return PlayOutcome.QUALIFIED_PARTIAL
    }
}
