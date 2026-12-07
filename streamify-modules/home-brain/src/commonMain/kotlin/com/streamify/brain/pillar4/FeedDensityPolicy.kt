package com.streamify.brain.pillar4

import com.streamify.brain.affect.Pillar3AffectHooks
import com.streamify.brain.affect.RuminationTier
import com.streamify.brain.api.AcousticSpace
import com.streamify.brain.api.ContextReadContract
import com.streamify.brain.api.FeedChoiceBudget
import com.streamify.brain.api.FeedDensityTier
import com.streamify.brain.api.SduiSpeedDialBudget
import com.streamify.brain.config.Pillar4Config

/**
 * Resolves [FeedChoiceBudget] deterministically from Pillar 2 cognitive bandwidth,
 * Pillar 3 safety hooks, Pillar 1 acoustic space, and decision paralysis signals.
 */
object FeedDensityPolicy {
    fun resolveBudget(
        cognitiveBandwidth: Float,
        affectHooks: Pillar3AffectHooks,
        contextContract: ContextReadContract,
        browsingStalled: Boolean,
        explicitBrowsingOverride: Boolean = false,
        config: Pillar4Config = Pillar4Config(),
    ): FeedChoiceBudget {
        if (!config.enabled || !config.enableAdaptiveDensity) {
            return budgetForTier(FeedDensityTier.EXPLORATORY, showPrimaryZeroEffortPlay = false, showSteeringStrip = false)
        }

        val sharedWithoutBrowsing = !explicitBrowsingOverride &&
            (contextContract.activeSpace == AcousticSpace.SHARED_ROOM ||
                contextContract.activeSpace == AcousticSpace.VEHICLE)

        val tier = when {
            cognitiveBandwidth < 0.35f ||
                affectHooks.openingSafeHarborActive ||
                affectHooks.ruminationTier != RuminationTier.NONE ||
                browsingStalled ||
                sharedWithoutBrowsing -> FeedDensityTier.EXHALED
            cognitiveBandwidth >= 0.62f &&
                affectHooks.ruminationTier == RuminationTier.NONE &&
                !affectHooks.openingSafeHarborActive &&
                contextContract.activeSpace != AcousticSpace.SHARED_ROOM &&
                contextContract.activeSpace != AcousticSpace.VEHICLE -> FeedDensityTier.EXPLORATORY
            else -> FeedDensityTier.BALANCED
        }
        return budgetForTier(
            tier = tier,
            showPrimaryZeroEffortPlay = tier == FeedDensityTier.EXHALED,
            showSteeringStrip = true,
        )
    }

    fun budgetForTier(
        tier: FeedDensityTier,
        showPrimaryZeroEffortPlay: Boolean = tier == FeedDensityTier.EXHALED,
        showSteeringStrip: Boolean = true,
    ): FeedChoiceBudget = when (tier) {
        FeedDensityTier.EXHALED -> FeedChoiceBudget(
            tier = FeedDensityTier.EXHALED,
            maxTotalShelves = 2,
            quickPicksVisibleBudget = 8,
            speedDialVisibleBudget = 6,
            secondaryShelfMaxItems = 7,
            showPrimaryZeroEffortPlay = showPrimaryZeroEffortPlay,
            showSteeringStrip = showSteeringStrip,
            sduiSpeedDialPayload = SduiSpeedDialBudget(
                tier = FeedDensityTier.EXHALED,
                maxVisibleTiles = 6,
                columnsHint = 2,
            ),
        )
        FeedDensityTier.BALANCED -> FeedChoiceBudget(
            tier = FeedDensityTier.BALANCED,
            maxTotalShelves = 4,
            quickPicksVisibleBudget = 14,
            speedDialVisibleBudget = 12,
            secondaryShelfMaxItems = 10,
            showPrimaryZeroEffortPlay = showPrimaryZeroEffortPlay,
            showSteeringStrip = showSteeringStrip,
            sduiSpeedDialPayload = SduiSpeedDialBudget(
                tier = FeedDensityTier.BALANCED,
                maxVisibleTiles = 12,
                columnsHint = 3,
            ),
        )
        FeedDensityTier.EXPLORATORY -> FeedChoiceBudget(
            tier = FeedDensityTier.EXPLORATORY,
            maxTotalShelves = 6,
            quickPicksVisibleBudget = 24,
            speedDialVisibleBudget = 27,
            secondaryShelfMaxItems = 15,
            showPrimaryZeroEffortPlay = showPrimaryZeroEffortPlay,
            showSteeringStrip = showSteeringStrip,
            sduiSpeedDialPayload = SduiSpeedDialBudget(
                tier = FeedDensityTier.EXPLORATORY,
                maxVisibleTiles = 27,
                columnsHint = 3,
            ),
        )
    }
}
