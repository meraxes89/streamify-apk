package com.streamify.brain.taste

import com.streamify.brain.api.AcousticProfile
import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.AudioFeatures
import com.streamify.brain.api.GenreId
import com.streamify.brain.api.InitiationSource
import com.streamify.brain.api.Signal
import com.streamify.brain.api.SituationalModeDistribution
import com.streamify.brain.api.TrackKey
import com.streamify.brain.config.HomeBrainConfig
import com.streamify.brain.policy.SessionModeDistribution
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Short-horizon live listening state derived deterministically from the tail of `SignalLog`.
 * Captures active mood/acoustic anchors, skip-streak velocity, obsession-protected tracks,
 * and utility-audio quarantine without mutating long-term `TasteSnapshot` priors.
 */
internal data class SessionContext(
    val activeAnchorTracks: List<TrackKey> = emptyList(),
    val activeAnchorArtists: Set<ArtistId> = emptySet(),
    val activeAnchorGenres: Set<GenreId> = emptySet(),
    val activeAcousticCentroid: AcousticProfile? = null,
    val skipStreakCount: Int = 0,
    val skipStreakTemperature: Double = 0.0,
    val familiarSkipStreakCount: Int = 0,
    val familiarSkipTemperature: Double = 0.0,
    val discoverySkipStreakCount: Int = 0,
    val discoverySkipTemperature: Double = 0.0,
    val obsessionProtectedTracks: Set<TrackKey> = emptySet(),
    val utilityQuarantinedArtists: Set<ArtistId> = emptySet(),
    val modeDistribution: SessionModeDistribution = SessionModeDistribution(),
    val situationalModes: SituationalModeDistribution? = null,
    val activeLoopTrackId: String? = null,
) {
    val isActive: Boolean
        get() = activeAnchorTracks.isNotEmpty() || skipStreakCount > 0
}

internal object SessionContextAnalyzer {
    private const val MS_PER_MINUTE = 60_000L
    private const val MS_PER_HOUR = 3_600_000L
    private const val FAST_SKIP_MS = 18_000L
    private const val UTILITY_ARTIST_PLAY_THRESHOLD = 6

    fun analyze(
        tailSignals: List<Signal>,
        trackFeatures: Map<TrackKey, AudioFeatures>,
        nowEpochMs: Long,
        config: HomeBrainConfig,
        familiarTracks: Set<TrackKey> = emptySet(),
        previousModes: SessionModeDistribution? = null,
    ): SessionContext {
        if (tailSignals.isEmpty()) return SessionContext()

        val baseMinutes = config.decay.sessionWindowMinutes.coerceAtLeast(5)
        val sortedRecent = tailSignals.filter { it.atEpochMs <= nowEpochMs }.sortedBy { it.atEpochMs }
        val maxSpanMs = 150L * MS_PER_MINUTE
        val effectiveHorizonMinutes = computeEffectiveHorizonMinutes(sortedRecent, nowEpochMs, baseMinutes, maxSpanMs)
        val sessionCutoff = nowEpochMs - effectiveHorizonMinutes * MS_PER_MINUTE
        val obsessionCutoff = nowEpochMs - (config.fatigue.obsessionGraceWindowHours * MS_PER_HOUR).toLong()

        val deliberateSessionPlays = ArrayList<Signal.Played>()
        val artistSessionTotalPlays = HashMap<ArtistId, Int>()
        val artistAutoplayPlays = HashMap<ArtistId, Int>()
        val deliberateCounts72h = HashMap<TrackKey, Int>()
        var skipStreak = 0
        var familiarSkipStreak = 0
        var discoverySkipStreak = 0

        for (sig in tailSignals) {
            if (sig.atEpochMs > nowEpochMs) continue

            if (sig.atEpochMs >= obsessionCutoff) {
                when (sig) {
                    is Signal.Played -> {
                        if (sig.initiationSource != InitiationSource.AUTOPLAY) {
                            deliberateCounts72h[sig.trackKey] = (deliberateCounts72h[sig.trackKey] ?: 0) + 1
                        }
                    }
                    is Signal.QueuePromoted -> {
                        deliberateCounts72h[sig.trackKey] = (deliberateCounts72h[sig.trackKey] ?: 0) + 1
                    }
                    else -> Unit
                }
            }

            if (sig.atEpochMs < sessionCutoff) continue

            when (sig) {
                is Signal.Played -> {
                    skipStreak = 0
                    familiarSkipStreak = 0
                    discoverySkipStreak = 0
                    if (sig.initiationSource != InitiationSource.AUTOPLAY) {
                        deliberateSessionPlays.add(sig)
                    }
                    for (artist in sig.artistIds) {
                        artistSessionTotalPlays[artist] = (artistSessionTotalPlays[artist] ?: 0) + 1
                        if (sig.initiationSource == InitiationSource.AUTOPLAY || sig.initiationSource == InitiationSource.UNKNOWN) {
                            artistAutoplayPlays[artist] = (artistAutoplayPlays[artist] ?: 0) + 1
                        }
                    }
                }
                is Signal.Skipped -> {
                    if (sig.exitReason == com.streamify.brain.api.ExitReason.PLAYBACK_ERROR) continue
                    val ratio = if (sig.durationMs > 0L) sig.playedMs.toDouble() / sig.durationMs.toDouble() else 0.0
                    if (sig.playedMs <= FAST_SKIP_MS && ratio < config.weights.earlySkipMaxRatio) {
                        skipStreak++
                        if (sig.trackKey in familiarTracks) {
                            familiarSkipStreak++
                            discoverySkipStreak = 0
                        } else {
                            discoverySkipStreak++
                            familiarSkipStreak = 0
                        }
                    } else if (ratio >= config.weights.satisfiedOutroMinRatio) {
                        skipStreak = 0
                        familiarSkipStreak = 0
                        discoverySkipStreak = 0
                    }
                }
                is Signal.QueueEvicted -> {
                    skipStreak++
                    if (sig.trackKey in familiarTracks) familiarSkipStreak++ else discoverySkipStreak++
                }
                is Signal.QueuePromoted,
                is Signal.Liked,
                -> {
                    if (sig !is Signal.Liked || sig.isLiked) {
                        skipStreak = 0
                        familiarSkipStreak = 0
                        discoverySkipStreak = 0
                    }
                }
                else -> Unit
            }
        }

        val recentAnchors = deliberateSessionPlays.takeLast(3).reversed()
        val anchorTracks = recentAnchors.map { it.trackKey }.distinct()
        val anchorArtists = recentAnchors.flatMapTo(LinkedHashSet()) { it.artistIds }
        val anchorGenres = recentAnchors.flatMapTo(LinkedHashSet()) { it.genres }

        var bpmSum = 0.0
        var bpmCount = 0
        var loudSum = 0.0
        var loudCount = 0
        for (play in recentAnchors) {
            val feat = trackFeatures[play.trackKey] ?: continue
            feat.bpm?.takeIf { it in 35..240 }?.let {
                bpmSum += it
                bpmCount++
            }
            feat.loudnessDb?.toDouble()?.takeIf { it in -40.0..5.0 }?.let {
                loudSum += it
                loudCount++
            }
        }
        val centroid = if (bpmCount > 0 || loudCount > 0) {
            AcousticProfile(
                preferredBpmCenter = if (bpmCount > 0) bpmSum / bpmCount else null,
                preferredLoudnessDb = if (loudCount > 0) loudSum / loudCount else null,
                sampleCount = maxOf(bpmCount, loudCount),
            )
        } else {
            null
        }

        val obsessionProtected = deliberateCounts72h.entries
            .filter { it.value >= config.fatigue.obsessionMinDeliberatePlays }
            .mapTo(HashSet()) { it.key }

        val quarantined = artistSessionTotalPlays.entries
            .filter { (artist, total) ->
                val passive = artistAutoplayPlays[artist] ?: 0
                total >= UTILITY_ARTIST_PLAY_THRESHOLD && passive * 2 >= total
            }
            .mapTo(HashSet()) { it.key }

        val temperature = (skipStreak.toDouble() / 3.0).coerceIn(0.0, 1.0)
        val familiarTemp = (familiarSkipStreak.toDouble() / 3.0).coerceIn(0.0, 1.0)
        val discoveryTemp = (discoverySkipStreak.toDouble() / 3.0).coerceIn(0.0, 1.0)

        val sessionEvents = sortedRecent.filter { it.atEpochMs >= sessionCutoff }
        val modes = computeModeDistribution(
            sessionEvents = sessionEvents,
            familiarTracks = familiarTracks,
            skipStreakTemperature = temperature,
            familiarSkipTemp = familiarTemp,
            discoverySkipTemp = discoveryTemp,
            effectiveHorizonMinutes = effectiveHorizonMinutes,
            previousModes = previousModes,
        )

        return SessionContext(
            activeAnchorTracks = anchorTracks,
            activeAnchorArtists = anchorArtists,
            activeAnchorGenres = anchorGenres,
            activeAcousticCentroid = centroid,
            skipStreakCount = skipStreak,
            skipStreakTemperature = temperature,
            familiarSkipStreakCount = familiarSkipStreak,
            familiarSkipTemperature = familiarTemp,
            discoverySkipStreakCount = discoverySkipStreak,
            discoverySkipTemperature = discoveryTemp,
            obsessionProtectedTracks = obsessionProtected,
            utilityQuarantinedArtists = quarantined,
            modeDistribution = modes,
        )
    }

    private fun computeEffectiveHorizonMinutes(
        sortedRecent: List<Signal>,
        nowEpochMs: Long,
        baseMinutes: Int,
        maxSpanMs: Long,
    ): Int {
        if (sortedRecent.isEmpty()) return baseMinutes
        val idleCutoff = nowEpochMs - 25L * MS_PER_MINUTE
        val recentTail = sortedRecent.filter { it.atEpochMs >= nowEpochMs - maxSpanMs }
        if (recentTail.isEmpty()) return 15

        // Walk backward to find continuous unbroken playback chain (gaps <= 25 min)
        var chainStart = recentTail.last().atEpochMs
        var fastSkipsInTail = 0
        var lastAt = nowEpochMs
        for (i in recentTail.indices.reversed()) {
            val s = recentTail[i]
            if (lastAt - s.atEpochMs > 25L * MS_PER_MINUTE) break
            chainStart = s.atEpochMs
            lastAt = s.atEpochMs
            if (s is Signal.Skipped && s.playedMs <= FAST_SKIP_MS) {
                fastSkipsInTail++
            }
        }
        if (recentTail.last().atEpochMs < idleCutoff) {
            return 15
        }
        if (fastSkipsInTail >= 3) {
            return 12
        }
        val spanMinutes = ((nowEpochMs - chainStart) / MS_PER_MINUTE).toInt()
        return max(baseMinutes, spanMinutes.coerceAtMost(150))
    }

    private fun computeModeDistribution(
        sessionEvents: List<Signal>,
        familiarTracks: Set<TrackKey>,
        skipStreakTemperature: Double,
        familiarSkipTemp: Double,
        discoverySkipTemp: Double,
        effectiveHorizonMinutes: Int,
        previousModes: SessionModeDistribution?,
    ): SessionModeDistribution {
        var playCount = 0
        var deliberateCount = 0
        var autoplayCount = 0
        var unfamiliarCompleted = 0
        var fastSkipCount = 0
        val distinctArtists = HashSet<ArtistId>()

        for (s in sessionEvents) {
            when (s) {
                is Signal.Played -> {
                    playCount++
                    distinctArtists.addAll(s.artistIds)
                    when (s.initiationSource) {
                        InitiationSource.AUTOPLAY -> autoplayCount++
                        InitiationSource.USER_TAP_SHELF,
                        InitiationSource.SEARCH,
                        InitiationSource.LIBRARY,
                        InitiationSource.QUEUE_MANUAL,
                        InitiationSource.REPEAT,
                        -> deliberateCount++
                        InitiationSource.UNKNOWN -> Unit
                    }
                    if (s.trackKey !in familiarTracks && s.playedMs >= 30_000L) {
                        unfamiliarCompleted++
                    }
                }
                is Signal.Skipped -> {
                    if (s.playedMs <= FAST_SKIP_MS) fastSkipCount++
                }
                else -> Unit
            }
        }

        val totalActive = (playCount + fastSkipCount).coerceAtLeast(1)
        val nEvents = sessionEvents.count { it is Signal.Played || it is Signal.Skipped || it is Signal.QueuePromoted || it is Signal.QueueEvicted }
        val confidence = (1.0 - exp(-nEvents.toDouble() / 3.0)).coerceIn(0.0, 1.0)

        val artistConcentration = if (playCount > 0 && distinctArtists.isNotEmpty()) {
            (1.0 - (distinctArtists.size.toDouble() - 1.0) / playCount.toDouble()).coerceIn(0.0, 1.0)
        } else {
            0.0
        }
        val skipRatio = fastSkipCount.toDouble() / totalActive.toDouble()
        val deliberateRatio = deliberateCount.toDouble() / playCount.coerceAtLeast(1).toDouble()
        val autoplayRatio = autoplayCount.toDouble() / playCount.coerceAtLeast(1).toDouble()
        val discoverySuccess = unfamiliarCompleted.toDouble() / playCount.coerceAtLeast(1).toDouble()

        val focusLogit = 1.8 * artistConcentration + 0.8 * (1.0 - skipRatio) - 1.5 * skipStreakTemperature
        val discoverLogit = 1.6 * deliberateRatio + 1.4 * discoverySuccess - 0.8 * artistConcentration - 0.8 * discoverySkipTemp
        val leanBackLogit = 1.8 * autoplayRatio + 0.7 * (1.0 - skipRatio) - 1.0 * skipStreakTemperature
        val surfLogit = 2.4 * skipStreakTemperature + 1.5 * skipRatio + 0.6 * (familiarSkipTemp + discoverySkipTemp)

        val maxLogit = maxOf(focusLogit, discoverLogit, leanBackLogit, surfLogit)
        val eFocus = exp(focusLogit - maxLogit)
        val eDiscover = exp(discoverLogit - maxLogit)
        val eLeanBack = exp(leanBackLogit - maxLogit)
        val eSurf = exp(surfLogit - maxLogit)
        val sum = (eFocus + eDiscover + eLeanBack + eSurf).coerceAtLeast(1e-9)

        var mFocus = eFocus / sum
        var mDiscover = eDiscover / sum
        var mLeanBack = eLeanBack / sum
        var mSurf = eSurf / sum

        if (previousModes != null && previousModes.confidence > 0.0) {
            mFocus = 0.65 * mFocus + 0.35 * previousModes.focus
            mDiscover = 0.65 * mDiscover + 0.35 * previousModes.discovery
            mLeanBack = 0.65 * mLeanBack + 0.35 * previousModes.leanBack
            mSurf = 0.65 * mSurf + 0.35 * previousModes.surfing
            val emaSum = (mFocus + mDiscover + mLeanBack + mSurf).coerceAtLeast(1e-9)
            mFocus /= emaSum
            mDiscover /= emaSum
            mLeanBack /= emaSum
            mSurf /= emaSum
        }

        return SessionModeDistribution(
            focus = mFocus,
            discovery = mDiscover,
            leanBack = mLeanBack,
            surfing = mSurf,
            confidence = confidence,
            effectiveHorizonMinutes = effectiveHorizonMinutes,
        )
    }

    fun l1Distance(a: SessionModeDistribution, b: SessionModeDistribution): Double =
        abs(a.focus - b.focus) + abs(a.discovery - b.discovery) + abs(a.leanBack - b.leanBack) + abs(a.surfing - b.surfing)

    /** Logarithmic cap on per-session mass so marathon utility loops cannot drown long-term taste. */
    fun capSessionMass(rawCount: Int): Double =
        if (rawCount <= 0) 0.0 else ln(1.0 + rawCount.toDouble())
}
