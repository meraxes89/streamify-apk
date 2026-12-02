package com.streamify.brain.taste

import com.streamify.brain.api.AcousticProfile
import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.AudioFeatures
import com.streamify.brain.api.GenreId
import com.streamify.brain.api.InitiationSource
import com.streamify.brain.api.Signal
import com.streamify.brain.api.TrackKey
import com.streamify.brain.config.HomeBrainConfig
import kotlin.math.ln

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
    ): SessionContext {
        if (tailSignals.isEmpty()) return SessionContext()

        val sessionCutoff = nowEpochMs - config.decay.sessionWindowMinutes.coerceAtLeast(5) * MS_PER_MINUTE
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
        )
    }

    /** Logarithmic cap on per-session mass so marathon utility loops cannot drown long-term taste. */
    fun capSessionMass(rawCount: Int): Double =
        if (rawCount <= 0) 0.0 else ln(1.0 + rawCount.toDouble())
}
