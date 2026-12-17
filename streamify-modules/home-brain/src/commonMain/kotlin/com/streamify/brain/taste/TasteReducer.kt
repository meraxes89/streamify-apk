package com.streamify.brain.taste

import com.streamify.brain.api.ArtistId
import com.streamify.brain.api.AudioFeatures
import com.streamify.brain.api.CircadianBucket
import com.streamify.brain.api.DayType
import com.streamify.brain.api.GenreId
import com.streamify.brain.api.InitiationSource
import com.streamify.brain.api.PlaybackOriginKind
import com.streamify.brain.api.Signal
import com.streamify.brain.api.SignalEnvelope
import com.streamify.brain.api.SubjectRef
import com.streamify.brain.api.TasteSnapshot
import com.streamify.brain.api.TrackKey
import com.streamify.brain.config.HomeBrainConfig
import com.streamify.brain.policy.AttributedSignal
import com.streamify.brain.policy.DefaultPolicyReducer
import com.streamify.brain.policy.DefaultPolicyResolver
import com.streamify.brain.spi.PersistedAcousticAccumulator
import com.streamify.brain.spi.PersistedTasteState
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.math.abs
import kotlin.math.max

internal object TasteReducer {
    const val TASTE_MODEL_VERSION: Int = 1

    fun foldAll(
        initialState: PersistedTasteState,
        envelopes: List<SignalEnvelope>,
        config: HomeBrainConfig,
        coroutineContext: CoroutineContext = EmptyCoroutineContext,
    ): PersistedTasteState {
        var state = initialState
        for (envelope in envelopes) {
            coroutineContext.ensureActive()
            state = foldOne(state, envelope, config)
        }
        return state
    }

    fun foldOne(
        state: PersistedTasteState,
        envelope: SignalEnvelope,
        config: HomeBrainConfig,
    ): PersistedTasteState {
        val signal = envelope.signal
        if (envelope.cursor <= state.cursor) return state
        if ((signal is Signal.Played && signal.origin.kind == PlaybackOriginKind.BLEND) ||
            (signal is Signal.Skipped && signal.origin.kind == PlaybackOriginKind.BLEND)
        ) {
            return state.copy(cursor = envelope.cursor)
        }

        // Seed dual-basis maps from legacy trackPlayWeights before decaying so fast/slow
        // half-lives diverge immediately on the first post-migration fold.
        val seededState = if (
            (state.trackPlayFastWeights.isEmpty() || state.trackPlaySlowWeights.isEmpty()) &&
            state.trackPlayWeights.isNotEmpty()
        ) {
            state.copy(
                trackPlayFastWeights = state.trackPlayFastWeights.ifEmpty { state.trackPlayWeights },
                trackPlaySlowWeights = state.trackPlaySlowWeights.ifEmpty { state.trackPlayWeights },
            )
        } else {
            state
        }

        var next = if (seededState.lastFoldEpochMs == 0L) {
            seededState.copy(cursor = envelope.cursor, lastFoldEpochMs = signal.atEpochMs)
        } else if (signal.atEpochMs > seededState.lastFoldEpochMs) {
            decayStateTo(seededState, signal.atEpochMs, config).copy(cursor = envelope.cursor)
        } else {
            seededState.copy(cursor = envelope.cursor)
        }

        val backdateMs = if (signal.atEpochMs < next.lastFoldEpochMs) {
            next.lastFoldEpochMs - signal.atEpochMs
        } else {
            0L
        }

        val trackPlay = next.trackPlayWeights.toMutableMap()
        val trackPlayFast = if (next.trackPlayFastWeights.isEmpty() && next.trackPlayWeights.isNotEmpty()) {
            next.trackPlayWeights.toMutableMap()
        } else {
            next.trackPlayFastWeights.toMutableMap()
        }
        val trackPlaySlow = if (next.trackPlaySlowWeights.isEmpty() && next.trackPlayWeights.isNotEmpty()) {
            next.trackPlayWeights.toMutableMap()
        } else {
            next.trackPlaySlowWeights.toMutableMap()
        }
        val trackSkip = next.trackSkipWeights.toMutableMap()
        val trackFav = next.trackFavWeights.toMutableMap()
        val artistW = next.artistWeights.toMutableMap()
        val genreW = next.genreWeights.toMutableMap()
        val albumW = next.albumWeights.toMutableMap()
        val trackArtists = next.trackArtists.toMutableMap()
        val trackGenres = next.trackGenres.toMutableMap()
        val artistGenres = next.artistGenres.mapValuesTo(HashMap()) { it.value.toMutableSet() }
        val relatedArtists = next.relatedArtists.mapValuesTo(HashMap()) { it.value.toMutableSet() }
        val coPlay = next.coPlayEdges.mapValuesTo(HashMap()) { it.value.toMutableMap() }
        val recentPlays = next.recentTrackPlayTimes.toMutableMap()
        val liked = next.likedTracks.toMutableSet()
        val vetoedTracks = next.vetoedTracks.toMutableMap()
        val vetoedArtists = next.vetoedArtists.toMutableMap()
        val vetoedTrackLabels = next.vetoedTrackLabels.toMutableMap()
        val vetoedArtistLabels = next.vetoedArtistLabels.toMutableMap()
        val circArtists = next.circadianArtists.mapValuesTo(HashMap()) { it.value.toMutableMap() }
        val circGenres = next.circadianGenres.mapValuesTo(HashMap()) { it.value.toMutableMap() }

        fun registerMetadata(trackKey: TrackKey, artists: List<ArtistId>, rawGenres: List<GenreId>): List<GenreId> {
            val explicitGenres = rawGenres
                .map { GenreId(it.value.trim().lowercase()) }
                .filter { it.value.isNotEmpty() }
            if (artists.isNotEmpty()) {
                val merged = ((trackArtists[trackKey] ?: emptyList()) + artists).distinct()
                trackArtists[trackKey] = merged
            }
            val effectiveGenres = if (explicitGenres.isNotEmpty()) {
                explicitGenres
            } else {
                artists.flatMap { artistGenres[it].orEmpty() }.distinct()
            }
            if (effectiveGenres.isNotEmpty()) {
                val merged = ((trackGenres[trackKey] ?: emptyList()) + effectiveGenres).distinct()
                trackGenres[trackKey] = merged
                if (explicitGenres.isNotEmpty()) {
                    for (a in artists) {
                        artistGenres.getOrPut(a) { LinkedHashSet() }.addAll(explicitGenres)
                    }
                }
            }
            return effectiveGenres
        }

        fun applyTrackDelta(
            trackKey: TrackKey,
            channel: WeightChannel,
            rawDelta: Double,
        ) {
            if (rawDelta == 0.0 || channel == WeightChannel.NONE) return
            val halfLife = when (channel) {
                WeightChannel.PLAY_POSITIVE -> config.decay.playHalfLifeDays
                WeightChannel.SKIP_PENALTY -> config.decay.earlySkipHalfLifeDays
                WeightChannel.FAVORITE -> config.decay.favoriteHalfLifeDays
                WeightChannel.NONE -> return
            }
            val scaled = rawDelta * WeightEvaluator.decayFactor(backdateMs, halfLife)
            val targetMap = when (channel) {
                WeightChannel.PLAY_POSITIVE -> trackPlay
                WeightChannel.SKIP_PENALTY -> trackSkip
                WeightChannel.FAVORITE -> trackFav
                WeightChannel.NONE -> return
            }
            val updated = (targetMap[trackKey] ?: 0.0) + scaled
            if (abs(updated) < 1e-6) targetMap.remove(trackKey) else targetMap[trackKey] = updated

            if (channel == WeightChannel.PLAY_POSITIVE) {
                val fastScaled = rawDelta * WeightEvaluator.decayFactor(backdateMs, config.adaptation.fastAffinityHalfLifeDays)
                val fastUpd = (trackPlayFast[trackKey] ?: 0.0) + fastScaled
                if (abs(fastUpd) < 1e-6) trackPlayFast.remove(trackKey) else trackPlayFast[trackKey] = fastUpd

                val slowScaled = rawDelta * WeightEvaluator.decayFactor(backdateMs, config.adaptation.slowAffinityHalfLifeDays)
                val slowUpd = (trackPlaySlow[trackKey] ?: 0.0) + slowScaled
                if (abs(slowUpd) < 1e-6) trackPlaySlow.remove(trackKey) else trackPlaySlow[trackKey] = slowUpd
            }
        }

        fun recordCircadian(
            bucket: CircadianBucket,
            artists: List<ArtistId>,
            rawGenres: List<GenreId>,
            positiveDelta: Double,
        ) {
            if (positiveDelta <= 0.0) return
            val decayed = positiveDelta * WeightEvaluator.decayFactor(backdateMs, config.decay.playHalfLifeDays)
            if (decayed <= 0.0) return
            if (artists.isNotEmpty()) {
                val bMap = circArtists.getOrPut(bucket) { HashMap() }
                for (a in artists) {
                    bMap[a] = (bMap[a] ?: 0.0) + decayed
                }
            }
            val cleanGenres = rawGenres.map { GenreId(it.value.trim().lowercase()) }.filter { it.value.isNotEmpty() }
            if (cleanGenres.isNotEmpty()) {
                val gMap = circGenres.getOrPut(bucket) { HashMap() }
                for (g in cleanGenres) {
                    gMap[g] = (gMap[g] ?: 0.0) + decayed
                }
            }
        }

        fun applyEngagementSignal(
            signal: Signal,
            trackKey: TrackKey,
            artistIds: List<ArtistId>,
            genres: List<GenreId>,
            circadianScale: Double,
        ) {
            val inferredGenres = registerMetadata(trackKey, artistIds, genres)
            val eval = WeightEvaluator.evaluate(signal, config.weights, null)
            applyTrackDelta(trackKey, eval.channel, eval.delta)
            if (circadianScale > 0.0 && eval.delta > 0.0 && eval.channel == WeightChannel.PLAY_POSITIVE) {
                recordCircadian(
                    bucket = CircadianBucket.fromHour(signal.localHourOfDay),
                    artists = artistIds,
                    rawGenres = inferredGenres,
                    positiveDelta = eval.delta * circadianScale,
                )
            }
        }

        var totalPlayMass = next.totalEffectivePlayMass
        var lastTrack = next.lastSessionTrack
        var lastTrackAt = next.lastSessionTrackAtMs
        var anchorArtists = next.anchorArtists
        var anchorGenres = next.anchorGenres
        var calibrationRev = next.calibrationRevision

        when (signal) {
            is Signal.Played -> {
                val inferredGenres = registerMetadata(signal.trackKey, signal.artistIds, signal.genres)
                val eval = WeightEvaluator.evaluate(signal, config.weights, recentPlays[signal.trackKey])
                applyTrackDelta(signal.trackKey, eval.channel, eval.delta)
                totalPlayMass += eval.effectivePlayMassDelta
                recentPlays[signal.trackKey] = max(recentPlays[signal.trackKey] ?: 0L, signal.atEpochMs)

                if (eval.effectivePlayMassDelta > 0.0) {
                    val alb = signal.albumId?.takeIf { it.isNotBlank() }
                    if (alb != null) {
                        val decayedAlb = eval.delta * WeightEvaluator.decayFactor(backdateMs, config.decay.playHalfLifeDays)
                        albumW[alb] = (albumW[alb] ?: 0.0) + decayedAlb
                    }
                    recordCircadian(
                        bucket = CircadianBucket.fromHour(signal.localHourOfDay),
                        artists = signal.artistIds,
                        rawGenres = inferredGenres,
                        positiveDelta = eval.delta,
                    )
                    val prev = lastTrack
                    val windowMs = config.graph.coPlayWindowMinutes * 60_000L
                    if (prev != null && prev != signal.trackKey &&
                        signal.initiationSource != InitiationSource.AUTOPLAY &&
                        signal.atEpochMs >= lastTrackAt &&
                        (signal.atEpochMs - lastTrackAt) <= windowMs
                    ) {
                        addCoPlayEdge(coPlay, prev, signal.trackKey, 1.0, config.graph.maxCoPlayNeighborsPerTrack)
                    }
                    if (signal.atEpochMs >= lastTrackAt) {
                        lastTrack = signal.trackKey
                        lastTrackAt = signal.atEpochMs
                    }
                }
            }

            is Signal.Skipped -> {
                val inferredGenres = registerMetadata(signal.trackKey, signal.artistIds, signal.genres)
                val eval = WeightEvaluator.evaluate(signal, config.weights, recentPlays[signal.trackKey])
                applyTrackDelta(signal.trackKey, eval.channel, eval.delta)
                totalPlayMass += eval.effectivePlayMassDelta
                if (eval.effectivePlayMassDelta > 0.0) {
                    recentPlays[signal.trackKey] = max(recentPlays[signal.trackKey] ?: 0L, signal.atEpochMs)
                    recordCircadian(
                        bucket = CircadianBucket.fromHour(signal.localHourOfDay),
                        artists = signal.artistIds,
                        rawGenres = inferredGenres,
                        positiveDelta = eval.delta,
                    )
                }
            }

            is Signal.Liked -> {
                val inferredGenres = registerMetadata(signal.trackKey, signal.artistIds, signal.genres)
                val eval = WeightEvaluator.evaluate(signal, config.weights, null)
                applyTrackDelta(signal.trackKey, eval.channel, eval.delta)
                if (signal.isLiked) {
                    liked.add(signal.trackKey)
                    recordCircadian(
                        bucket = CircadianBucket.fromHour(signal.localHourOfDay),
                        artists = signal.artistIds,
                        rawGenres = inferredGenres,
                        positiveDelta = eval.delta * 0.5,
                    )
                } else {
                    liked.remove(signal.trackKey)
                }
            }

            is Signal.PlaylistAdded -> {
                val inferredGenres = registerMetadata(signal.trackKey, signal.artistIds, signal.genres)
                val eval = WeightEvaluator.evaluate(signal, config.weights, null)
                applyTrackDelta(signal.trackKey, eval.channel, eval.delta)
                recordCircadian(
                    bucket = CircadianBucket.fromHour(signal.localHourOfDay),
                    artists = signal.artistIds,
                    rawGenres = inferredGenres,
                    positiveDelta = eval.delta * 0.4,
                )
            }

            is Signal.PlaylistRemoved -> {
                registerMetadata(signal.trackKey, signal.artistIds, signal.genres)
                val eval = WeightEvaluator.evaluate(signal, config.weights, null)
                applyTrackDelta(signal.trackKey, eval.channel, eval.delta)
            }

            is Signal.SearchIntent -> {
                val effectiveKey = signal.trackKey
                    ?: signal.artistIds.firstOrNull()?.let { TrackKey("search_artist:${it.value}") }
                val eval = WeightEvaluator.evaluate(signal, config.weights, null)
                if (effectiveKey != null) {
                    val inferredGenres = registerMetadata(effectiveKey, signal.artistIds, signal.genres)
                    applyTrackDelta(effectiveKey, eval.channel, eval.delta)
                    recordCircadian(
                        bucket = CircadianBucket.fromHour(signal.localHourOfDay),
                        artists = signal.artistIds,
                        rawGenres = inferredGenres,
                        positiveDelta = eval.delta * 0.4,
                    )
                } else {
                    recordCircadian(
                        bucket = CircadianBucket.fromHour(signal.localHourOfDay),
                        artists = signal.artistIds,
                        rawGenres = signal.genres,
                        positiveDelta = eval.delta * 0.4,
                    )
                }
            }

            is Signal.Anchor -> {
                anchorArtists = signal.artists
                anchorGenres = signal.genres
                    .map { GenreId(it.value.trim().lowercase()) }
                    .filter { it.value.isNotEmpty() }
                    .distinct()
                calibrationRev = max(calibrationRev, signal.calibrationRevision)
                for (anchor in signal.artists) {
                    val clean = anchor.genres.map { GenreId(it.value.trim().lowercase()) }.filter { it.value.isNotEmpty() }
                    if (clean.isNotEmpty()) {
                        artistGenres.getOrPut(anchor.artistId) { LinkedHashSet() }.addAll(clean)
                    }
                    if (anchor.relatedArtistIds.isNotEmpty()) {
                        relatedArtists.getOrPut(anchor.artistId) { LinkedHashSet() }.addAll(anchor.relatedArtistIds)
                    }
                }
            }

            is Signal.Vetoed -> {
                val label = signal.label?.takeIf { it.isNotBlank() }
                when (val subj = signal.subject) {
                    is SubjectRef.Track -> {
                        vetoedTracks[subj.trackKey] = signal.atEpochMs
                        if (label != null) vetoedTrackLabels[subj.trackKey] = label
                    }
                    is SubjectRef.Artist -> {
                        vetoedArtists[subj.artistId] = signal.atEpochMs
                        if (label != null) vetoedArtistLabels[subj.artistId] = label
                    }
                    is SubjectRef.Genre -> {
                        val g = GenreId(subj.genreId.value.trim().lowercase())
                        genreW[g] = (genreW[g] ?: 0.0) - 2.0
                    }
                }
            }

            is Signal.Unvetoed -> {
                when (val subj = signal.subject) {
                    is SubjectRef.Track -> {
                        vetoedTracks.remove(subj.trackKey)
                        vetoedTrackLabels.remove(subj.trackKey)
                    }
                    is SubjectRef.Artist -> {
                        vetoedArtists.remove(subj.artistId)
                        vetoedArtistLabels.remove(subj.artistId)
                    }
                    is SubjectRef.Genre -> Unit
                }
            }

            is Signal.Impressed -> {
                val eval = WeightEvaluator.evaluate(signal, config.weights, null)
                if (eval.delta > 0.0) {
                    applyTrackDelta(signal.trackKey, eval.channel, eval.delta)
                }
            }

            is Signal.QueuePromoted -> applyEngagementSignal(
                signal = signal,
                trackKey = signal.trackKey,
                artistIds = signal.artistIds,
                genres = signal.genres,
                circadianScale = 0.4,
            )

            is Signal.QueueEvicted -> applyEngagementSignal(
                signal = signal,
                trackKey = signal.trackKey,
                artistIds = signal.artistIds,
                genres = signal.genres,
                circadianScale = 0.0,
            )
        }

        val signalTrackKey = when (signal) {
            is Signal.Played -> signal.trackKey
            is Signal.Skipped -> signal.trackKey
            else -> null
        }
        val prevPlayedAtMs = signalTrackKey?.let { recentPlays[it] }
        val elapsedSincePrevPlayMs = if (prevPlayedAtMs != null && signal.atEpochMs > prevPlayedAtMs) {
            signal.atEpochMs - prevPlayedAtMs
        } else {
            null
        }
        val isRecentRepeat = elapsedSincePrevPlayMs != null && elapsedSincePrevPlayMs <= 12L * 3_600_000L
        val isOldReengagement = elapsedSincePrevPlayMs != null && elapsedSincePrevPlayMs >= 14L * 86_400_000L
        val isRestedFamiliar = elapsedSincePrevPlayMs != null &&
            elapsedSincePrevPlayMs >= config.fatigue.restedMinDaysSincePlay * 86_400_000L &&
            signalTrackKey != null &&
            (trackPlay[signalTrackKey] ?: 0.0) > 0.0
        val signalAttribution = when (signal) {
            is Signal.Played -> signal.attribution
            is Signal.Skipped -> signal.attribution
            is Signal.Impressed -> signal.attribution
            else -> null
        }
        val updatedPolicy = DefaultPolicyReducer.fold(
            current = next.learnedPolicy,
            event = AttributedSignal(
                signal = signal,
                attribution = signalAttribution,
                isRestedFamiliarPlay = isRestedFamiliar,
                isRecentRepeatExposure = isRecentRepeat,
                isOldTrackReengagement = isOldReengagement,
            ),
            config = config,
        )

        val maxNodes = config.graph.maxNodesRetained.coerceAtLeast(100)
        val prunedPlay = pruneSmallWeights(trackPlay, maxNodes)
        val prunedPlayFast = pruneSmallWeights(trackPlayFast, maxNodes)
        val prunedPlaySlow = pruneSmallWeights(trackPlaySlow, maxNodes)
        val prunedSkip = pruneSmallWeights(trackSkip, maxNodes)
        val prunedFav = pruneSmallWeights(trackFav, maxNodes)
        val prunedArtistW = pruneSmallWeights(artistW, maxNodes)
        val prunedGenreW = pruneSmallWeights(genreW, maxNodes)
        val prunedAlbumW = pruneSmallWeights(albumW, maxNodes)
        val retainedTracks = HashSet<TrackKey>(prunedPlay.keys + prunedSkip.keys + prunedFav.keys + liked)
        val anchorIds = anchorArtists.mapTo(HashSet()) { it.artistId }
        val retainedArtists = HashSet<ArtistId>(prunedArtistW.keys + anchorIds)

        next = next.copy(
            totalEffectivePlayMass = totalPlayMass,
            anchorArtists = anchorArtists,
            anchorGenres = anchorGenres,
            calibrationRevision = calibrationRev,
            trackPlayWeights = prunedPlay,
            trackPlayFastWeights = prunedPlayFast,
            trackPlaySlowWeights = prunedPlaySlow,
            trackSkipWeights = prunedSkip,
            trackFavWeights = prunedFav,
            artistWeights = prunedArtistW,
            genreWeights = prunedGenreW,
            albumWeights = prunedAlbumW,
            trackArtists = pruneMapByRetainedOrTail(trackArtists, retainedTracks, maxNodes),
            trackGenres = pruneMapByRetainedOrTail(trackGenres, retainedTracks, maxNodes),
            artistGenres = pruneMapByRetainedOrTail(artistGenres, retainedArtists, maxNodes),
            relatedArtists = pruneMapByRetainedOrTail(relatedArtists, retainedArtists, maxNodes),
            coPlayEdges = pruneMapByRetainedOrTail(coPlay, retainedTracks, maxNodes),
            recentTrackPlayTimes = pruneRecentTimes(recentPlays, maxNodes),
            lastSessionTrack = lastTrack,
            lastSessionTrackAtMs = lastTrackAt,
            likedTracks = liked,
            vetoedTracks = vetoedTracks,
            vetoedArtists = vetoedArtists,
            vetoedTrackLabels = vetoedTrackLabels,
            vetoedArtistLabels = vetoedArtistLabels,
            circadianArtists = circArtists.mapValues { (_, m) -> pruneSmallWeights(m, maxNodes) },
            circadianGenres = circGenres.mapValues { (_, m) -> pruneSmallWeights(m, maxNodes) },
            learnedPolicy = updatedPolicy,
            acousticEnrichedTracks = if (next.acousticEnrichedTracks.size > maxNodes) {
                next.acousticEnrichedTracks.filterTo(HashSet()) { it in retainedTracks }
            } else {
                next.acousticEnrichedTracks
            },
        )
        return next
    }

    fun enrichAcoustics(
        state: PersistedTasteState,
        features: Map<TrackKey, AudioFeatures>,
        bucket: CircadianBucket,
        dayType: DayType = DayType.WEEKDAY,
    ): PersistedTasteState {
        if (features.isEmpty()) return state
        var globalAcc = state.globalAcoustics
        var bucketAcc = state.circadianAcoustics[bucket] ?: PersistedAcousticAccumulator()
        val cKey = CircadianProfile.clusterKey(dayType, bucket)
        var clusters = state.circadianAcousticClusters[cKey].orEmpty()
        val enrichedTracks = state.acousticEnrichedTracks.toMutableSet()
        var changed = false
        for ((trackKey, f) in features) {
            if (trackKey in enrichedTracks) continue
            // Only learn acoustic preferences from positively engaged or liked tracks.
            val positiveScore = (state.trackPlayWeights[trackKey] ?: 0.0) + (state.trackFavWeights[trackKey] ?: 0.0)
            if (positiveScore <= 0.0 && trackKey !in state.likedTracks) continue
            if (f.bpm == null && f.loudnessDb == null && f.musicKey == null) continue
            globalAcc = CircadianProfile.accumulateAudioFeatures(globalAcc, f)
            bucketAcc = CircadianProfile.accumulateAudioFeatures(bucketAcc, f)
            clusters = CircadianProfile.accumulateAcousticCluster(clusters, f)
            enrichedTracks.add(trackKey)
            changed = true
        }
        if (!changed) return state
        return state.copy(
            globalAcoustics = globalAcc,
            circadianAcoustics = state.circadianAcoustics + (bucket to bucketAcc),
            circadianAcousticClusters = if (clusters.isNotEmpty()) {
                state.circadianAcousticClusters + (cKey to clusters)
            } else {
                state.circadianAcousticClusters
            },
            acousticEnrichedTracks = enrichedTracks,
        )
    }

    fun registerRelatedArtists(
        state: PersistedTasteState,
        source: ArtistId,
        related: List<ArtistId>,
        genres: List<GenreId> = emptyList(),
    ): PersistedTasteState {
        val relatedMap = state.relatedArtists.mapValuesTo(HashMap()) { it.value.toMutableSet() }
        val genreMap = state.artistGenres.mapValuesTo(HashMap()) { it.value.toMutableSet() }
        var changed = false
        if (related.isNotEmpty()) {
            val set = relatedMap.getOrPut(source) { LinkedHashSet() }
            for (r in related) {
                if (r != source && set.add(r)) changed = true
            }
        }
        val cleanGenres = genres.map { GenreId(it.value.trim().lowercase()) }.filter { it.value.isNotEmpty() }
        if (cleanGenres.isNotEmpty()) {
            val gSet = genreMap.getOrPut(source) { LinkedHashSet() }
            if (gSet.addAll(cleanGenres)) changed = true
        }
        if (!changed) return state
        return state.copy(
            relatedArtists = relatedMap,
            artistGenres = genreMap,
        )
    }

    fun projectSnapshot(
        state: PersistedTasteState,
        nowEpochMs: Long,
        config: HomeBrainConfig,
        coroutineContext: CoroutineContext = EmptyCoroutineContext,
    ): TasteSnapshot {
        coroutineContext.ensureActive()
        val deltaMs = if (state.lastFoldEpochMs > 0L && nowEpochMs > state.lastFoldEpochMs) {
            nowEpochMs - state.lastFoldEpochMs
        } else {
            0L
        }
        val playFactor = WeightEvaluator.decayFactor(deltaMs, config.decay.playHalfLifeDays)
        val fastFactor = WeightEvaluator.decayFactor(deltaMs, config.adaptation.fastAffinityHalfLifeDays)
        val slowFactor = WeightEvaluator.decayFactor(deltaMs, config.adaptation.slowAffinityHalfLifeDays)
        val skipFactor = WeightEvaluator.decayFactor(deltaMs, config.decay.earlySkipHalfLifeDays)
        val favFactor = WeightEvaluator.decayFactor(deltaMs, config.decay.favoriteHalfLifeDays)
        val resolvedPolicy = DefaultPolicyResolver.resolve(config, state.learnedPolicy)

        val graph = TripartiteGraph(config.graph)
        val allTracks = LinkedHashSet<TrackKey>().apply {
            addAll(state.trackPlayWeights.keys)
            addAll(state.trackSkipWeights.keys)
            addAll(state.trackFavWeights.keys)
        }
        for (track in allTracks) {
            coroutineContext.ensureActive()
            val playComponent = if (resolvedPolicy.isAdapted && state.trackPlayFastWeights.isNotEmpty()) {
                val fastW = (state.trackPlayFastWeights[track] ?: 0.0) * fastFactor
                val slowW = (state.trackPlaySlowWeights[track] ?: 0.0) * slowFactor
                (1.0 - resolvedPolicy.memoryHorizonMix) * fastW + resolvedPolicy.memoryHorizonMix * slowW
            } else {
                (state.trackPlayWeights[track] ?: 0.0) * playFactor
            }
            val w = playComponent +
                (state.trackSkipWeights[track] ?: 0.0) * skipFactor +
                (state.trackFavWeights[track] ?: 0.0) * favFactor
            val artists = state.trackArtists[track] ?: emptyList()
            val genres = state.trackGenres[track] ?: emptyList()
            graph.addTrack(track, w, artists, genres)
        }

        for ((artist, w) in state.artistWeights) {
            coroutineContext.ensureActive()
            graph.addArtistWeight(artist, w * playFactor, state.artistGenres[artist]?.toList() ?: emptyList())
        }
        for ((artist, gSet) in state.artistGenres) {
            if (artist !in state.artistWeights) {
                graph.addArtistWeight(artist, 0.0, gSet.toList())
            }
        }
        for ((genre, w) in state.genreWeights) {
            graph.addGenreWeight(genre, w * playFactor)
        }
        for ((source, relSet) in state.relatedArtists) {
            graph.addRelatedArtists(source, relSet)
        }
        for ((u, neighbors) in state.coPlayEdges) {
            for ((v, w) in neighbors) {
                if (u.value < v.value) {
                    graph.addCoPlay(u, v, w)
                }
            }
        }

        val shrinkage = WeightEvaluator.anchorShrinkage(state.totalEffectivePlayMass, config.decay)
        if (state.anchorArtists.isNotEmpty() || state.anchorGenres.isNotEmpty()) {
            graph.addAnchors(
                artists = state.anchorArtists,
                genres = state.anchorGenres,
                shrunkArtistWeight = config.weights.anchorArtistWeight * shrinkage,
                shrunkGenreWeight = config.weights.anchorGenreWeight * shrinkage,
            )
        }

        coroutineContext.ensureActive()
        val diffused = graph.diffuse()

        val decayedCircArtists = state.circadianArtists.mapValues { (_, map) ->
            map.mapValues { (_, w) -> w * playFactor }
        }
        val decayedCircGenres = state.circadianGenres.mapValues { (_, map) ->
            map.mapValues { (_, w) -> w * playFactor }
        }

        return TasteSnapshot(
            cursor = state.cursor,
            totalEffectivePlayMass = state.totalEffectivePlayMass,
            anchorShrinkageFactor = shrinkage,
            hasCalibration = state.anchorArtists.isNotEmpty() || state.anchorGenres.isNotEmpty(),
            anchorArtists = state.anchorArtists,
            anchorGenres = state.anchorGenres,
            artistScores = diffused.artistScores,
            genreScores = diffused.genreScores,
            trackScores = diffused.trackScores,
            vetoedTracks = state.vetoedTracks.keys,
            vetoedArtists = state.vetoedArtists.keys,
            vetoedTrackLabels = state.vetoedTrackLabels,
            vetoedArtistLabels = state.vetoedArtistLabels,
            circadianArtistScores = decayedCircArtists,
            circadianGenreScores = decayedCircGenres,
            circadianAcousticProfiles = state.circadianAcoustics.mapValues { (_, acc) ->
                CircadianProfile.toProfile(acc)
            },
            circadianAcousticClusters = state.circadianAcousticClusters.mapValues { (_, list) ->
                list.map { CircadianProfile.toProfile(it) }
            },
            globalAcousticProfile = CircadianProfile.toProfile(state.globalAcoustics),
            coPlayNeighbors = state.coPlayEdges,
            relatedArtistGraph = state.relatedArtists,
            artistGenres = state.artistGenres.mapValues { (_, g) -> g.toSet() },
            albumScores = scaleMap(state.albumWeights, playFactor),
            learnedPolicy = state.learnedPolicy,
            memoryHorizonMix = resolvedPolicy.memoryHorizonMix,
        )
    }

    private fun decayStateTo(
        state: PersistedTasteState,
        targetEpochMs: Long,
        config: HomeBrainConfig,
    ): PersistedTasteState {
        val deltaMs = targetEpochMs - state.lastFoldEpochMs
        if (deltaMs <= 0L) return state
        val playFactor = WeightEvaluator.decayFactor(deltaMs, config.decay.playHalfLifeDays)
        val fastFactor = WeightEvaluator.decayFactor(deltaMs, config.adaptation.fastAffinityHalfLifeDays)
        val slowFactor = WeightEvaluator.decayFactor(deltaMs, config.adaptation.slowAffinityHalfLifeDays)
        val skipFactor = WeightEvaluator.decayFactor(deltaMs, config.decay.earlySkipHalfLifeDays)
        val favFactor = WeightEvaluator.decayFactor(deltaMs, config.decay.favoriteHalfLifeDays)

        return state.copy(
            lastFoldEpochMs = targetEpochMs,
            trackPlayWeights = scaleMap(state.trackPlayWeights, playFactor),
            trackPlayFastWeights = scaleMap(state.trackPlayFastWeights, fastFactor),
            trackPlaySlowWeights = scaleMap(state.trackPlaySlowWeights, slowFactor),
            trackSkipWeights = scaleMap(state.trackSkipWeights, skipFactor),
            trackFavWeights = scaleMap(state.trackFavWeights, favFactor),
            artistWeights = scaleMap(state.artistWeights, playFactor),
            genreWeights = scaleMap(state.genreWeights, playFactor),
            albumWeights = scaleMap(state.albumWeights, playFactor),
            circadianArtists = state.circadianArtists.mapValues { (_, m) -> scaleMap(m, playFactor) },
            circadianGenres = state.circadianGenres.mapValues { (_, m) -> scaleMap(m, playFactor) },
        )
    }

    private fun <K> scaleMap(map: Map<K, Double>, factor: Double): Map<K, Double> {
        if (map.isEmpty() || factor == 1.0) return map
        val out = HashMap<K, Double>(map.size)
        for ((k, v) in map) {
            val scaled = v * factor
            if (abs(scaled) >= 1e-6) {
                out[k] = scaled
            }
        }
        return out
    }

    private fun <K> pruneSmallWeights(map: Map<K, Double>, maxSize: Int): Map<K, Double> {
        if (map.size <= maxSize) return map
        return map.entries
            .sortedByDescending { abs(it.value) }
            .take(maxSize)
            .associate { it.key to it.value }
    }

    private fun <K, V> pruneMapByRetainedOrTail(
        map: Map<K, V>,
        preferredKeys: Set<K>,
        maxSize: Int,
    ): Map<K, V> {
        if (map.size <= maxSize) return map
        val out = LinkedHashMap<K, V>(maxSize)
        for ((k, v) in map) {
            if (k in preferredKeys && out.size < maxSize) {
                out[k] = v
            }
        }
        if (out.size < maxSize) {
            for ((k, v) in map) {
                if (out.size >= maxSize) break
                if (k !in out) out[k] = v
            }
        }
        return out
    }

    private fun pruneRecentTimes(map: Map<TrackKey, Long>, maxSize: Int): Map<TrackKey, Long> {
        if (map.size <= maxSize) return map
        return map.entries
            .sortedByDescending { it.value }
            .take(maxSize)
            .associate { it.key to it.value }
    }

    private fun addCoPlayEdge(
        coPlay: MutableMap<TrackKey, MutableMap<TrackKey, Double>>,
        a: TrackKey,
        b: TrackKey,
        delta: Double,
        maxNeighbors: Int,
    ) {
        fun addDirected(src: TrackKey, dst: TrackKey) {
            val m = coPlay.getOrPut(src) { LinkedHashMap() }
            m[dst] = (m[dst] ?: 0.0) + delta
            if (m.size > maxNeighbors) {
                val weakest = m.minByOrNull { it.value }?.key
                if (weakest != null) m.remove(weakest)
            }
        }
        addDirected(a, b)
        addDirected(b, a)
    }
}
