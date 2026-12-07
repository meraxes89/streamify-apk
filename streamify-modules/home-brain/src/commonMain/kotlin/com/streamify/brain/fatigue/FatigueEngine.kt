package com.streamify.brain.fatigue

import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.ExposureLifecycleState
import com.streamify.brain.api.SituationalMode
import com.streamify.brain.api.TrackKey
import com.streamify.brain.api.UtilityScope
import com.streamify.brain.config.FatiguePolicy
import com.streamify.brain.config.Pillar2Config
import com.streamify.brain.pillar2.Pillar2PersistedState
import com.streamify.brain.spi.ExposureKind
import com.streamify.brain.spi.ExposureRecord
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.pow

internal class FatigueEngine {
    /**
     * @param artistNameResolver maps canonical artist keys (see
     *   [com.streamify.brain.spi.IdentityResolver.canonicalArtistKeys]) of the scored track to the
     *   canonical keys its played artists map to. When null, fatigue matches artist IDs only
     *   (legacy behavior). Supplying it lets `recentArtistCooldownMinutes` fire across
     *   Topic/official channel IDs and bare names of the same human artist.
     */
    fun multiplier(
        trackKey: TrackKey,
        artistIds: List<ArtistId>,
        exposures: List<ExposureRecord>,
        nowEpochMs: Long,
        policy: FatiguePolicy,
        artistKeysResolver: (() -> Set<String>)? = null,
        obsessionProtectedTracks: Set<TrackKey> = emptySet(),
        pillar2State: Pillar2PersistedState? = null,
        activeSituationalMode: SituationalMode? = null,
        utilityScope: UtilityScope = UtilityScope.NONE,
        pillar2Config: Pillar2Config = Pillar2Config(),
    ): Double {
        val entry = if (pillar2Config.enabled) {
            pillar2State?.lifecycleLedger?.entryFor(trackKey.value)
        } else {
            null
        }
        val isActiveHyperfocusLoop = pillar2Config.enabled &&
            pillar2Config.enableEarwormBurnoutSplit &&
            pillar2State?.repeatGapTracker?.activeLoopTrackId == trackKey.value
        val inLoopLeisureCooldown = pillar2Config.enabled &&
            pillar2Config.enableEarwormBurnoutSplit &&
            !isActiveHyperfocusLoop &&
            utilityScope == UtilityScope.NONE &&
            (entry?.loopCooldownUntilEpochMs ?: 0L) > nowEpochMs
        val inBurnoutRecovery = pillar2Config.enabled &&
            pillar2Config.enableEarwormBurnoutSplit &&
            entry?.state == ExposureLifecycleState.SATIATING_EARWORM &&
            nowEpochMs < entry.burnoutCooldownUntilEpochMs
        val isEudaimonic = pillar2Config.enabled &&
            pillar2Config.enableEarwormBurnoutSplit &&
            entry?.state == ExposureLifecycleState.EUDAIMONIC_ANCHOR
        val isSlowBurnIncubating = pillar2Config.enabled &&
            pillar2Config.enableSlowBurnPatience &&
            entry?.state == ExposureLifecycleState.SLOW_BURN_INCUBATING

        if (isActiveHyperfocusLoop) return 1.0
        if (exposures.isEmpty() && !inBurnoutRecovery && !inLoopLeisureCooldown) return 1.0

        val isObsessionProtected = trackKey in obsessionProtectedTracks
        val effectiveEchoPolicy = if (isEudaimonic && activeSituationalMode in EUDAIMONIC_SHORT_ECHO_MODES) {
            policy.copy(recentPlayCooldownHours = minOf(policy.recentPlayCooldownHours, 2.0))
        } else {
            policy
        }

        val rawEcho = computeEchoFactor(trackKey, artistIds, exposures, nowEpochMs, effectiveEchoPolicy, artistKeysResolver)
        val fEcho = when {
            isObsessionProtected -> 1.0
            isEudaimonic && activeSituationalMode in EUDAIMONIC_SHORT_ECHO_MODES -> max(rawEcho, 0.80)
            else -> rawEcho
        }

        val rawOverplay = if (isObsessionProtected) {
            1.0
        } else {
            computeOverplayFactor(trackKey, exposures, nowEpochMs, policy)
        }
        val fOverplay = when {
            inBurnoutRecovery -> minOf(rawOverplay, 0.08)
            inLoopLeisureCooldown -> minOf(rawOverplay, 0.15)
            isEudaimonic -> max(rawOverplay, 0.65)
            else -> rawOverplay
        }

        val fImpression = if (isSlowBurnIncubating) {
            if ((entry?.exploratoryIgnoredImpressions ?: 0) >= 6) 0.0 else 1.0
        } else {
            computeImpressionFactor(trackKey, exposures, nowEpochMs, policy)
        }

        return (fEcho * fOverplay * fImpression).coerceIn(0.0, 1.0)
    }

    /**
     * Short-term satiation `S` in `0..1`, the single source consumed by the affect layer's
     * optimal-arousal utility. Derived from [multiplier] so recency, overplay and ignored
     * impressions are never modelled twice.
     */
    fun satiation(
        trackKey: TrackKey,
        artistIds: List<ArtistId>,
        exposures: List<ExposureRecord>,
        nowEpochMs: Long,
        policy: FatiguePolicy,
        artistKeysResolver: (() -> Set<String>)? = null,
        obsessionProtectedTracks: Set<TrackKey> = emptySet(),
        pillar2State: Pillar2PersistedState? = null,
        activeSituationalMode: SituationalMode? = null,
        utilityScope: UtilityScope = UtilityScope.NONE,
        pillar2Config: Pillar2Config = Pillar2Config(),
    ): Double = (1.0 - multiplier(
        trackKey = trackKey,
        artistIds = artistIds,
        exposures = exposures,
        nowEpochMs = nowEpochMs,
        policy = policy,
        artistKeysResolver = artistKeysResolver,
        obsessionProtectedTracks = obsessionProtectedTracks,
        pillar2State = pillar2State,
        activeSituationalMode = activeSituationalMode,
        utilityScope = utilityScope,
        pillar2Config = pillar2Config,
    )).coerceIn(0.0, 1.0)

    /**
     * Rested-favorite revival bonus (`B_rested`): tracks with strong lifetime affinity that
     * haven't been played in [FatiguePolicy.restedMinDaysSincePlay]..[FatiguePolicy.restedMaxDaysSincePlay]
     * days sit at peak emotional revival utility rather than being decayed away.
     */
    fun restedRevivalBonus(
        trackKey: TrackKey,
        lifetimeAffinity: Double,
        exposures: List<ExposureRecord>,
        nowEpochMs: Long,
        policy: FatiguePolicy,
        isMemoryMuted: Boolean = false,
        meamResurfacingMultiplier: Double = 1.0,
    ): Double {
        if (isMemoryMuted || meamResurfacingMultiplier <= 0.0) return 0.0
        if (lifetimeAffinity < policy.restedMinLifetimeAffinity || policy.restedRevivalBoost <= 0.0) {
            return 0.0
        }
        var latestPlayMs = Long.MIN_VALUE
        for (rec in exposures) {
            if (rec.kind == ExposureKind.PLAYED && rec.trackKey == trackKey && rec.atEpochMs <= nowEpochMs) {
                if (rec.atEpochMs > latestPlayMs) latestPlayMs = rec.atEpochMs
            }
        }
        if (latestPlayMs == Long.MIN_VALUE) return 0.0
        val daysSince = (nowEpochMs - latestPlayMs).coerceAtLeast(0L).toDouble() / MS_PER_DAY
        if (daysSince < policy.restedMinDaysSincePlay || daysSince > policy.restedMaxDaysSincePlay) {
            return 0.0
        }
        val affinityScale = (lifetimeAffinity / (lifetimeAffinity + 2.0)).coerceIn(0.0, 1.0)
        return policy.restedRevivalBoost * affinityScale * meamResurfacingMultiplier.coerceIn(0.0, 1.0)
    }

    private fun computeEchoFactor(
        trackKey: TrackKey,
        artistIds: List<ArtistId>,
        exposures: List<ExposureRecord>,
        nowEpochMs: Long,
        policy: FatiguePolicy,
        artistKeysResolver: (() -> Set<String>)?,
    ): Double {
        val trackCooldownMs = (policy.recentPlayCooldownHours * MS_PER_HOUR).toLong()
        val artistCooldownMs = (policy.recentArtistCooldownMinutes * MS_PER_MINUTE).toLong()

        var latestTrackPlayMs: Long? = null
        var latestArtistPlayMs: Long? = null

        // Canonical artist keys of the scored track (from the identity resolver when supplied):
        // name-derived ("nm:<norm>") and id-derived (lowercased channel id) keys. Play records
        // canonicalize the same way (and can carry "nm:" pseudo-ids when the player knew only a
        // name), so a Topic-channel play cools down the same human artist's official-channel
        // tracks and vice versa.
        val candidateKeys: Set<String> by lazy { artistKeysResolver?.invoke().orEmpty() }

        for (rec in exposures) {
            if (rec.kind != ExposureKind.PLAYED || rec.atEpochMs > nowEpochMs) continue
            if (rec.trackKey == trackKey) {
                if (latestTrackPlayMs == null || rec.atEpochMs > latestTrackPlayMs) {
                    latestTrackPlayMs = rec.atEpochMs
                }
            }
            val isDirectArtistMatch = artistIds.isNotEmpty() && rec.artistIds.any { it in artistIds }
            val isAliasArtistMatch = !isDirectArtistMatch &&
                candidateKeys.isNotEmpty() &&
                rec.artistIds.any { id ->
                    val raw = id.value.trim()
                    val key = when {
                        raw.isEmpty() -> null
                        raw.startsWith("nm:") -> raw
                        else -> raw.lowercase()
                    }
                    key != null && key in candidateKeys
                }
            if (isDirectArtistMatch || isAliasArtistMatch) {
                if (latestArtistPlayMs == null || rec.atEpochMs > latestArtistPlayMs) {
                    latestArtistPlayMs = rec.atEpochMs
                }
            }
        }

        val trackFactor = if (latestTrackPlayMs != null && trackCooldownMs > 0L) {
            val dt = (nowEpochMs - latestTrackPlayMs).coerceAtLeast(0L)
            if (policy.smoothCurvesEnabled) {
                FatigueCurves.echoRefractory(
                    deltaMs = dt,
                    tauMs = trackCooldownMs.toDouble() * 0.5,
                    alpha = 1.0 - policy.recentPlayCooldownFloor,
                    floor = policy.recentPlayCooldownFloor,
                )
            } else if (dt < trackCooldownMs) {
                val progress = dt.toDouble() / trackCooldownMs.toDouble()
                policy.recentPlayCooldownFloor + (1.0 - policy.recentPlayCooldownFloor) * progress
            } else {
                1.0
            }
        } else {
            1.0
        }

        val artistFactor = if (latestArtistPlayMs != null && artistCooldownMs > 0L) {
            val dt = (nowEpochMs - latestArtistPlayMs).coerceAtLeast(0L)
            if (policy.smoothCurvesEnabled) {
                FatigueCurves.echoRefractory(
                    deltaMs = dt,
                    tauMs = artistCooldownMs.toDouble() * 0.5,
                    alpha = 1.0 - policy.recentArtistCooldownFactor,
                    floor = policy.recentArtistCooldownFactor,
                )
            } else if (dt < artistCooldownMs) {
                val progress = dt.toDouble() / artistCooldownMs.toDouble()
                policy.recentArtistCooldownFactor + (1.0 - policy.recentArtistCooldownFactor) * progress
            } else {
                1.0
            }
        } else {
            1.0
        }

        return minOf(trackFactor, artistFactor).coerceIn(0.0, 1.0)
    }

    private fun computeOverplayFactor(
        trackKey: TrackKey,
        exposures: List<ExposureRecord>,
        nowEpochMs: Long,
        policy: FatiguePolicy,
    ): Double {
        val windowMs = (policy.overplayWindowHours * MS_PER_HOUR).toLong()
        val cutoff = nowEpochMs - windowMs
        if (policy.smoothCurvesEnabled) {
            val halfLifeMs = max(1.0, windowMs.toDouble() * 0.5)
            var nEff = 0.0
            for (rec in exposures) {
                if (rec.kind == ExposureKind.PLAYED &&
                    rec.trackKey == trackKey &&
                    rec.atEpochMs in cutoff..nowEpochMs
                ) {
                    val age = (nowEpochMs - rec.atEpochMs).coerceAtLeast(0L).toDouble()
                    nEff += exp(-age / halfLifeMs)
                }
            }
            return FatigueCurves.overplayInvertedU(
                nEff = nEff,
                muOver = policy.overplayMu,
                sigmaOver = policy.overplaySigma,
            )
        }
        var plays = 0
        for (rec in exposures) {
            if (rec.kind == ExposureKind.PLAYED &&
                rec.trackKey == trackKey &&
                rec.atEpochMs in cutoff..nowEpochMs
            ) {
                plays++
            }
        }
        if (plays < policy.overplaySoftThreshold) return 1.0
        val excess = (plays - policy.overplaySoftThreshold + 1).coerceAtLeast(1)
        return policy.overplayDecayPerExtraPlay.coerceIn(0.05, 1.0).pow(excess.toDouble())
    }

    private fun computeImpressionFactor(
        trackKey: TrackKey,
        exposures: List<ExposureRecord>,
        nowEpochMs: Long,
        policy: FatiguePolicy,
    ): Double {
        val impressionWindowMs = (policy.impressionWindowHours * MS_PER_HOUR).toLong()
        val muteWindowMs = (policy.ignoredImpressionMuteHours * MS_PER_HOUR).toLong()
        val lookbackMs = max(impressionWindowMs, muteWindowMs)
        val lookbackCutoff = nowEpochMs - lookbackMs
        val decayCutoff = nowEpochMs - impressionWindowMs

        var latestPlayMs = Long.MIN_VALUE
        for (rec in exposures) {
            if (rec.kind == ExposureKind.PLAYED && rec.trackKey == trackKey && rec.atEpochMs <= nowEpochMs) {
                if (rec.atEpochMs > latestPlayMs) latestPlayMs = rec.atEpochMs
            }
        }

        if (policy.smoothCurvesEnabled) {
            val halfLifeMs = max(1.0, impressionWindowMs.toDouble() * 0.5)
            var eIgnored = 0.0
            for (rec in exposures) {
                if (rec.kind != ExposureKind.IMPRESSED || rec.trackKey != trackKey) continue
                if (rec.atEpochMs > nowEpochMs || rec.atEpochMs <= latestPlayMs) continue
                if (rec.atEpochMs < decayCutoff) continue
                val examined = rec.visibleFraction >= 0.50f && rec.dwellMs >= 600L
                if (!examined) continue
                val age = (nowEpochMs - rec.atEpochMs).coerceAtLeast(0L).toDouble()
                eIgnored += exp(-age / halfLifeMs)
            }
            return FatigueCurves.impressionDecay(
                eIgnored = eIgnored,
                e0 = policy.impressionGraceCount,
                lambdaImp = policy.impressionLambda,
                floor = policy.impressionFloor,
            )
        }

        var ignoredInMuteWindow = 0
        var latestIgnoredMs = Long.MIN_VALUE
        var ignoredInDecayWindow = 0

        for (rec in exposures) {
            if (rec.kind != ExposureKind.IMPRESSED || rec.trackKey != trackKey) continue
            if (rec.atEpochMs > nowEpochMs || rec.atEpochMs <= latestPlayMs) continue
            if (rec.atEpochMs >= lookbackCutoff) {
                ignoredInMuteWindow++
                if (rec.atEpochMs > latestIgnoredMs) latestIgnoredMs = rec.atEpochMs
            }
            if (rec.atEpochMs >= decayCutoff) {
                ignoredInDecayWindow++
            }
        }

        if (ignoredInMuteWindow >= policy.maxIgnoredImpressionsBeforeMute &&
            latestIgnoredMs >= nowEpochMs - muteWindowMs
        ) {
            return 0.0
        }

        if (ignoredInDecayWindow <= 0) return 1.0
        return policy.impressionDecayFactor.coerceIn(0.1, 1.0).pow(ignoredInDecayWindow.toDouble())
    }

    companion object {
        private const val MS_PER_MINUTE = 60_000L
        private const val MS_PER_HOUR = 3_600_000L
        private const val MS_PER_DAY = 86_400_000.0
        private val EUDAIMONIC_SHORT_ECHO_MODES = setOf(
            SituationalMode.EMOTIONAL_SOLACE,
            SituationalMode.AUTOBIOGRAPHICAL_TIME_TRAVEL,
            SituationalMode.BANDWIDTH_RECOVERY,
        )
    }
}
