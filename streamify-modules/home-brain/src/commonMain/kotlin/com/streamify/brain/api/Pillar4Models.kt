package com.streamify.brain.api

import kotlinx.serialization.Serializable

private object FeedDensityTierSerializer : UnknownFallbackEnumSerializer<FeedDensityTier>(
    "FeedDensityTier",
    FeedDensityTier.entries,
    FeedDensityTier.BALANCED,
)

@Serializable(with = FeedDensityTierSerializer::class)
enum class FeedDensityTier {
    EXHALED,
    BALANCED,
    EXPLORATORY,
}

@Serializable
data class SduiSpeedDialBudget(
    val slotKey: String = "home_speed_dial",
    val tier: FeedDensityTier = FeedDensityTier.BALANCED,
    val maxVisibleTiles: Int = 12,
    val columnsHint: Int = 3,
)

@Serializable
data class FeedChoiceBudget(
    val tier: FeedDensityTier = FeedDensityTier.BALANCED,
    val maxTotalShelves: Int = 4,
    val quickPicksVisibleBudget: Int = 14,
    val speedDialVisibleBudget: Int = 12,
    val secondaryShelfMaxItems: Int = 10,
    val showPrimaryZeroEffortPlay: Boolean = false,
    val showSteeringStrip: Boolean = true,
    val sduiSpeedDialPayload: SduiSpeedDialBudget = SduiSpeedDialBudget(),
)

sealed interface RefreshApplyPolicy {
    data object STAGE_IF_VIEWPORT_ACTIVE : RefreshApplyPolicy
    data object IMMEDIATE_SURGICAL_TAIL : RefreshApplyPolicy
    data object IMMEDIATE_PRE_INTERACTION : RefreshApplyPolicy
}

private object ShelfFramingKeySerializer : UnknownFallbackEnumSerializer<ShelfFramingKey>(
    "ShelfFramingKey",
    ShelfFramingKey.entries,
    ShelfFramingKey.EASY_FAMILIAR_START,
)

@Serializable(with = ShelfFramingKeySerializer::class)
enum class ShelfFramingKey {
    UNWIND_FAMILIAR,
    STEADY_NO_LYRICS,
    FOCUS_RHYTHM_NO_VOCALS,
    EASY_FAMILIAR_START,
    QUIET_EVENING_COMFORT,
    ROOM_DJ_READY,
    DRIVE_SAFE_CONTINUITY,
    EVENING_HERITAGE_HOME,
    REVISIT_FAVORITES,
    EXPLORE_BEYOND_USUAL,
    SLOW_BURN_REVISIT,
    DEEP_CUTS_CRAFT,
    REANCHORED_FOR_NOW,
}

@Serializable
enum class FamiliarityNudge {
    NEUTRAL,
    MORE_FAMILIAR,
    MORE_DISCOVERY,
}

@Serializable
enum class ArousalNudge {
    NEUTRAL,
    CALMER,
    MORE_ENERGIZING,
}

@Serializable
enum class VocalNudge {
    NEUTRAL,
    LYRIC_FREE_ONLY,
    VOCALS_WELCOME,
}

@Serializable
data class SessionSteeringState(
    val familiarity: FamiliarityNudge = FamiliarityNudge.NEUTRAL,
    val arousal: ArousalNudge = ArousalNudge.NEUTRAL,
    val vocal: VocalNudge = VocalNudge.NEUTRAL,
    val roomDjModeActive: Boolean = false,
    val updatedAtEpochMs: Long = 0L,
) {
    val isDefault: Boolean
        get() = familiarity == FamiliarityNudge.NEUTRAL &&
            arousal == ArousalNudge.NEUTRAL &&
            vocal == VocalNudge.NEUTRAL &&
            !roomDjModeActive
}

@Serializable
enum class DeferScope {
    CURRENT_SESSION,
    TODAY,
    THIS_SPACE_TODAY,
}

@Serializable
enum class RepairTriggerKind {
    RAPID_SKIP_CLUSTER,
    SOCIAL_SPACE_COLLISION,
    VOCAL_FOCUS_INTRUSION,
    MEMORY_AMBUSH_ESCAPE,
    USER_DEFERRED_TRACK,
}

@Serializable
data class FamiliarReAnchorLock(
    val active: Boolean = false,
    val remainingAnchorTracks: Int = 0,
    val triggerKind: RepairTriggerKind = RepairTriggerKind.RAPID_SKIP_CLUSTER,
    val mutedTrackIds: Set<String> = emptySet(),
    val enforcedVocalShield: Boolean = false,
    val enforcedSharedSafe: Boolean = false,
    val expiresAtEpochMs: Long = 0L,
)

@Serializable
data class TrustRepairDirective(
    val repairId: Long,
    val triggerKind: RepairTriggerKind,
    val reAnchorTracks: List<RankedTrackItem>,
    val suggestedQuickNudge: ArousalNudge? = null,
    val suggestVocalShield: Boolean = false,
    val suggestMemoryMuteOption: Boolean = false,
    val timestampMs: Long,
)
