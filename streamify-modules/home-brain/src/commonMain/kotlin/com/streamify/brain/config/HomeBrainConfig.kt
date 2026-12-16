package com.streamify.brain.config

import com.streamify.brain.api.OriginTag
import com.streamify.brain.api.SlotPool
import kotlinx.serialization.Serializable

@Serializable
data class DecayPolicy(
    val playHalfLifeDays: Double = 14.0,
    val earlySkipHalfLifeDays: Double = 4.0,
    val favoriteHalfLifeDays: Double = 90.0,
    val anchorPriorMass: Double = 45.0,
    val circadianBoostMax: Double = 0.18,
    val sessionWindowMinutes: Int = 45,
)

@Serializable
data class WeightPolicy(
    val fullPlayThresholdRatio: Double = 0.75,
    val fullPlayWeight: Double = 1.0,
    val repeatPlayWeight: Double = 1.4,
    val repeatWindowHours: Double = 24.0,
    val partialPlayMinRatio: Double = 0.30,
    val partialPlayWeight: Double = 0.25,
    val earlySkipMaxRatio: Double = 0.20,
    val earlySkipMaxPlayedMs: Long = 25_000L,
    val earlySkipPenalty: Double = -0.70,
    val hardSkipMaxPlayedMs: Long = 4_000L,
    val hardSkipPenalty: Double = -0.95,
    val introSkipMaxPlayedMs: Long = 18_000L,
    val introSkipPenalty: Double = -0.60,
    val satisfiedOutroMinRatio: Double = 0.60,
    val satisfiedOutroWeight: Double = 0.45,
    val outroSkipMinRatio: Double = 0.85,
    val outroSkipWeight: Double = 0.85,
    val deliberateInitiationMultiplier: Double = 1.25,
    val searchInitiationMultiplier: Double = 1.50,
    val autoplayInitiationMultiplier: Double = 0.35,
    val seekBackBonusPerSeek: Double = 0.65,
    val maxSeekBackBonus: Double = 1.95,
    val queuePromotedWeight: Double = 1.15,
    val queueEvictedPenalty: Double = -0.85,
    val engagedLyricsWeight: Double = 0.65,
    val replacedFromPausePenalty: Double = -0.45,
    val likedWeight: Double = 2.2,
    val unlikedPenalty: Double = -0.4,
    val playlistAddedWeight: Double = 2.2,
    val playlistRemovedPenalty: Double = -2.2,
    val impressionDwellMinMs: Long = 600L,
    val impressionDwellWeight: Double = 0.15,
    val searchIntentWeight: Double = 0.65,
    val anchorArtistWeight: Double = 1.6,
    val anchorGenreWeight: Double = 1.2,
    val minPlaybackWeight: Double = 0.05,
)

@Serializable
data class GraphPolicy(
    val artistChannelAlpha: Double = 0.72,
    val genreChannelAlpha: Double = 0.28,
    val coPlayEdgeWeight: Double = 0.35,
    val maxCoPlayEdgeWeight: Double = 3.0,
    val relatedArtistEdgeWeight: Double = 0.48,
    val degreeNormalizationPower: Double = 0.5,
    val coPlayWindowMinutes: Int = 20,
    val maxCoPlayNeighborsPerTrack: Int = 12,
    val maxNodesRetained: Int = 5_000,
)

@Serializable
data class FatiguePolicy(
    val recentPlayCooldownHours: Double = 6.0,
    val recentPlayCooldownFloor: Double = 0.05,
    val recentArtistCooldownMinutes: Double = 90.0,
    val recentArtistCooldownFactor: Double = 0.45,
    val overplayWindowHours: Double = 72.0,
    val overplaySoftThreshold: Int = 4,
    val overplayDecayPerExtraPlay: Double = 0.55,
    val impressionWindowHours: Double = 48.0,
    val impressionDecayFactor: Double = 0.76,
    val maxIgnoredImpressionsBeforeMute: Int = 4,
    val ignoredImpressionMuteHours: Double = 72.0,
    val explicitDismissDays: Int = 30,
    val obsessionGraceWindowHours: Double = 72.0,
    val obsessionMinDeliberatePlays: Int = 2,
    val restedMinDaysSincePlay: Int = 30,
    val restedMaxDaysSincePlay: Int = 180,
    val restedRevivalBoost: Double = 0.75,
    val restedMinLifetimeAffinity: Double = 1.5,
    val shelfSkipDecayDays: Double = 10.0,
    val smoothCurvesEnabled: Boolean = false,
    val overplayMu: Double = 1.1,
    val overplaySigma: Double = 0.85,
    val impressionFloor: Double = 0.15,
    val impressionGraceCount: Double = 1.0,
    val impressionLambda: Double = 0.28,
)

@Serializable
data class RankingWeights(
    val affinity: Double = 1.35,
    val recency: Double = 0.65,
    val analyticsTop: Double = 0.85,
    val favoriteBoost: Double = 0.90,
    val playlistBoost: Double = 0.75,
    val anchorMatch: Double = 1.15,
    val relatedArtistBridge: Double = 0.95,
    val trackRadioBridge: Double = 0.90,
    val circadianLift: Double = 1.0,
    val acousticFit: Double = 0.45,
    val audioQualityFit: Double = 0.30,
    val regionalFreshness: Double = 0.70,
    val ytmLoggedInBoost: Double = 2.4,
    val ytmLoggedOutFallbackBoost: Double = 0.20,
    val crossPoolResonance: Double = 0.45,
    val dailySeededJitter: Double = 0.08,
    /**
     * Lift for unplayed tracks from high-affinity artists. Counterbalances the familiar-bonus
     * stack so fresh album cuts from favorite artists rotate into Quick Picks naturally.
     */
    val freshArtistDiscovery: Double = 0.85,
    /**
     * Soft cap on the summed FAMILIAR evidence bonuses (analyticsTop + favoriteBoost +
     * playlistBoost) after which their stack saturates sub-linearly instead of dwarfing fresh
     * candidates. 0 disables saturation.
     */
    val familiarStackCap: Double = 1.6,
    val moodFit: Double = 0.65,
    val affinityTrackShare: Double = 0.55,
    val affinityArtistShare: Double = 0.70,
    val affinityGenreShare: Double = 0.25,
    val affinitySaturationScale: Double = 3.0,
    val acousticBpmSigma: Double = 24.0,
    val acousticLoudnessSigma: Double = 5.0,
    val albumAffinity: Double = 0.35,
    val studioVersionFit: Double = 0.12,
    val restedRevival: Double = 0.75,
    val sessionStateBoost: Double = 0.85,
    val transitionShockPenaltyWeight: Double = 0.90,
    val predictiveFluencyFitWeight: Double = 0.65,
    val slowBurnReintroBoostWeight: Double = 0.70,
    val crossClusterBridgeBonusWeight: Double = 0.60,
)

@Serializable
data class SimilarityPolicy(
    val sameArtistSimilarity: Double = 0.85,
    val sameAlbumBaseSimilarity: Double = 0.55,
    val genreJaccardWeight: Double = 0.45,
)

@Serializable
data class SlotRule(
    val pool: SlotPool,
    val ratio: Double,
    val backfillOrder: List<SlotPool> = emptyList(),
)

@Serializable
data class ShelfSpec(
    val id: String,
    val title: String,
    val targetCount: Int,
    val maxPerArtist: Int = 1,
    val maxConsecutiveSameGenre: Int = 2,
    val sameAlbumPenalty: Double = 0.25,
    val mmrLambda: Double = 0.72,
    val slotRules: List<SlotRule> = emptyList(),
    val allowedOrigins: Set<OriginTag> = OriginTag.entries.toSet(),
) {
    fun validated(defaults: ShelfSpec): ShelfSpec = copy(
        targetCount = targetCount.coerceIn(1, 100),
        maxPerArtist = maxPerArtist.coerceIn(1, 20),
        maxConsecutiveSameGenre = maxConsecutiveSameGenre.coerceIn(1, 20),
        sameAlbumPenalty = sameAlbumPenalty.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0)
            ?: defaults.sameAlbumPenalty,
        mmrLambda = mmrLambda.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0) ?: defaults.mmrLambda,
        slotRules = if (slotRules.isEmpty() && defaults.slotRules.isNotEmpty()) {
            defaults.slotRules
        } else {
            slotRules.map { rule ->
                rule.copy(ratio = rule.ratio.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0) ?: 0.0)
            }
        },
    )
}

@Serializable
enum class SpeedDialPlacement {
    BEFORE_QUICK_PICKS,
    AFTER_QUICK_PICKS,
}

/** Normalized (alphanumeric-only, lowercase) YouTube Music titles for the Speed Dial shelf. */
val DEFAULT_SPEED_DIAL_ALIASES: Set<String> = setOf("speed dial", "speeddial")

/**
 * Speed Dial configuration. Unlike [ShelfSpec] this shelf mixes containers and tracks, so it
 * carries its own ranking knobs instead of slot-pool rules.
 */
@Serializable
data class SpeedDialSpec(
    val enabled: Boolean = true,
    val id: String = "home_speed_dial",
    val title: String = "Speed dial",
    val minItemsToDisplay: Int = 3,
    val maxItems: Int = 27,
    val recencyHalfLifeHours: Double = 48.0,
    val maxKindShare: Float = 0.45f,
    val maxArtistShare: Float = 0.20f,
    val placement: SpeedDialPlacement = SpeedDialPlacement.AFTER_QUICK_PICKS,
    val ytmTitleSuppressionAliases: Set<String> = DEFAULT_SPEED_DIAL_ALIASES,
)

@Serializable
data class ProviderTimeouts(
    val localBudgetMs: Long = 1_000L,
    val artistTopTracksMs: Long = 2_500L,
    val relatedArtistsMs: Long = 2_500L,
    val trackRadioMs: Long = 2_500L,
    val genreMixesMs: Long = 2_500L,
    val regionalChartsMs: Long = 3_000L,
    val ytmHomeMs: Long = 3_500L,
    val newReleaseMs: Long = 2_500L,
    val mixTracksMs: Long = 2_500L,
)

@Serializable
data class PolicyAdaptationConfig(
    val adaptationStrength: Double = 0.50,
    val sessionModeModulationEnabled: Boolean = true,
    val coldStartMinSessions: Int = 15,
    val metaHalfLifeDays: Double = 35.0,
    val maxSessionObservationDelta: Double = 5.0,
    val fastAffinityHalfLifeDays: Double = 4.0,
    val slowAffinityHalfLifeDays: Double = 45.0,
    val priorStrength: Double = 20.0,
    val familiarMinRatio: Double = 0.15,
    val familiarMaxRatio: Double = 0.55,
    val discoveryMinRatio: Double = 0.25,
    val discoveryMaxRatio: Double = 0.70,
    val freshnessMinRatio: Double = 0.08,
    val freshnessMaxRatio: Double = 0.30,
    val rankingMultiplierMin: Double = 0.40,
    val rankingMultiplierMax: Double = 1.80,
    val regretDropThreshold: Double = 0.20,
    val empiricalBayesEnabled: Boolean = false,
    val ebArtistKappa: Double = 3.0,
    val ebGenreKappa: Double = 5.0,
    val ebTrackKappa: Double = 2.0,
    val banditExplorationEnabled: Boolean = false,
    val forceStaticPolicyV1: Boolean = false,
)

/**
 * Knobs for the affect layer. Every behavioural effect is gated by [psychologyWeight] (shadow
 * default `0.0`) and [moodAwareRankingEnabled], so the layer can be evaluated without changing
 * a single ranking until the counterfactual gate passes.
 */
@Serializable
data class AffectConfig(
    val enabled: Boolean = true,
    val moodAwareRankingEnabled: Boolean = true,
    val psychologyWeight: Double = 0.15,
    val maxPsychologyWeight: Double = 0.45,
    val antiRuminationMaxLowValenceShare: Double = 0.65,
    val lowValenceThreshold: Double = 0.35,
    val nostalgiaMinDays: Int = 60,
    val nostalgiaMaxPerShelf: Int = 2,
    val entityCap: Int = 15_000,
    val routeStableWindowSec: Int = 15,
    val maxVolumeDeltaLiking: Double = 0.08,
    val minAffectiveConfidence: Double = 0.6,
    val goalPriorAlpha: Double = 2.0,
    val minPosteriorProb: Double = 0.05,
    val diversityReserve: Double = 0.15,
    val sessionIdleGapMinutes: Int = 25,
    val cravingDampening: Double = 0.35,
    val hookBonusCap: Double = 0.25,
    val persistEveryNSignals: Int = 8,
    val maxSessionHistory: Int = 7,
    val enableSafetyGuardrails: Boolean = true,
    val enableRuminationSafetyCeiling: Boolean = true,
    val enablePillar3AffectHooks: Boolean = true,
)

@Serializable
data class Pillar1Config(
    val enabled: Boolean = true,
    val shadowDiagnostics: Boolean = true,
    val enablePersonalBaselines: Boolean = true,
    val enableSignalDisambiguation: Boolean = true,
    val enableUtilityQuarantine: Boolean = true,
    val enableAcousticSpaceIsolation: Boolean = true,
    val enableLinguisticDomainModel: Boolean = true,
)

@Serializable
data class Pillar2Config(
    val enabled: Boolean = true,
    val enableTraitModulation: Boolean = true,
    val enableSevenModes: Boolean = true,
    val enableSlowBurnPatience: Boolean = true,
    val enableAcousticContinuity: Boolean = true,
    val enableEarwormBurnoutSplit: Boolean = true,
    val enableAntiFilterBubble: Boolean = true,
    val maxLedgerTracks: Int = 600,
    val maxRepeatGapTracks: Int = 80,
)

@Serializable
data class Pillar4Config(
    val enabled: Boolean = true,
    val enableAdaptiveDensity: Boolean = true,
    val enableSessionSteering: Boolean = true,
    val enableTrustRepair: Boolean = true,
    val enableNonCreepyFraming: Boolean = true,
)

@Serializable
data class SpatialShelfPolicy(
    val enabled: Boolean = true,
    val activeNowVetoMinutes: Int = 20,
    val dormantGemMinDays: Int = 21,
    val quickPicksTrackVetoHours: Int = 24,
    val quickPicksArtistVetoHours: Int = 2,
    val quickPicksMaxIgnoredImpressionsToday: Int = 2,
    val jumpBackInMinMinutes: Int = 20,
    val jumpBackInMaxHours: Int = 72,
    val microVibeMaxShelves: Int = 2,
    val microVibeItemsPerShelf: Int = 10,
    val speedDialDormantGemSlots: Int = 2,
)

@Serializable
data class HomeBrainConfig(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val decay: DecayPolicy = DecayPolicy(),
    val weights: WeightPolicy = WeightPolicy(),
    val graph: GraphPolicy = GraphPolicy(),
    val fatigue: FatiguePolicy = FatiguePolicy(),
    val ranking: RankingWeights = RankingWeights(),
    val similarity: SimilarityPolicy = SimilarityPolicy(),
    val timeouts: ProviderTimeouts = ProviderTimeouts(),
    val adaptation: PolicyAdaptationConfig = PolicyAdaptationConfig(),
    val affect: AffectConfig = AffectConfig(),
    val remoteCandidateCacheTtlMs: Long = 12L * 60L * 60L * 1000L,
    val minCalibrationArtists: Int = 5,
    val minCalibrationGenres: Int = 5,
    val quickPicksShelf: ShelfSpec = ShelfSpec(
        id = "quick_picks",
        title = "Quick picks",
        targetCount = 24,
        maxPerArtist = 1,
        maxConsecutiveSameGenre = 2,
        sameAlbumPenalty = 0.22,
        mmrLambda = 0.72,
        slotRules = listOf(
            SlotRule(
                pool = SlotPool.DISCOVERY,
                ratio = 0.55,
                backfillOrder = listOf(SlotPool.FRESHNESS),
            ),
            SlotRule(
                pool = SlotPool.FAMILIAR,
                ratio = 0.30,
                backfillOrder = listOf(SlotPool.DISCOVERY, SlotPool.FRESHNESS),
            ),
            SlotRule(
                pool = SlotPool.FRESHNESS,
                ratio = 0.15,
                backfillOrder = listOf(SlotPool.DISCOVERY),
            ),
        ),
    ),
    val artistCarouselShelf: ShelfSpec = ShelfSpec(
        id = "top_and_related_artists",
        title = "Top & related artists",
        targetCount = 14,
        maxPerArtist = 1,
        mmrLambda = 0.78,
    ),
    val newReleasesShelf: ShelfSpec = ShelfSpec(
        id = "new_releases_for_you",
        title = "New releases for you",
        targetCount = 12,
        maxPerArtist = 1,
        maxConsecutiveSameGenre = 2,
        mmrLambda = 0.75,
        allowedOrigins = setOf(OriginTag.NEW_RELEASE),
    ),
    val mixGridShelf: ShelfSpec = ShelfSpec(
        id = "genre_mixes",
        title = "Genre & mood mixes",
        targetCount = 12,
        maxPerArtist = 2,
        mmrLambda = 0.75,
    ),
    val chartShelf: ShelfSpec = ShelfSpec(
        id = "regional_charts",
        title = "Regional charts",
        targetCount = 16,
        maxPerArtist = 2,
        mmrLambda = 0.80,
    ),
    val playlistShelf: ShelfSpec = ShelfSpec(
        id = "personal_playlists",
        title = "From your playlists",
        targetCount = 10,
        maxPerArtist = 2,
        mmrLambda = 0.82,
    ),
    val speedDialShelf: SpeedDialSpec = SpeedDialSpec(),
    val spatialShelves: SpatialShelfPolicy = SpatialShelfPolicy(),
    val pillar1: Pillar1Config = Pillar1Config(),
    val pillar2: Pillar2Config = Pillar2Config(),
    val pillar4: Pillar4Config = Pillar4Config(),
) {
    fun validated(): HomeBrainConfig {
        val defaults = HomeBrainConfig()
        return copy(
            decay = decay.copy(
                playHalfLifeDays = decay.playHalfLifeDays.takeIf { it.isFinite() && it > 0.0 }
                    ?: defaults.decay.playHalfLifeDays,
                earlySkipHalfLifeDays = decay.earlySkipHalfLifeDays.takeIf { it.isFinite() && it > 0.0 }
                    ?: defaults.decay.earlySkipHalfLifeDays,
                favoriteHalfLifeDays = decay.favoriteHalfLifeDays.takeIf { it.isFinite() && it > 0.0 }
                    ?: defaults.decay.favoriteHalfLifeDays,
                anchorPriorMass = decay.anchorPriorMass.takeIf { it.isFinite() }?.coerceAtLeast(1.0)
                    ?: defaults.decay.anchorPriorMass,
            ),
            fatigue = fatigue.copy(
                recentPlayCooldownHours = fatigue.recentPlayCooldownHours.takeIf { it.isFinite() }
                    ?.coerceAtLeast(0.0) ?: defaults.fatigue.recentPlayCooldownHours,
                recentPlayCooldownFloor = fatigue.recentPlayCooldownFloor.takeIf { it.isFinite() }
                    ?.coerceIn(0.0, 1.0) ?: defaults.fatigue.recentPlayCooldownFloor,
                recentArtistCooldownMinutes = fatigue.recentArtistCooldownMinutes.takeIf { it.isFinite() }
                    ?.coerceAtLeast(0.0) ?: defaults.fatigue.recentArtistCooldownMinutes,
                recentArtistCooldownFactor = fatigue.recentArtistCooldownFactor.takeIf { it.isFinite() }
                    ?.coerceIn(0.0, 1.0) ?: defaults.fatigue.recentArtistCooldownFactor,
                overplaySoftThreshold = fatigue.overplaySoftThreshold.coerceAtLeast(1),
                maxIgnoredImpressionsBeforeMute = fatigue.maxIgnoredImpressionsBeforeMute.coerceAtLeast(1),
                explicitDismissDays = fatigue.explicitDismissDays.coerceAtLeast(1),
            ),
            ranking = ranking.copy(
                familiarStackCap = ranking.familiarStackCap.takeIf { it.isFinite() }?.coerceAtLeast(0.0)
                    ?: defaults.ranking.familiarStackCap,
            ),
            timeouts = timeouts.copy(
                localBudgetMs = timeouts.localBudgetMs.coerceAtLeast(100L),
                artistTopTracksMs = timeouts.artistTopTracksMs.coerceAtLeast(100L),
                relatedArtistsMs = timeouts.relatedArtistsMs.coerceAtLeast(100L),
                trackRadioMs = timeouts.trackRadioMs.coerceAtLeast(100L),
                genreMixesMs = timeouts.genreMixesMs.coerceAtLeast(100L),
                regionalChartsMs = timeouts.regionalChartsMs.coerceAtLeast(100L),
                ytmHomeMs = timeouts.ytmHomeMs.coerceAtLeast(100L),
                newReleaseMs = timeouts.newReleaseMs.coerceAtLeast(100L),
                mixTracksMs = timeouts.mixTracksMs.coerceAtLeast(100L),
            ),
            adaptation = adaptation.copy(
                adaptationStrength = adaptation.adaptationStrength.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0)
                    ?: defaults.adaptation.adaptationStrength,
                coldStartMinSessions = adaptation.coldStartMinSessions.coerceIn(1, 200),
                metaHalfLifeDays = adaptation.metaHalfLifeDays.takeIf { it.isFinite() && it >= 7.0 }
                    ?: defaults.adaptation.metaHalfLifeDays,
                maxSessionObservationDelta = adaptation.maxSessionObservationDelta
                    .takeIf { it.isFinite() && it >= 1.0 } ?: defaults.adaptation.maxSessionObservationDelta,
                fastAffinityHalfLifeDays = adaptation.fastAffinityHalfLifeDays
                    .takeIf { it.isFinite() && it > 0.0 } ?: defaults.adaptation.fastAffinityHalfLifeDays,
                slowAffinityHalfLifeDays = adaptation.slowAffinityHalfLifeDays
                    .takeIf { it.isFinite() && it > 0.0 } ?: defaults.adaptation.slowAffinityHalfLifeDays,
                priorStrength = adaptation.priorStrength.takeIf { it.isFinite() && it >= 1.0 }
                    ?: defaults.adaptation.priorStrength,
                rankingMultiplierMin = adaptation.rankingMultiplierMin.takeIf { it.isFinite() }?.coerceIn(0.1, 1.0)
                    ?: defaults.adaptation.rankingMultiplierMin,
                rankingMultiplierMax = adaptation.rankingMultiplierMax.takeIf { it.isFinite() }?.coerceIn(1.0, 4.0)
                    ?: defaults.adaptation.rankingMultiplierMax,
            ),
            affect = affect.copy(
                maxPsychologyWeight = affect.maxPsychologyWeight.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0)
                    ?: defaults.affect.maxPsychologyWeight,
                psychologyWeight = affect.psychologyWeight.takeIf { it.isFinite() }
                    ?.coerceIn(0.0, affect.maxPsychologyWeight.coerceIn(0.0, 1.0))
                    ?: defaults.affect.psychologyWeight,
                antiRuminationMaxLowValenceShare = affect.antiRuminationMaxLowValenceShare
                    .takeIf { it.isFinite() }?.coerceIn(0.0, 1.0) ?: defaults.affect.antiRuminationMaxLowValenceShare,
                lowValenceThreshold = affect.lowValenceThreshold.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0)
                    ?: defaults.affect.lowValenceThreshold,
                nostalgiaMinDays = affect.nostalgiaMinDays.coerceIn(1, 3_650),
                nostalgiaMaxPerShelf = affect.nostalgiaMaxPerShelf.coerceIn(0, 20),
                entityCap = affect.entityCap.coerceIn(100, 100_000),
                routeStableWindowSec = affect.routeStableWindowSec.coerceIn(0, 120),
                maxVolumeDeltaLiking = affect.maxVolumeDeltaLiking.takeIf { it.isFinite() }
                    ?.coerceIn(0.0, 1.0) ?: defaults.affect.maxVolumeDeltaLiking,
                minAffectiveConfidence = affect.minAffectiveConfidence.takeIf { it.isFinite() }
                    ?.coerceIn(0.0, 1.0) ?: defaults.affect.minAffectiveConfidence,
                goalPriorAlpha = affect.goalPriorAlpha.takeIf { it.isFinite() && it > 0.0 }
                    ?: defaults.affect.goalPriorAlpha,
                minPosteriorProb = affect.minPosteriorProb.takeIf { it.isFinite() }?.coerceIn(0.01, 0.5)
                    ?: defaults.affect.minPosteriorProb,
                diversityReserve = affect.diversityReserve.takeIf { it.isFinite() }?.coerceIn(0.0, 0.5)
                    ?: defaults.affect.diversityReserve,
                sessionIdleGapMinutes = affect.sessionIdleGapMinutes.coerceIn(5, 240),
                cravingDampening = affect.cravingDampening.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0)
                    ?: defaults.affect.cravingDampening,
                hookBonusCap = affect.hookBonusCap.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0)
                    ?: defaults.affect.hookBonusCap,
                persistEveryNSignals = affect.persistEveryNSignals.coerceIn(1, 100),
                maxSessionHistory = affect.maxSessionHistory.coerceIn(1, 50),
            ),
            remoteCandidateCacheTtlMs = remoteCandidateCacheTtlMs.coerceAtLeast(60_000L),
            minCalibrationArtists = minCalibrationArtists.coerceIn(1, 50),
            minCalibrationGenres = minCalibrationGenres.coerceIn(1, 50),
            quickPicksShelf = quickPicksShelf.validated(defaults.quickPicksShelf),
            artistCarouselShelf = artistCarouselShelf.validated(defaults.artistCarouselShelf),
            newReleasesShelf = newReleasesShelf.validated(defaults.newReleasesShelf),
            mixGridShelf = mixGridShelf.validated(defaults.mixGridShelf),
            chartShelf = chartShelf.validated(defaults.chartShelf),
            playlistShelf = playlistShelf.validated(defaults.playlistShelf),
            speedDialShelf = speedDialShelf.copy(
                minItemsToDisplay = speedDialShelf.minItemsToDisplay.coerceIn(1, 27),
                maxItems = speedDialShelf.maxItems.coerceIn(1, 60),
                recencyHalfLifeHours = speedDialShelf.recencyHalfLifeHours
                    .takeIf { it.isFinite() && it > 0.0 } ?: defaults.speedDialShelf.recencyHalfLifeHours,
                maxKindShare = speedDialShelf.maxKindShare
                    .takeIf { it.isFinite() }?.coerceIn(0.0f, 1.0f) ?: defaults.speedDialShelf.maxKindShare,
            ),
            spatialShelves = spatialShelves.copy(
                activeNowVetoMinutes = spatialShelves.activeNowVetoMinutes.coerceIn(0, 120),
                dormantGemMinDays = spatialShelves.dormantGemMinDays.coerceIn(1, 365),
                quickPicksTrackVetoHours = spatialShelves.quickPicksTrackVetoHours.coerceIn(0, 168),
                quickPicksArtistVetoHours = spatialShelves.quickPicksArtistVetoHours.coerceIn(0, 72),
                quickPicksMaxIgnoredImpressionsToday = spatialShelves.quickPicksMaxIgnoredImpressionsToday.coerceIn(1, 20),
                jumpBackInMinMinutes = spatialShelves.jumpBackInMinMinutes.coerceIn(0, 180),
                jumpBackInMaxHours = spatialShelves.jumpBackInMaxHours.coerceIn(1, 336),
                microVibeMaxShelves = spatialShelves.microVibeMaxShelves.coerceIn(0, 5),
                microVibeItemsPerShelf = spatialShelves.microVibeItemsPerShelf.coerceIn(1, 30),
                speedDialDormantGemSlots = spatialShelves.speedDialDormantGemSlots.coerceIn(0, 9),
            ),
        )
    }

    companion object {
        const val CURRENT_SCHEMA_VERSION: Int = 2
    }
}
