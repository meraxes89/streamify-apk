package com.streamify.brain.ranking

import com.streamify.brain.api.AcousticProfile
import com.streamify.brain.api.AcousticSpace
import com.streamify.brain.api.ArousalNudge
import com.streamify.brain.api.AudioFeatures
import com.streamify.brain.api.CandidateItem
import com.streamify.brain.api.CircadianBucket
import com.streamify.brain.api.ContextReadContract
import com.streamify.brain.api.DayType
import com.streamify.brain.api.FamiliarReAnchorLock
import com.streamify.brain.api.FamiliarityNudge
import com.streamify.brain.api.GenreId
import com.streamify.brain.api.LinguisticDomain
import com.streamify.brain.api.OriginTag
import com.streamify.brain.api.Pillar2DecisionContext
import com.streamify.brain.api.RankedTrackItem
import com.streamify.brain.api.Reason
import com.streamify.brain.api.ScoreBreakdown
import com.streamify.brain.api.SessionSteeringState
import com.streamify.brain.api.SituationalMode
import com.streamify.brain.api.TasteCore
import com.streamify.brain.api.TasteSnapshot
import com.streamify.brain.api.TrackKey
import com.streamify.brain.api.TrackLinguisticDescriptor
import com.streamify.brain.api.TrackSurfaceFacts
import com.streamify.brain.api.UserLinguisticProfile
import com.streamify.brain.api.VocalMode
import com.streamify.brain.api.VocalNudge
import com.streamify.brain.affect.AffectScoringView
import com.streamify.brain.candidate.DefaultIdentityResolver
import com.streamify.brain.config.HomeBrainConfig
import com.streamify.brain.fatigue.FatigueEngine
import com.streamify.brain.learning.PersonalPosterior
import com.streamify.brain.pillar1.ArtistLanguageTable
import com.streamify.brain.pillar1.LinguisticDomainResolver
import com.streamify.brain.pillar1.ScriptDetector
import com.streamify.brain.pillar2.Pillar2PersistedState
import com.streamify.brain.pillar2.PredictiveComplexityEstimator
import com.streamify.brain.prior.PublicPriorAsset
import com.streamify.brain.spi.ExposureRecord
import com.streamify.brain.spi.MergedCandidate
import com.streamify.brain.taste.CircadianProfile
import com.streamify.brain.taste.SessionContext
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow

internal data class ScoringContext(
    val taste: TasteSnapshot,
    val tasteCore: TasteCore,
    val config: HomeBrainConfig,
    val exposures: List<ExposureRecord>,
    val nowEpochMs: Long,
    val localHourOfDay: Int,
    val regionCode: String,
    val isYouTubeLoggedIn: Boolean,
    val dailySeed: Long,
    val moodLabel: String? = null,
    val moodParams: String? = null,
    val moodKey: String? = null,
    val artistIdentity: ArtistIdentityIndex? = null,
    val dayOfWeek: Int = 1,
    val sessionContext: SessionContext? = null,
    val isOffline: Boolean = false,
    val affect: AffectScoringView? = null,
    val priorAsset: PublicPriorAsset? = null,
    val contextContract: ContextReadContract? = null,
    val pillar2State: Pillar2PersistedState? = null,
    val pillar2Context: Pillar2DecisionContext? = null,
    val linguisticProfile: UserLinguisticProfile? = null,
    val activeTrackFeatures: AudioFeatures? = null,
    val activeTrackVerbalLoad: Float = 0.45f,
    val mutedTrackIds: Set<String> = emptySet(),
    val mutedAlbumIds: Set<String> = emptySet(),
    val meamMultipliers: Map<String, Double> = emptyMap(),
    val sessionSteering: SessionSteeringState? = null,
    val sessionDeferredTrackIds: Set<String> = emptySet(),
    val familiarReAnchorLock: FamiliarReAnchorLock? = null,
)

internal fun interface ScoringFeature {
    fun evaluate(ctx: ScoringContext, item: MergedCandidate): Double
}

internal class ScoringKernel(
    private val fatigueEngine: FatigueEngine = FatigueEngine(),
) {
    private data class WeightedFeature(
        val name: String,
        val weightSelector: (HomeBrainConfig) -> Double,
        val feature: ScoringFeature,
    )

    private val features: List<WeightedFeature> = listOf(
        WeightedFeature("affinity", { it.ranking.affinity }) { ctx, item ->
            val t = item.primary
            if (ctx.config.adaptation.empiricalBayesEnabled) {
                return@WeightedFeature PersonalPosterior.evaluateCandidateAffinity(
                    candidate = t,
                    taste = ctx.taste,
                    config = ctx.config,
                    priorAsset = ctx.priorAsset,
                )
            }
            val trackScore = (ctx.taste.trackScores[t.trackKey] ?: 0.0).coerceAtLeast(0.0)
            val artistScore = artistAffinity(ctx, t).coerceAtLeast(0.0)
            val genreScore = t.genres.maxOfOrNull {
                val g = GenreId(it.value.trim().lowercase())
                (ctx.taste.genreScores[g] ?: 0.0).coerceAtLeast(0.0)
            } ?: 0.0
            val r = ctx.config.ranking
            val raw = trackScore * r.affinityTrackShare +
                artistScore * r.affinityArtistShare +
                genreScore * r.affinityGenreShare
            saturate(raw, scale = r.affinitySaturationScale)
        },
        WeightedFeature("recency", { it.ranking.recency }) { ctx, item ->
            val recencyMs = item.latestRecencyEpochMs ?: return@WeightedFeature 0.0
            val ageHours = max(0.0, (ctx.nowEpochMs - recencyMs).toDouble() / MS_PER_HOUR)
            1.0 / (1.0 + ageHours / 24.0)
        },
        WeightedFeature("analyticsTop", { it.ranking.analyticsTop }) { _, item ->
            val count = item.bestAnalyticsPlayCount
            if (count <= 0 && OriginTag.ANALYTICS_TOP !in item.originTags) {
                0.0
            } else {
                val effective = max(count, 1)
                (ln(1.0 + effective) / ln(1.0 + 50.0)).coerceIn(0.0, 1.0)
            }
        },
        WeightedFeature("favoriteBoost", { it.ranking.favoriteBoost }) { _, item ->
            if (OriginTag.FAVORITES in item.originTags) 1.0 else 0.0
        },
        WeightedFeature("playlistBoost", { it.ranking.playlistBoost }) { _, item ->
            if (OriginTag.PERSONAL_PLAYLIST in item.originTags) 1.0 else 0.0
        },
        WeightedFeature("anchorMatch", { it.ranking.anchorMatch }) { ctx, item ->
            val t = item.primary
            val shrinkage = ctx.taste.anchorShrinkageFactor
            if (shrinkage <= 0.0) return@WeightedFeature 0.0
            val identity = ctx.artistIdentity
            val anchorArtists = ctx.taste.anchorArtists
            val anchorArtistIds = anchorArtists.map { it.artistId }.toSet()
            val anchorGenres = ctx.taste.anchorGenres.toSet()
            val directArtist = t.artistIds.any { it in anchorArtistIds } ||
                OriginTag.ANCHOR_ARTIST_TOP in item.originTags ||
                (identity != null && anchorArtists.any { anchor ->
                    identity.matches(t.artistIds, t.artistNames, anchor.artistId, anchor.name)
                })
            val relatedToAnchor = t.artistIds.any { aid ->
                anchorArtists.any { anchor -> aid in (ctx.taste.relatedArtistGraph[anchor.artistId].orEmpty()) }
            } || (identity != null && anchorArtists.any { anchor ->
                val rels = ctx.taste.relatedArtistGraph[anchor.artistId].orEmpty()
                if (rels.isEmpty()) return@any false
                val resolved = identity.resolve(t.artistIds, t.artistNames)
                resolved.any { it in rels }
            })
            val genreMatch = t.genres.any { GenreId(it.value.trim().lowercase()) in anchorGenres }
            val raw = when {
                directArtist -> 1.0
                relatedToAnchor -> 0.55
                genreMatch -> 0.45
                else -> 0.0
            }
            raw * shrinkage
        },
        WeightedFeature("relatedArtistBridge", { it.ranking.relatedArtistBridge }) { ctx, item ->
            val t = item.primary
            val fromPool = OriginTag.RELATED_ARTIST_TOP in item.originTags
            val bridged = t.artistIds.any { aid ->
                ctx.taste.relatedArtistGraph.entries.any { (src, rels) ->
                    aid in rels && (ctx.taste.artistScores[src] ?: 0.0) > 0.0
                }
            } || (ctx.artistIdentity?.let { identity ->
                val resolved = identity.resolve(t.artistIds, t.artistNames)
                resolved.any { aid ->
                    ctx.taste.relatedArtistGraph.entries.any { (src, rels) ->
                        aid in rels && (ctx.taste.artistScores[src] ?: 0.0) > 0.0
                    }
                }
            } ?: false)
            when {
                fromPool && bridged -> 1.0
                fromPool -> 0.80
                bridged -> 0.55
                else -> 0.0
            }
        },
        WeightedFeature("trackRadioBridge", { it.ranking.trackRadioBridge }) { ctx, item ->
            val neighbors = ctx.taste.coPlayNeighbors[item.primary.trackKey]
            if (neighbors.isNullOrEmpty()) {
                0.0
            } else {
                val maxEdge = neighbors.values.maxOrNull() ?: 0.0
                saturate(maxEdge, scale = 2.0)
            }
        },
        WeightedFeature("circadianLift", { it.ranking.circadianLift }) { ctx, item ->
            val maxBoost = ctx.config.decay.circadianBoostMax
            if (maxBoost <= 0.0) return@WeightedFeature 0.0
            val boost = ctx.tasteCore.circadianBoost(
                artistIds = item.primary.artistIds,
                genres = item.primary.genres,
                hourOfDay = ctx.localHourOfDay,
            )
            (boost / maxBoost).coerceIn(0.0, 1.0)
        },
        WeightedFeature("acousticFit", { it.ranking.acousticFit }) { ctx, item ->
            val feat = item.primary.audioFeatures ?: return@WeightedFeature 0.0
            val p2Ctx = ctx.pillar2Context
            val useP2Acoustic = ctx.config.pillar2.enabled &&
                ctx.config.pillar2.enableAcousticContinuity &&
                p2Ctx != null
            val baseBpmSigma = ctx.config.ranking.acousticBpmSigma.takeIf { it > 0.0 } ?: 24.0
            val baseLoudSigma = ctx.config.ranking.acousticLoudnessSigma.takeIf { it > 0.0 } ?: 5.0
            val (bpmSigma, loudSigma) = if (useP2Acoustic) {
                val scale = (1.25 - 0.80 * p2Ctx!!.policyVector.acousticStrictness.toDouble())
                Pair(
                    (baseBpmSigma * scale).coerceIn(10.8, 30.0),
                    (baseLoudSigma * scale).coerceIn(2.25, 6.25),
                )
            } else {
                baseBpmSigma to baseLoudSigma
            }
            val sessionCentroid = ctx.sessionContext?.activeAcousticCentroid?.takeIf { it.sampleCount > 0 }

            if (sessionCentroid != null) {
                return@WeightedFeature scoreAgainstProfile(feat, sessionCentroid, bpmSigma, loudSigma)
            }

            val bucket = CircadianBucket.fromHour(ctx.localHourOfDay)
            val dayType = DayType.fromDayOfWeek(ctx.dayOfWeek)
            val clusters = ctx.taste.circadianAcousticClusters[CircadianProfile.clusterKey(dayType, bucket)].orEmpty()
                .filter { it.sampleCount > 0 }
            val circadianRef = ctx.taste.circadianAcousticProfiles[bucket]?.takeIf { it.sampleCount >= 2 }
                ?: ctx.taste.globalAcousticProfile

            if (useP2Acoustic && ctx.pillar2State != null) {
                val blended = ctx.pillar2State.modeCentroids.blendedTargetCentroid(
                    mode = p2Ctx!!.modeDistribution.dominantMode,
                    circadian = circadianRef.takeIf { it.sampleCount > 0 },
                    policy = p2Ctx.policyVector,
                )
                if (blended != null && blended.sampleCount > 0) {
                    return@WeightedFeature scoreAgainstProfile(feat, blended, bpmSigma, loudSigma)
                }
            }

            if (clusters.isNotEmpty()) {
                return@WeightedFeature clusters.maxOf { cluster ->
                    scoreAgainstProfile(feat, cluster, bpmSigma, loudSigma)
                }
            }

            if (circadianRef.sampleCount == 0) return@WeightedFeature 0.0
            scoreAgainstProfile(feat, circadianRef, bpmSigma, loudSigma)
        },
        WeightedFeature("audioQualityFit", { it.ranking.audioQualityFit }) { _, item ->
            when (item.primary.videoType) {
                DefaultIdentityResolver.MUSIC_VIDEO_TYPE_ATV -> 1.0
                null -> 0.35
                else -> 0.0
            }
        },
        WeightedFeature("regionalFreshness", { it.ranking.regionalFreshness }) { _, item ->
            when {
                OriginTag.REGIONAL_CHART in item.originTags -> 1.0
                OriginTag.GENRE_MIX in item.originTags -> 0.75
                else -> 0.0
            }
        },
        WeightedFeature("ytmPersonalized", { it.ranking.ytmLoggedInBoost }) { ctx, item ->
            if (OriginTag.YTM_PERSONALIZED !in item.originTags) return@WeightedFeature 0.0
            val rank = (item.bestYtmRank ?: 20).coerceAtLeast(0)
            val rankDecay = 1.0 / (1.0 + rank * 0.08)
            if (ctx.isYouTubeLoggedIn) rankDecay else rankDecay * 0.25
        },
        WeightedFeature("crossPoolResonance", { it.ranking.crossPoolResonance }) { _, item ->
            val extra = (item.originTags.size - 1).coerceAtLeast(0)
            (extra.toDouble() / 3.0).coerceIn(0.0, 1.0)
        },
        WeightedFeature("dailySeededJitter", { it.ranking.dailySeededJitter }) { ctx, item ->
            deterministicUnitHash(ctx.dailySeed, item.primary.trackKey.value)
        },
        WeightedFeature("moodFit", { it.ranking.moodFit }) { ctx, item ->
            evaluateMoodFit(ctx.moodKey, ctx.moodLabel, ctx.moodParams, item)
        },
        WeightedFeature("freshArtistDiscovery", { it.ranking.freshArtistDiscovery }) { ctx, item ->
            evaluateFreshArtistDiscovery(ctx, item)
        },
        WeightedFeature("albumAffinity", { it.ranking.albumAffinity }) { ctx, item ->
            val albumId = item.primary.albumId?.takeIf { it.isNotBlank() } ?: return@WeightedFeature 0.0
            val raw = ctx.taste.albumScores[albumId] ?: return@WeightedFeature 0.0
            saturate(raw, scale = 2.0)
        },
        WeightedFeature("studioVersionFit", { it.ranking.studioVersionFit }) { _, item ->
            if (item.primary.audioFeatures?.isLive == true) -0.5 else 0.0
        },
        WeightedFeature("sessionStateMatch", { it.ranking.sessionStateBoost }) { ctx, item ->
            val session = ctx.sessionContext ?: return@WeightedFeature 0.0
            if (!session.isActive) return@WeightedFeature 0.0
            val t = item.primary
            val artistMatch = t.artistIds.any { it in session.activeAnchorArtists } &&
                t.artistIds.none { it in session.utilityQuarantinedArtists }
            val genreMatch = t.genres.any { GenreId(it.value.trim().lowercase()) in session.activeAnchorGenres }
            val obsessionMatch = t.trackKey in session.obsessionProtectedTracks
            when {
                obsessionMatch -> 1.0
                artistMatch -> 0.85
                genreMatch -> 0.45
                else -> 0.0
            }
        },
        WeightedFeature("psychologyMatch", { it.affect.psychologyWeight }) { ctx, item ->
            val affect = ctx.affect ?: return@WeightedFeature 0.0
            val satiation = fatigueEngine.satiation(
                trackKey = item.primary.trackKey,
                artistIds = item.primary.artistIds,
                exposures = ctx.exposures,
                nowEpochMs = ctx.nowEpochMs,
                policy = ctx.config.fatigue,
                artistKeysResolver = ctx.artistIdentity?.let { identity ->
                    { identity.resolver.canonicalArtistKeys(item.primary.artistIds, item.primary.artistNames) }
                },
                obsessionProtectedTracks = ctx.sessionContext?.obsessionProtectedTracks ?: emptySet(),
            )
            affect.score(item.primary, satiation)
        },
        WeightedFeature("restedRevival", { it.ranking.restedRevival }) { ctx, item ->
            val t = item.primary
            val id = t.trackKey.value
            val isMuted = id in ctx.mutedTrackIds || (t.albumId != null && t.albumId in ctx.mutedAlbumIds)
            val meamMult = ctx.meamMultipliers[id] ?: 1.0
            val lifetime = (ctx.taste.trackScores[t.trackKey] ?: 0.0) + artistAffinity(ctx, t) * 0.5
            fatigueEngine.restedRevivalBonus(
                trackKey = t.trackKey,
                lifetimeAffinity = lifetime,
                exposures = ctx.exposures,
                nowEpochMs = ctx.nowEpochMs,
                policy = ctx.config.fatigue,
                isMemoryMuted = isMuted,
                meamResurfacingMultiplier = meamMult,
            )
        },
        WeightedFeature("transitionShockPenalty", { it.ranking.transitionShockPenaltyWeight }) { ctx, item ->
            evaluateTransitionShockPenalty(ctx, item)
        },
        WeightedFeature("predictiveFluencyFit", { it.ranking.predictiveFluencyFitWeight }) { ctx, item ->
            evaluatePredictiveFluencyFit(ctx, item)
        },
        WeightedFeature("slowBurnReintroBoost", { it.ranking.slowBurnReintroBoostWeight }) { ctx, item ->
            evaluateSlowBurnReintroBoost(ctx, item)
        },
        WeightedFeature("crossClusterBridgeBonus", { it.ranking.crossClusterBridgeBonusWeight }) { ctx, item ->
            evaluateCrossClusterBridgeBonus(ctx, item)
        },
    )

    fun score(
        ctx: ScoringContext,
        candidates: List<MergedCandidate>,
        coroutineContext: CoroutineContext = EmptyCoroutineContext,
    ): List<RankedTrackItem> {
        val contract = ctx.contextContract
        val reAnchorMuted = ctx.familiarReAnchorLock?.takeIf { it.active }?.mutedTrackIds ?: emptySet()
        val visibleCandidates = candidates.filter { merged ->
            val id = merged.primary.trackKey.value
            val albumId = merged.primary.albumId
            val notMuted = id !in ctx.mutedTrackIds &&
                id !in ctx.sessionDeferredTrackIds &&
                id !in reAnchorMuted &&
                (albumId == null || albumId !in ctx.mutedAlbumIds)
            val passesContract = if (contract != null) {
                val isSharedOrCar = contract.activeSpace == AcousticSpace.SHARED_ROOM ||
                    contract.activeSpace == AcousticSpace.VEHICLE
                id !in contract.blockedTrackIdsForSpace &&
                    (!(contract.blockPrivateOnlyTracks || isSharedOrCar) || id !in contract.privateOnlyTrackIds)
            } else {
                true
            }
            notMuted && passesContract
        }

        return visibleCandidates.map { merged ->
            coroutineContext.ensureActive()
            val components = LinkedHashMap<String, Double>(features.size)
            var rawTotal = 0.0

            for (wf in features) {
                val baseWeight = if (wf.name == "ytmPersonalized") {
                    if (ctx.isYouTubeLoggedIn) ctx.config.ranking.ytmLoggedInBoost else ctx.config.ranking.ytmLoggedOutFallbackBoost
                } else {
                    wf.weightSelector(ctx.config)
                }
                val discTemp = ctx.sessionContext?.discoverySkipTemperature ?: 0.0
                val famTemp = ctx.sessionContext?.familiarSkipTemperature ?: 0.0
                val weight = when {
                    famTemp > 0.0 && (wf.name == "affinity" || wf.name == "favoriteBoost") ->
                        baseWeight * (1.0 - 0.45 * famTemp)
                    famTemp > 0.0 && (wf.name == "freshArtistDiscovery" || wf.name == "restedRevival") ->
                        baseWeight * (1.0 + 0.65 * famTemp)
                    discTemp > 0.0 && (wf.name == "freshArtistDiscovery" || wf.name == "relatedArtistBridge") ->
                        baseWeight * (1.0 - 0.65 * discTemp)
                    discTemp > 0.0 && wf.name == "affinity" ->
                        baseWeight * (1.0 + 0.45 * discTemp)
                    else -> baseWeight
                }
                if (weight == 0.0) continue
                val value = wf.feature.evaluate(ctx, merged)
                val contribution = value * weight
                if (contribution != 0.0) {
                    components[wf.name] = contribution
                    rawTotal += contribution
                }
            }

            // Sub-linear saturation across the stacked FAMILIAR bonuses (analyticsTop +
            // favoriteBoost + playlistBoost): they measure overlapping "you already love this"
            // evidence, so their sum must not dwarf fresh unplayed tracks from favorite artists.
            // Saturating sum: x/(x+1) mapping keeps a single bonus nearly intact while heavily
            // stacked ones compress towards the cap.
            val stackCap = ctx.config.ranking.familiarStackCap
            val stackedRaw = (components["analyticsTop"] ?: 0.0) +
                (components["favoriteBoost"] ?: 0.0) +
                (components["playlistBoost"] ?: 0.0)
            var total = rawTotal
            val isEudaimonic = ctx.config.pillar2.enabled &&
                merged.primary.trackKey.value in (ctx.pillar2Context?.eudaimonicAnchorIds ?: emptySet())
            if (stackCap > 0.0 && stackedRaw > stackCap && !isEudaimonic) {
                val saturated = stackCap * (stackedRaw / (stackedRaw + stackCap))
                total = rawTotal - stackedRaw + saturated
                components["familiarSaturation"] = saturated - stackedRaw
            }

            val ling = if (contract != null || ctx.sessionSteering != null || ctx.familiarReAnchorLock?.active == true) {
                resolveCandidateLinguistic(merged.primary, ctx.linguisticProfile)
            } else {
                null
            }
            val effectiveVocalShield = contract?.preferredVocalShield == true ||
                ctx.familiarReAnchorLock?.takeIf { it.active }?.enforcedVocalShield == true
            if (ling != null) {
                if (effectiveVocalShield && ling.estimatedVerbalLoad >= 0.60f) {
                    total -= 2.5
                    components["vocalShieldPenalty"] = -2.5
                }
                val domMode = ctx.pillar2Context?.modeDistribution?.dominantMode
                if (contract?.activeLinguisticCoherence != null &&
                    ling.domain == contract.activeLinguisticCoherence &&
                    (domMode == SituationalMode.AUTOBIOGRAPHICAL_TIME_TRAVEL || domMode == SituationalMode.EMOTIONAL_SOLACE)
                ) {
                    total += 0.18
                    components["linguisticCoherenceBoost"] = 0.18
                }
            }
            val steering = ctx.sessionSteering
            if (steering != null && !steering.isDefault && ctx.config.pillar4.enabled && ctx.config.pillar4.enableSessionSteering) {
                val isFam = (ctx.taste.trackScores[merged.primary.trackKey] ?: 0.0) > 0.0
                if (steering.familiarity == FamiliarityNudge.MORE_FAMILIAR && (isFam || isEudaimonic)) {
                    total += 0.30
                    components["steeringFamiliar"] = 0.30
                } else if (steering.familiarity == FamiliarityNudge.MORE_DISCOVERY && !isFam) {
                    total += 0.30
                    components["steeringDiscovery"] = 0.30
                }
                val energy = merged.primary.audioFeatures?.energy
                if (steering.arousal == ArousalNudge.CALMER && energy != null && energy > 0.65f) {
                    total -= 0.80
                    components["steeringCalmerPenalty"] = -0.80
                } else if (steering.arousal == ArousalNudge.MORE_ENERGIZING && energy != null && energy >= 0.65f) {
                    total += 0.45
                    components["steeringEnergize"] = 0.45
                }
                if (steering.vocal == VocalNudge.LYRIC_FREE_ONLY && ling != null) {
                    if (ling.estimatedVerbalLoad >= 0.45f) {
                        total -= 3.0
                        components["steeringVocalPenalty"] = -3.0
                    } else if (ling.vocalMode == VocalMode.INSTRUMENTAL) {
                        total += 0.40
                        components["steeringInstrumental"] = 0.40
                    }
                }
                if (steering.roomDjModeActive && energy != null && energy in 0.35f..0.75f) {
                    total += 0.20
                    components["roomDjFit"] = 0.20
                }
            }
            if (ctx.familiarReAnchorLock?.active == true) {
                val isFam = (ctx.taste.trackScores[merged.primary.trackKey] ?: 0.0) > 0.0
                if (isFam || isEudaimonic) {
                    total += 1.25
                    components["reAnchorBoost"] = 1.25
                } else {
                    total -= 2.0
                    components["reAnchorUnfamiliarPenalty"] = -2.0
                }
            }

            val fatigue = fatigueEngine.multiplier(
                trackKey = merged.primary.trackKey,
                artistIds = merged.primary.artistIds,
                exposures = ctx.exposures,
                nowEpochMs = ctx.nowEpochMs,
                policy = ctx.config.fatigue,
                artistKeysResolver = ctx.artistIdentity?.let { identity ->
                    { identity.resolver.canonicalArtistKeys(merged.primary.artistIds, merged.primary.artistNames) }
                },
                obsessionProtectedTracks = ctx.sessionContext?.obsessionProtectedTracks ?: emptySet(),
                pillar2State = ctx.pillar2State,
                activeSituationalMode = ctx.pillar2Context?.modeDistribution?.dominantMode,
                pillar2Config = ctx.config.pillar2,
            )

            val offlineAdjusted = if (ctx.isOffline && isRemoteOnlyCandidate(merged.originTags)) {
                total * 0.05 - 5.0
            } else {
                total
            }
            val finalScore = offlineAdjusted * fatigue
            val reason = resolveDominantReason(ctx, merged, components)
            val breakdown = ScoreBreakdown(
                total = finalScore,
                components = components,
                fatigueMultiplier = fatigue,
                dominantReason = reason,
            )

            RankedTrackItem(
                candidate = merged.primary,
                score = finalScore,
                breakdown = breakdown,
                reason = reason,
                originTags = merged.originTags,
            )
        }.sortedWith(
            compareByDescending<RankedTrackItem> { quantizeScore(it.score) }
                .thenBy { it.candidate.trackKey.value },
        )
    }

    private fun quantizeScore(score: Double): Long =
        if (score.isFinite()) kotlin.math.round(score * 100_000.0).toLong() else Long.MIN_VALUE

    private fun scoreAgainstProfile(
        feat: com.streamify.brain.api.AudioFeatures,
        profile: AcousticProfile,
        bpmSigma: Double,
        loudSigma: Double,
    ): Double {
        var sum = 0.0
        var count = 0
        val bpm = feat.bpm
        val centerBpm = profile.preferredBpmCenter
        if (bpm != null && centerBpm != null) {
            val diff = abs(bpm - centerBpm)
            sum += exp(-(diff * diff) / (2.0 * bpmSigma * bpmSigma))
            count++
        }
        val loud = feat.loudnessDb?.toDouble()
        val prefLoud = profile.preferredLoudnessDb
        if (loud != null && prefLoud != null) {
            val diff = abs(loud - prefLoud)
            sum += exp(-(diff * diff) / (2.0 * loudSigma * loudSigma))
            count++
        }
        // Neutral-centered in [-0.5, +0.5] so unplayed candidates without acoustic tags (0.0)
        // are never penalized relative to previously played tracks.
        return if (count == 0) 0.0 else ((sum / count).coerceIn(0.0, 1.0) - 0.5)
    }

    /** Best artist affinity for a candidate, resolving canonical IDs + normalized names. */
    private fun artistAffinity(ctx: ScoringContext, t: com.streamify.brain.api.CandidateItem): Double {
        val direct = t.artistIds.maxOfOrNull { (ctx.taste.artistScores[it] ?: 0.0).coerceAtLeast(0.0) } ?: 0.0
        if (direct > 0.0) return direct
        val identity = ctx.artistIdentity ?: return 0.0
        val resolved = identity.resolve(t.artistIds, t.artistNames)
        if (resolved.isEmpty()) return 0.0
        return resolved.maxOfOrNull { (ctx.taste.artistScores[it] ?: 0.0).coerceAtLeast(0.0) } ?: 0.0
    }

    /**
     * Fair lift for unplayed tracks from high-affinity artists: fires only when the track itself
     * carries no familiar origin evidence (no analytics history, not a favorite, not from a
     * personal playlist) yet its artist has meaningful affinity — exactly the fresh-album-cut
     * case that used to lose to stacked old favorites.
     */
    private fun evaluateFreshArtistDiscovery(ctx: ScoringContext, item: MergedCandidate): Double {
        val familiarEvidence = OriginTag.FAVORITES in item.originTags ||
            OriginTag.ANALYTICS_TOP in item.originTags ||
            OriginTag.PERSONAL_PLAYLIST in item.originTags ||
            OriginTag.LISTENING_HISTORY in item.originTags ||
            item.bestAnalyticsPlayCount > 0
        if (familiarEvidence) return 0.0
        val artistScore = artistAffinity(ctx, item.primary)
        if (artistScore <= 0.0) return 0.0
        return saturate(artistScore, scale = 1.5).coerceIn(0.0, 1.0)
    }

    private fun resolveDominantReason(
        ctx: ScoringContext,
        item: MergedCandidate,
        components: Map<String, Double>,
    ): Reason {
        val t = item.primary
        val candidates = ArrayList<Pair<Double, Reason>>()

        val anchorScore = components["anchorMatch"] ?: 0.0
        if (anchorScore > 0.0 && (OriginTag.ANCHOR_ARTIST_TOP in item.originTags || ctx.taste.anchorArtists.isNotEmpty())) {
            val anchorName = item.originLabels[OriginTag.ANCHOR_ARTIST_TOP]
                ?: ctx.taste.anchorArtists.firstOrNull { it.artistId in t.artistIds }?.name
                ?: t.artistNames.firstOrNull()
            if (!anchorName.isNullOrBlank()) {
                candidates.add(anchorScore to Reason.BecauseYouSelected(anchorName))
            }
        }

        val favScore = components["favoriteBoost"] ?: 0.0
        if (favScore > 0.0) {
            candidates.add(favScore to Reason.FromYourFavorites)
        }

        val analyticsScore = components["analyticsTop"] ?: 0.0
        if (analyticsScore > 0.0) {
            candidates.add(analyticsScore to Reason.YourTopSong)
        }

        val recencyScore = components["recency"] ?: 0.0
        if (recencyScore > 0.0 && OriginTag.LISTENING_HISTORY in item.originTags) {
            candidates.add(recencyScore to Reason.RecentlyPlayed)
        }

        val playlistScore = components["playlistBoost"] ?: 0.0
        if (playlistScore > 0.0) {
            val plName = item.originLabels[OriginTag.PERSONAL_PLAYLIST]
            if (!plName.isNullOrBlank()) {
                candidates.add(playlistScore to Reason.FromYourPlaylist(plName))
            }
        }

        val relatedScore = components["relatedArtistBridge"] ?: 0.0
        if (relatedScore > 0.0 && OriginTag.RELATED_ARTIST_TOP in item.originTags) {
            val seedName = item.originLabels[OriginTag.RELATED_ARTIST_TOP]
            if (!seedName.isNullOrBlank()) {
                candidates.add(relatedScore to Reason.SimilarTo(seedName))
            }
        }

        val regionalScore = components["regionalFreshness"] ?: 0.0
        if (regionalScore > 0.0 && OriginTag.REGIONAL_CHART in item.originTags) {
            val region = item.originLabels[OriginTag.REGIONAL_CHART] ?: ctx.regionCode
            candidates.add(regionalScore to Reason.TrendingIn(region))
        }

        val ytmScore = components["ytmPersonalized"] ?: 0.0
        if (ytmScore > 0.0) {
            candidates.add(ytmScore to Reason.RecommendedForYou)
        }

        val freshArtistScore = components["freshArtistDiscovery"] ?: 0.0
        if (freshArtistScore > 0.0) {
            val artistName = item.originLabels[OriginTag.ANCHOR_ARTIST_TOP]
                ?: item.primary.artistNames.firstOrNull()
            candidates.add(
                freshArtistScore to (artistName?.takeIf { it.isNotBlank() }?.let { Reason.SimilarTo(it) }
                    ?: Reason.RecommendedForYou),
            )
        }

        val netPositive = components.values.filter { it > 0.0 }.sum().coerceAtLeast(1e-6)
        val dominanceThreshold = netPositive * 0.35

        val sessionScore = components["sessionStateMatch"] ?: 0.0
        if (sessionScore >= dominanceThreshold && sessionScore > 0.0) {
            val isLooped = t.trackKey in (ctx.sessionContext?.obsessionProtectedTracks ?: emptySet()) &&
                t.trackKey !in ctx.taste.vetoedTracks
            val reason = if (isLooped) {
                Reason.BecauseYouLooped
            } else {
                Reason.CurrentVibeMatch
            }
            candidates.add(sessionScore to reason)
        }

        val restedScore = components["restedRevival"] ?: 0.0
        if (restedScore >= dominanceThreshold && restedScore > 0.0) {
            candidates.add(restedScore to Reason.RestedFavorite)
        }

        val psychologyScore = components["psychologyMatch"] ?: 0.0
        if (psychologyScore >= dominanceThreshold && psychologyScore > 0.0) {
            candidates.add(
                psychologyScore to (ctx.affect?.reasonFor(t.trackKey) ?: Reason.RecommendedForYou),
            )
        }

        val acousticScore = components["acousticFit"] ?: 0.0
        val isNightWindow = ctx.localHourOfDay >= 22 || ctx.localHourOfDay <= 4
        if (isNightWindow && acousticScore >= dominanceThreshold && acousticScore > 0.12) {
            candidates.add(acousticScore to Reason.LateNightCluster)
        }

        return candidates.maxByOrNull { it.first }?.second ?: fallbackReasonForOrigin(ctx, item)
    }

    private fun isRemoteOnlyCandidate(origins: Set<OriginTag>): Boolean =
        OriginTag.FAVORITES !in origins &&
            OriginTag.LISTENING_HISTORY !in origins &&
            OriginTag.PERSONAL_PLAYLIST !in origins &&
            OriginTag.ANALYTICS_TOP !in origins

    private fun fallbackReasonForOrigin(ctx: ScoringContext, item: MergedCandidate): Reason {
        val origin = item.primary.originTag
        val label = item.originLabels[origin] ?: item.primary.originLabel
        return when (origin) {
            OriginTag.LISTENING_HISTORY -> Reason.RecentlyPlayed
            OriginTag.ANALYTICS_TOP -> Reason.YourTopSong
            OriginTag.ANCHOR_ARTIST_TOP -> label?.let { Reason.BecauseYouSelected(it) } ?: Reason.RecommendedForYou
            OriginTag.FAVORITES -> Reason.FromYourFavorites
            OriginTag.RELATED_ARTIST_TOP -> label?.let { Reason.SimilarTo(it) } ?: Reason.RecommendedForYou
            OriginTag.PERSONAL_PLAYLIST -> label?.let { Reason.FromYourPlaylist(it) } ?: Reason.RecommendedForYou
            OriginTag.REGIONAL_CHART -> Reason.TrendingIn(label ?: ctx.regionCode)
            OriginTag.GENRE_MIX -> Reason.GenrePick(label ?: "Mix")
            OriginTag.YTM_PERSONALIZED,
            OriginTag.CACHED_REMOTE,
            OriginTag.NEW_RELEASE,
            -> Reason.RecommendedForYou
        }
    }

    private fun evaluateMoodFit(
        moodKey: String?,
        moodLabel: String?,
        moodParams: String?,
        item: MergedCandidate,
    ): Double {
        val raw = moodKey?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
            ?: moodLabel?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
            ?: moodParams?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
            ?: return 0.0

        val (targetGenres, bpmRange) = when {
            "relax" in raw || "chill" in raw -> setOf("ambient", "lo-fi", "acoustic", "jazz", "soul") to (60..105)
            "sleep" in raw -> setOf("ambient", "classical", "lo-fi", "acoustic") to (45..88)
            "focus" in raw || "study" in raw -> setOf("lo-fi", "ambient", "classical", "electronic", "jazz") to (65..115)
            "workout" in raw || "energize" in raw -> setOf("hip-hop", "electronic", "house", "techno", "rock", "trap") to (115..180)
            "party" in raw -> setOf("pop", "electronic", "house", "hip-hop", "reggaeton", "afrobeats", "k-pop") to (110..150)
            "romance" in raw || "feel" in raw -> setOf("r&b", "neo-soul", "soul", "pop", "bollywood", "indie") to (75..118)
            "sad" in raw -> setOf("indie", "acoustic", "r&b", "soul", "alt rock") to (55..100)
            "commute" in raw -> setOf("pop", "indie", "synthwave", "hip-hop") to (90..135)
            else -> setOf(raw) to null
        }

        val trackGenres = item.primary.genres.mapTo(HashSet()) { it.value.trim().lowercase() }
        val genreHit = trackGenres.any { g -> targetGenres.any { target -> target in g || g in target } }
        val bpm = item.primary.audioFeatures?.bpm
        val bpmHit = bpm != null && bpmRange != null && bpm in bpmRange
        return when {
            genreHit && bpmHit -> 1.0
            genreHit -> 0.75
            bpmHit -> 0.55
            else -> 0.0
        }
    }

    private fun evaluateTransitionShockPenalty(ctx: ScoringContext, item: MergedCandidate): Double {
        if (!ctx.config.pillar2.enabled || !ctx.config.pillar2.enableAcousticContinuity) return 0.0
        val p2Ctx = ctx.pillar2Context ?: return 0.0
        val strictness = p2Ctx.policyVector.acousticStrictness.toDouble()
        val candFeat = item.primary.audioFeatures
        val isFamiliar = (ctx.taste.trackScores[item.primary.trackKey] ?: 0.0) > 0.0

        val prevFeat = ctx.activeTrackFeatures
        val prevBpm = prevFeat?.bpm?.toDouble()
            ?: ctx.sessionContext?.activeAcousticCentroid?.preferredBpmCenter
        val prevLoud = prevFeat?.loudnessDb?.toDouble()
            ?: ctx.sessionContext?.activeAcousticCentroid?.preferredLoudnessDb

        val candBpm = candFeat?.bpm?.toDouble()
        val candLoud = candFeat?.loudnessDb?.toDouble()
        if (candBpm == null && candLoud == null) {
            return if (strictness >= 0.75 && !isFamiliar) (-0.25 * strictness) else 0.0
        }
        if (prevBpm == null && prevLoud == null) return 0.0

        val sigmaBpm = (24.0 * (1.25 - 0.80 * strictness)).coerceIn(10.8, 30.0)
        val sigmaDb = (5.0 * (1.25 - 0.80 * strictness)).coerceIn(2.25, 6.25)
        val dBpm = if (candBpm != null && prevBpm != null) ((candBpm - prevBpm) / sigmaBpm) else 0.0
        val dDb = if (candLoud != null && prevLoud != null) ((candLoud - prevLoud) / sigmaDb) else 0.0
        val candVerbal = resolveCandidateLinguistic(item.primary).estimatedVerbalLoad.toDouble()
        val dVerb = candVerbal - ctx.activeTrackVerbalLoad.toDouble()

        val delta = kotlin.math.sqrt(dBpm * dBpm + 1.4 * dDb * dDb + 0.8 * dVerb * dVerb)
        val excess = (delta - 1.15).coerceAtLeast(0.0)
        if (excess <= 0.0) return 0.0
        return (-strictness * excess.pow(1.5)).coerceIn(-2.0, 0.0)
    }

    private fun evaluatePredictiveFluencyFit(ctx: ScoringContext, item: MergedCandidate): Double {
        if (!ctx.config.pillar2.enabled) return 0.0
        val p2Ctx = ctx.pillar2Context ?: return 0.0
        val track = item.primary
        val entry = ctx.pillar2State?.lifecycleLedger?.entryFor(track.trackKey.value)
        val ling = resolveCandidateLinguistic(track)
        val diffusion = (ctx.taste.trackScores[track.trackKey] ?: 0.0) /
            ((ctx.taste.trackScores[track.trackKey] ?: 0.0) + 2.0)

        val h = entry?.complexityProxy ?: PredictiveComplexityEstimator.priorComplexity(
            graphDiffusionScore = diffusion.toFloat().coerceIn(0f, 1f),
            audioFeatures = track.audioFeatures,
            targetBpm = ctx.sessionContext?.activeAcousticCentroid?.preferredBpmCenter?.toFloat(),
            targetLoudnessDb = ctx.sessionContext?.activeAcousticCentroid?.preferredLoudnessDb?.toFloat(),
            durationMs = if (track.durationSeconds > 0) track.durationSeconds * 1000L else null,
            vocalMode = ling.vocalMode,
            firstLyricCueMs = null,
            trackDomain = ling.domain,
            linguisticProfile = ctx.linguisticProfile ?: UserLinguisticProfile(),
            dominantMode = p2Ctx.modeDistribution.dominantMode,
        )
        return PredictiveComplexityEstimator.predictiveFluencyFit(
            priorComplexityH = h,
            exposureCount = entry?.exposureCount ?: 0,
            traits = p2Ctx.traitProfile,
            modes = p2Ctx.modeDistribution,
            policy = p2Ctx.policyVector,
        ).toDouble()
    }

    private fun evaluateSlowBurnReintroBoost(ctx: ScoringContext, item: MergedCandidate): Double {
        if (!ctx.config.pillar2.enabled || !ctx.config.pillar2.enableSlowBurnPatience) return 0.0
        val p2Ctx = ctx.pillar2Context ?: return 0.0
        val ledger = ctx.pillar2State?.lifecycleLedger ?: return 0.0
        return ledger.slowBurnReintroBoost(
            trackId = item.primary.trackKey.value,
            nowEpochMs = ctx.nowEpochMs,
            modes = p2Ctx.modeDistribution,
            policy = p2Ctx.policyVector,
            traits = p2Ctx.traitProfile,
        ).toDouble()
    }

    private fun evaluateCrossClusterBridgeBonus(ctx: ScoringContext, item: MergedCandidate): Double {
        if (!ctx.config.pillar2.enabled || !ctx.config.pillar2.enableAntiFilterBubble) return 0.0
        val p2Ctx = ctx.pillar2Context ?: return 0.0
        val modes = p2Ctx.modeDistribution
        if (modes.cognitiveBandwidth < 0.55f) return 0.0
        val diversity = ctx.pillar2State?.diversityHealth ?: return 0.0
        val effBreadth = diversity.effectiveBreadth(p2Ctx.policyVector.crossDomainBreadth, modes)
        if (effBreadth <= 0f) return 0.0

        val track = item.primary
        val hasGraphBridge = track.artistIds.any { aid ->
            ctx.taste.relatedArtistGraph.entries.any { (src, rels) ->
                aid in rels && (ctx.taste.artistScores[src] ?: 0.0) > 0.0
            }
        } || !ctx.taste.coPlayNeighbors[track.trackKey].isNullOrEmpty()
        if (!hasGraphBridge) return 0.0

        val underrep = diversity.underrepresentedClusterScore(
            genres = track.genres.map { it.value },
            releaseYear = track.audioFeatures?.releaseYear,
        )
        return (0.55f * effBreadth * underrep).coerceIn(0f, 0.55f).toDouble()
    }

    private fun resolveCandidateLinguistic(
        item: CandidateItem,
        userProfile: UserLinguisticProfile? = null,
    ): TrackLinguisticDescriptor {
        val script = ScriptDetector.detect(item.title)
        val surface = TrackSurfaceFacts(
            titleNormalized = item.title,
            artistNormalized = item.artistNames.firstOrNull(),
            albumNormalized = item.albumName,
            lyricsDominantScript = script,
        )
        return LinguisticDomainResolver.resolve(
            surfaceFacts = surface,
            artistIds = item.artistIds,
            artistTable = emptyArtistTable,
            sessionRecentDomains = emptyList(),
            userProfile = userProfile ?: UserLinguisticProfile(),
        )
    }

    private val emptyArtistTable = ArtistLanguageTable()

    private fun saturate(x: Double, scale: Double): Double {
        if (x <= 0.0) return 0.0
        return x / (x + scale)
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

    companion object {
        private const val MS_PER_HOUR = 3_600_000.0
    }
}
