package com.streamify.brain.api

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/**
 * Tolerant enum serializer that maps unrecognized wire strings to [fallback] instead of throwing
 * [kotlinx.serialization.SerializationException] on downgrade or schema skew.
 */
abstract class UnknownFallbackEnumSerializer<E : Enum<E>>(
    serialName: String,
    private val entries: List<E>,
    private val fallback: E,
) : KSerializer<E> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor(serialName, PrimitiveKind.STRING)

    override fun serialize(
        encoder: Encoder,
        value: E,
    ) {
        encoder.encodeString(value.name)
    }

    override fun deserialize(decoder: Decoder): E {
        val raw = decoder.decodeString()
        return entries.firstOrNull { it.name == raw } ?: fallback
    }
}

private object DeviceFormFactorSerializer : UnknownFallbackEnumSerializer<DeviceFormFactor>(
    "DeviceFormFactor",
    DeviceFormFactor.entries,
    DeviceFormFactor.UNKNOWN,
)

@Serializable(with = DeviceFormFactorSerializer::class)
enum class DeviceFormFactor {
    PHONE,
    TABLET,
    DESKTOP,
    TV,
    WEB_MOBILE,
    WEB_DESKTOP,
    UNKNOWN,
}

private object AcousticSpaceSerializer : UnknownFallbackEnumSerializer<AcousticSpace>(
    "AcousticSpace",
    AcousticSpace.entries,
    AcousticSpace.UNKNOWN,
)

@Serializable(with = AcousticSpaceSerializer::class)
enum class AcousticSpace {
    PRIVATE_BUBBLE,
    SEMI_PRIVATE,
    SHARED_ROOM,
    VEHICLE,
    UNKNOWN,
}

private object RouteTransitionKindSerializer : UnknownFallbackEnumSerializer<RouteTransitionKind>(
    "RouteTransitionKind",
    RouteTransitionKind.entries,
    RouteTransitionKind.UNKNOWN,
)

@Serializable(with = RouteTransitionKindSerializer::class)
enum class RouteTransitionKind {
    NONE,
    PRIVATE_TO_SHARED,
    SHARED_TO_PRIVATE,
    WITHIN_SHARED,
    WITHIN_PRIVATE,
    UNKNOWN,
}

private object ScriptFamilySerializer : UnknownFallbackEnumSerializer<ScriptFamily>(
    "ScriptFamily",
    ScriptFamily.entries,
    ScriptFamily.UNKNOWN,
)

@Serializable(with = ScriptFamilySerializer::class)
enum class ScriptFamily {
    LATIN,
    DEVANAGARI,
    TAMIL,
    TELUGU,
    KANNADA,
    MALAYALAM,
    BENGALI,
    GURMUKHI,
    GUJARATI,
    ARABIC_PERSIAN,
    HANGUL,
    KANA_KANJI,
    HAN,
    CYRILLIC,
    THAI,
    GREEK,
    MIXED,
    UNKNOWN,
}

private object LyricsAvailabilityStatusSerializer : UnknownFallbackEnumSerializer<LyricsAvailabilityStatus>(
    "LyricsAvailabilityStatus",
    LyricsAvailabilityStatus.entries,
    LyricsAvailabilityStatus.UNKNOWN,
)

@Serializable(with = LyricsAvailabilityStatusSerializer::class)
enum class LyricsAvailabilityStatus {
    SYNCED_PRESENT,
    UNSYNCED_PRESENT,
    INSTRUMENTAL_TAGGED,
    NO_LYRICS_FOUND,
    UNKNOWN,
}

private object BoundaryReasonSerializer : UnknownFallbackEnumSerializer<BoundaryReason>(
    "BoundaryReason",
    BoundaryReason.entries,
    BoundaryReason.IDLE_TIMEOUT,
)

@Serializable(with = BoundaryReasonSerializer::class)
enum class BoundaryReason {
    APP_BACKGROUND,
    IDLE_TIMEOUT,
    ROUTE_DISCONNECT,
    SLEEP_TIMER_FIRED,
}

private object LinguisticDomainSerializer : UnknownFallbackEnumSerializer<LinguisticDomain>(
    "LinguisticDomain",
    LinguisticDomain.entries,
    LinguisticDomain.UNKNOWN,
)

@Serializable(with = LinguisticDomainSerializer::class)
enum class LinguisticDomain {
    INSTRUMENTAL,
    EN,
    HI,
    TA,
    TE,
    KN,
    ML,
    BN,
    PA,
    GU,
    MR,
    UR,
    ES,
    FR,
    DE,
    PT,
    IT,
    RU,
    AR,
    JA,
    KO,
    ZH,
    TH,
    TR,
    OTHER_LATIN,
    OTHER_NON_LATIN,
    UNKNOWN,
}

private object VocalModeSerializer : UnknownFallbackEnumSerializer<VocalMode>(
    "VocalMode",
    VocalMode.entries,
    VocalMode.UNKNOWN,
)

@Serializable(with = VocalModeSerializer::class)
enum class VocalMode {
    INSTRUMENTAL,
    SPARSE_VOCAL,
    FULL_VOCAL,
    UNKNOWN,
}

/**
 * Compact immutable metadata fact stamped by `composeApp/` from local catalog and cached LRC
 * metadata. Zero raw lyric text is persisted.
 */
@Serializable
data class TrackSurfaceFacts(
    val titleNormalized: String? = null,
    val artistNormalized: String? = null,
    val albumNormalized: String? = null,
    val catalogLanguageIso: String? = null,
    val lyricsStatus: LyricsAvailabilityStatus = LyricsAvailabilityStatus.UNKNOWN,
    val lyricsDominantScript: ScriptFamily = ScriptFamily.UNKNOWN,
    val firstLyricCueMs: Int? = null,
    val lyricLineDensityPerMin: Float? = null,
    val playlistTitleHint: String? = null,
)

/**
 * Raw, uninterpreted lyrics panel interaction telemetry for a single play instance.
 */
@Serializable
data class LyricsInteractionFact(
    val openCount: Int = 0,
    val totalDwellMs: Long = 0L,
    val maxSingleDwellMs: Long = 0L,
    val firstOpenAtFraction: Float? = null,
    val closedBeforeTrackEnd: Boolean = false,
    val seekBackWhileOpenCount: Int = 0,
    val pauseWhileOpenCount: Int = 0,
    val scrollGestureCount: Int = 0,
)

/**
 * Raw route and interaction context captured strictly via monotonic-clock deltas.
 */
@Serializable
data class PlaybackContextFact(
    val formFactor: DeviceFormFactor = DeviceFormFactor.UNKNOWN,
    val acousticSpaceAtStart: AcousticSpace = AcousticSpace.UNKNOWN,
    val acousticSpaceAtEnd: AcousticSpace = AcousticSpace.UNKNOWN,
    val routeTransitionKind: RouteTransitionKind = RouteTransitionKind.NONE,
    val msSinceLastRouteChange: Long? = null,
    val msSinceLastUserUiTouch: Long? = null,
    val sleepTimerActive: Boolean = false,
    val screenInteractiveAtEnd: Boolean? = null,
    val dayOfWeekIso: Int? = null,
)

@Serializable
data class TrackLinguisticDescriptor(
    val domain: LinguisticDomain = LinguisticDomain.UNKNOWN,
    val domainConfidence: Float = 0.0f,
    val vocalMode: VocalMode = VocalMode.UNKNOWN,
    val instrumentalProbability: Float = 0.23f,
    val estimatedVerbalLoad: Float = 0.50f,
)

@Serializable
data class DomainComprehensionState(
    val comprehensionScore: Float = 0.15f,
    val focusCompletionRate: Float = 0.50f,
    val eveningHeritageShare: Float = 0.0f,
    val observedPlays: Int = 0,
)

@Serializable
data class UserLinguisticProfile(
    val domains: Map<LinguisticDomain, DomainComprehensionState> = emptyMap(),
) {
    fun comprehensionOf(domain: LinguisticDomain): Float {
        if (domain == LinguisticDomain.INSTRUMENTAL) return 0.0f
        if (domain == LinguisticDomain.UNKNOWN) return 0.35f
        return domains[domain]?.comprehensionScore ?: 0.15f
    }

    fun eveningHeritageShareOf(domain: LinguisticDomain): Float =
        domains[domain]?.eveningHeritageShare ?: 0.0f
}

enum class SkipSemanticClass {
    SOCIAL_MISMATCH,
    VOCAL_ENTRY_SHIELD,
    OUTRO_IMPATIENCE,
    WRONG_MOMENT_FAVORITE,
    GENUINE_AVERSION,
    OFFLINE_INTERRUPTION,
}

enum class LyricsSemanticClass {
    NONE,
    BOREDOM_GLANCE,
    LANGUAGE_LEARNING,
    SATIATION_DECAY,
    DEEP_RESONANCE,
}

private object UtilityScopeSerializer : UnknownFallbackEnumSerializer<UtilityScope>(
    "UtilityScope",
    UtilityScope.entries,
    UtilityScope.NONE,
)

@Serializable(with = UtilityScopeSerializer::class)
enum class UtilityScope {
    NONE,
    SLEEP,
    FOCUS_WALLPAPER,
    WORKOUT,
    HOUSEHOLD_SHARED,
    SOCIAL_BLEND,
}

enum class QuarantineTier {
    NONE,
    SOFT_ATTENUATE,
    HARD_QUARANTINE,
}

data class InterpretedSignal(
    val envelopeSeq: Long,
    val rawSignal: Signal,
    val acousticSpace: AcousticSpace,
    val skipClass: SkipSemanticClass?,
    val lyricsClass: LyricsSemanticClass,
    val utilityScope: UtilityScope,
    val quarantineTier: QuarantineTier,
    val trackLinguistic: TrackLinguisticDescriptor,
    val withinPersonSkipZ: Float?,
    val effectivePrivateTasteWeight: Float,
    val effectiveScopedWeight: Float,
    val eudaimonicImmunityApplied: Boolean,
    val diagnosticsCode: String,
    val boredomHint: Boolean = false,
    val satiationExpansionHint: Boolean = false,
)

data class ContextReadContract(
    val activeSpace: AcousticSpace = AcousticSpace.PRIVATE_BUBBLE,
    val activeUtilityScope: UtilityScope = UtilityScope.NONE,
    val blockPrivateOnlyTracks: Boolean = false,
    val blockedTrackIdsForSpace: Set<String> = emptySet(),
    val privateOnlyTrackIds: Set<String> = emptySet(),
    val preferredVocalShield: Boolean = false,
    val shieldedLinguisticDomains: Set<LinguisticDomain> = emptySet(),
    val activeLinguisticCoherence: LinguisticDomain? = null,
)
