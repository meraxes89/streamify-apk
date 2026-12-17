package com.streamify.brain.capsule

import com.streamify.brain.api.CapsuleAcousticProfile
import com.streamify.brain.api.CapsuleArtistAffinity
import com.streamify.brain.api.CapsuleCaps
import com.streamify.brain.api.CapsuleCoPlayEdge
import com.streamify.brain.api.CapsuleDiscoveryTrack
import com.streamify.brain.api.CapsuleFamiliarTrack
import com.streamify.brain.api.CapsuleGenreAffinity
import com.streamify.brain.api.TasteCapsuleV1
import com.streamify.brain.api.TasteSnapshot
import com.streamify.brain.api.TrackKey
import com.streamify.brain.api.TrackSeedMeta
import com.streamify.brain.candidate.BufferedCandidate
import com.streamify.brain.candidate.DiscoveryRingBufferSnapshot
import com.streamify.brain.spi.CapsuleMetadataPort
import com.streamify.brain.spi.PersistedTasteState
import kotlin.math.ln
import kotlin.math.round

/**
 * Pure deterministic distiller converting on-device [TasteSnapshot] + [DiscoveryRingBufferSnapshot]
 * into a privacy-bounded, self-hydrated [TasteCapsuleV1].
 *
 * Enforces Convention 1 (1e-6 quantization + ASCII `COLLATE "C"` tie-breaking) and
 * Convention 3 (strict 11-char YT `videoId` + non-placeholder [TrackSeedMeta]).
 */
object TasteCapsuleDistiller {
    private val YT_ID_REGEX = Regex("^[A-Za-z0-9_-]{11}$")
    private const val PLACEHOLDER_TITLE = "Synced Track"
    private const val MIN_FAMILIAR_SCORE = 0.05
    private const val QUANT_SCALE = 1_000_000.0
    private const val EPS = 1e-9

    suspend fun distill(
        snapshot: TasteSnapshot,
        ringBuffer: DiscoveryRingBufferSnapshot,
        metadataPort: CapsuleMetadataPort,
        nowEpochMs: Long,
        persistedState: PersistedTasteState? = null,
        traitVector: List<Float> = emptyList(),
        likedTrackIds: Set<String> = emptySet(),
    ): TasteCapsuleV1 {
        val vetoedTrackIds =
            snapshot.vetoedTracks
                .map { it.value }
                .filter { YT_ID_REGEX.matches(it) }
                .sorted()
                .take(CapsuleCaps.MAX_VETOED_TRACKS)

        val vetoedArtistIds =
            snapshot.vetoedArtists
                .map { it.value }
                .filter { it.isNotBlank() }
                .sorted()
                .take(CapsuleCaps.MAX_VETOED_ARTISTS)

        val vetoedTrackSet = snapshot.vetoedTracks
        val vetoedArtistSet = snapshot.vetoedArtists.map { it.value }.toSet()

        val rawCandidates =
            snapshot.trackScores.entries
                .asSequence()
                .filter { (key, score) ->
                    val id = key.value
                    score > MIN_FAMILIAR_SCORE &&
                        YT_ID_REGEX.matches(id) &&
                        key !in vetoedTrackSet
                }.map { (key, score) -> key to quantize1e6(score) }
                .sortedWith(
                    compareByDescending<Pair<TrackKey, Double>> { it.second }
                        .thenBy { it.first.value },
                ).take(CapsuleCaps.HYDRATION_OVERFETCH_LIMIT)
                .toList()

        val resolvedSeeds =
            if (rawCandidates.isNotEmpty()) {
                metadataPort.resolveTrackSeeds(rawCandidates.map { it.first }.toSet())
            } else {
                emptyMap()
            }

        val hydratedFamiliar = ArrayList<Pair<String, Double>>(CapsuleCaps.MAX_FAMILIAR_TRACKS)
        val catalog = LinkedHashMap<String, TrackSeedMeta>()

        for ((key, rawWeight) in rawCandidates) {
            if (hydratedFamiliar.size >= CapsuleCaps.MAX_FAMILIAR_TRACKS) break
            val meta = resolvedSeeds[key] ?: continue
            if (!isValidSeedMeta(meta)) continue
            if (meta.primaryArtistId != null && meta.primaryArtistId in vetoedArtistSet) continue
            hydratedFamiliar.add(key.value to rawWeight)
            catalog[key.value] = meta
        }

        val maxFamiliarRaw = hydratedFamiliar.maxOfOrNull { it.second } ?: 0.0
        val logDenom = ln(1.0 + maxFamiliarRaw).takeIf { it > EPS } ?: 1.0

        val familiarTracks =
            hydratedFamiliar.map { (videoId, rawWeight) ->
                val normScore = quantize1e6((ln(1.0 + rawWeight) / logDenom).coerceIn(0.0, 1.0))
                val key = TrackKey(videoId)
                val fastW = persistedState?.trackPlayFastWeights?.get(key) ?: 0.0
                val slowW = persistedState?.trackPlaySlowWeights?.get(key) ?: 0.0
                val fastShare =
                    if (fastW + slowW > EPS) {
                        quantize1e6((fastW / (fastW + slowW + EPS)).coerceIn(0.0, 1.0))
                    } else {
                        0.0
                    }
                CapsuleFamiliarTrack(
                    videoId = videoId,
                    normScore = normScore,
                    rawWeight = rawWeight,
                    fastShare = fastShare,
                    isLiked = videoId in likedTrackIds || (persistedState?.trackFavWeights?.get(key) ?: 0.0) > 0.0,
                )
            }

        val familiarSet = familiarTracks.mapTo(HashSet()) { it.videoId }

        val discoveryRanked =
            ringBuffer.entries
                .asSequence()
                .filter { entry ->
                    val id = entry.track.videoId
                    YT_ID_REGEX.matches(id) &&
                        id !in familiarSet &&
                        TrackKey(id) !in vetoedTrackSet &&
                        entry.track.artistIds.none { it.value in vetoedArtistSet } &&
                        isValidCandidateMeta(entry)
                }.map { entry ->
                    entry to quantize1e6(entry.triangulationScore(nowEpochMs).coerceAtLeast(0.0))
                }.sortedWith(
                    compareByDescending<Pair<BufferedCandidate, Double>> { it.second }
                        .thenBy { it.first.track.videoId },
                ).take(CapsuleCaps.MAX_DISCOVERY_CANDIDATES)
                .toList()

        val maxDiscovery = discoveryRanked.maxOfOrNull { it.second } ?: 0.0
        val discoveryDenom = ln(1.0 + maxDiscovery).takeIf { it > EPS } ?: 1.0

        val discoveryCandidates =
            discoveryRanked.map { (entry, rawScore) ->
                val track = entry.track
                val primaryEdge =
                    entry.edges.maxWithOrNull(
                        compareBy<com.streamify.brain.candidate.ProvenanceEdge> { -it.hopDistance }
                            .thenByDescending { it.observedAtEpochMs }
                            .thenBy { it.seedTrackId },
                    )
                val normBridge = quantize1e6((ln(1.0 + rawScore) / discoveryDenom).coerceIn(0.0, 1.0))
                if (track.videoId !in catalog) {
                    catalog[track.videoId] =
                        TrackSeedMeta(
                            title = track.title.trim(),
                            artistName = track.artistNames.joinToString(", ").ifBlank { "Unknown Artist" },
                            primaryArtistId = track.artistIds.firstOrNull()?.value,
                            albumName = track.albumName,
                            durationSec = track.durationSeconds,
                            thumbUrl = track.thumbnailUrl,
                            isExplicit = track.isExplicit,
                            bpm = track.audioFeatures?.bpm,
                            energy = track.audioFeatures?.energy,
                        )
                }
                CapsuleDiscoveryTrack(
                    videoId = track.videoId,
                    bridgeScore = normBridge,
                    primaryEdgeKind = primaryEdge?.sourceType?.name ?: "RDAMVM_HOP1",
                    seedId = primaryEdge?.seedTrackId,
                )
            }

        val anchorArtistIds = snapshot.anchorArtists.map { it.artistId }.toSet()
        val topArtistsRaw =
            snapshot.artistScores.entries
                .asSequence()
                .filter { (id, score) -> score > 0.0 && id.value.isNotBlank() && id !in snapshot.vetoedArtists }
                .map { (id, score) -> id.value to quantize1e6(score) }
                .sortedWith(compareByDescending<Pair<String, Double>> { it.second }.thenBy { it.first })
                .take(CapsuleCaps.MAX_TOP_ARTISTS)
                .toList()
        val artistNameById = LinkedHashMap<String, String>()
        for ((_, meta) in catalog.entries.sortedBy { it.key }) {
            val aid = meta.primaryArtistId?.takeIf { it.isNotBlank() } ?: continue
            val rawName = meta.artistName.substringBefore(",").trim()
            if (rawName.isNotBlank() && rawName != "Unknown Artist" && aid !in artistNameById) {
                artistNameById[aid] = rawName
            }
        }
        val maxArtist = topArtistsRaw.maxOfOrNull { it.second } ?: 0.0
        val artistDenom = ln(1.0 + maxArtist).takeIf { it > EPS } ?: 1.0
        val topArtists =
            topArtistsRaw.map { (id, raw) ->
                CapsuleArtistAffinity(
                    artistId = id,
                    name = artistNameById[id],
                    normScore = quantize1e6((ln(1.0 + raw) / artistDenom).coerceIn(0.0, 1.0)),
                    isAnchor =
                        com.streamify.brain.api
                            .ArtistId(id) in anchorArtistIds,
                )
            }

        val topGenresRaw =
            snapshot.genreScores.entries
                .asSequence()
                .filter { (id, score) -> score > 0.0 && id.value.isNotBlank() }
                .map { (id, score) -> id.value to quantize1e6(score) }
                .sortedWith(compareByDescending<Pair<String, Double>> { it.second }.thenBy { it.first })
                .take(CapsuleCaps.MAX_TOP_GENRES)
                .toList()
        val maxGenre = topGenresRaw.maxOfOrNull { it.second } ?: 0.0
        val genreDenom = ln(1.0 + maxGenre).takeIf { it > EPS } ?: 1.0
        val topGenres =
            topGenresRaw.map { (genre, raw) ->
                CapsuleGenreAffinity(
                    genreKey = genre,
                    normScore = quantize1e6((ln(1.0 + raw) / genreDenom).coerceIn(0.0, 1.0)),
                )
            }

        val coPlayPairs = ArrayList<CapsuleCoPlayEdge>()
        val seenPairs = HashSet<String>()
        for ((u, neighbors) in snapshot.coPlayNeighbors) {
            if (u.value !in familiarSet) continue
            for ((v, weight) in neighbors) {
                if (v.value !in familiarSet || u.value == v.value || weight <= 0.0) continue
                val (a, b) = if (u.value < v.value) u.value to v.value else v.value to u.value
                val pairKey = "$a|$b"
                if (seenPairs.add(pairKey)) {
                    coPlayPairs.add(CapsuleCoPlayEdge(videoIdA = a, videoIdB = b, weight = quantize1e6(weight)))
                }
            }
        }
        val coPlayEdges =
            coPlayPairs
                .sortedWith(
                    compareByDescending<CapsuleCoPlayEdge> { it.weight }
                        .thenBy { it.videoIdA }
                        .thenBy { it.videoIdB },
                ).take(CapsuleCaps.MAX_CO_PLAY_EDGES)

        val acousticProfile =
            CapsuleAcousticProfile(
                meanBpm = snapshot.globalAcousticProfile.preferredBpmCenter?.toFloat(),
                stdBpm =
                    if (snapshot.globalAcousticProfile.preferredBpmMin != null &&
                        snapshot.globalAcousticProfile.preferredBpmMax != null
                    ) {
                        ((snapshot.globalAcousticProfile.preferredBpmMax - snapshot.globalAcousticProfile.preferredBpmMin) / 4.0f)
                            .coerceAtLeast(0f)
                    } else {
                        null
                    },
                meanEnergy = null,
                meanLoudnessDb = snapshot.globalAcousticProfile.preferredLoudnessDb?.toFloat(),
            )

        return TasteCapsuleV1(
            sourceCursor = snapshot.cursor,
            generatedAtEpochMs = nowEpochMs,
            effectivePlayMass = quantize1e6(snapshot.totalEffectivePlayMass),
            memoryHorizonMix = quantize1e6(snapshot.memoryHorizonMix),
            traitVector = traitVector,
            acousticProfile = acousticProfile,
            familiarTracks = familiarTracks,
            discoveryCandidates = discoveryCandidates,
            topArtists = topArtists,
            topGenres = topGenres,
            coPlayEdges = coPlayEdges,
            vetoedVideoIds = vetoedTrackIds,
            vetoedArtistIds = vetoedArtistIds,
            trackCatalog = catalog.entries.sortedBy { it.key }.associate { it.key to it.value },
        )
    }

    internal fun quantize1e6(value: Double): Double = round(value * QUANT_SCALE) / QUANT_SCALE

    private fun isValidSeedMeta(meta: TrackSeedMeta): Boolean =
        meta.title.isNotBlank() &&
            meta.title.trim() != PLACEHOLDER_TITLE &&
            meta.durationSec > 0

    private fun isValidCandidateMeta(entry: BufferedCandidate): Boolean {
        val t = entry.track
        return t.title.isNotBlank() &&
            t.title.trim() != PLACEHOLDER_TITLE &&
            t.durationSeconds > 0
    }
}