package com.streamify.brain.candidate

import com.streamify.brain.api.AudioFeatures
import com.streamify.brain.api.CandidateItem
import com.streamify.brain.api.TempoBand
import com.streamify.brain.api.TrackKey
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.roundToInt

data class ThumbnailColorimetry(
    val luma: Float,
    val warmthSat: Float,
)

/**
 * K3 zero-audio [AudioFeatures] synthesizer for unplayed remote candidates.
 * Fuses multi-seed RDAMVM/playlist lineage propagation with deterministic lexical/duration
 * modifiers and optional 8x8 thumbnail colorimetry fallback.
 */
internal object VibePropagationKernel {
    private const val HOP_DECAY = 0.68
    private const val RANK_DECAY = 0.96

    private val CALM_REGEX = Regex("\\b(?:slowed|reverb|ambient|sleep|lofi|lo-fi)\\b")
    private val ACOUSTIC_REGEX = Regex("\\b(?:acoustic|unplugged|stripped|piano version|cover)\\b")
    private val HIGH_ENERGY_REGEX = Regex("\\b(?:sped up|nightcore|phonk|remix|club|vip|hardstyle)\\b")
    private val LIVE_SESSION_REGEX = Regex("\\b(?:live at|live from|concert|session)\\b")

    fun synthesize(
        candidate: CandidateItem,
        buffered: BufferedCandidate?,
        seedFeaturesByTrackId: Map<String, AudioFeatures>,
        thumbnailColorimetry: ThumbnailColorimetry? = null,
    ): AudioFeatures? {
        val existing = candidate.audioFeatures
        if (existing != null && existing.affectiveConfidence >= 0.75f && existing.valence != null) {
            return existing
        }

        val edges = buffered?.edges.orEmpty()
        var weightSum = 0.0
        var bpmNum = 0.0
        var bpmDen = 0.0
        var loudNum = 0.0
        var loudDen = 0.0
        var energyNum = 0.0
        var energyDen = 0.0
        var valenceNum = 0.0
        var valenceDen = 0.0
        var distinctSeedsWithFeatures = 0

        for (edge in edges) {
            val seedFeat = seedFeaturesByTrackId[edge.seedTrackId] ?: continue
            distinctSeedsWithFeatures++
            val sourceMult = when (edge.sourceType) {
                HarvestSource.RDAMVM_HOP1 -> 1.0
                HarvestSource.CO_OCCURRENCE_PLAYLIST -> 0.85
                HarvestSource.RDAMVM_HOP2 -> 0.75
                HarvestSource.RDEM_ARTIST -> 0.60
            }
            val w = HOP_DECAY.pow((edge.hopDistance - 1).coerceAtLeast(0)) *
                RANK_DECAY.pow(edge.rankPosition.coerceAtLeast(0)) *
                sourceMult
            weightSum += w
            seedFeat.bpm?.let {
                bpmNum += w * it
                bpmDen += w
            }
            seedFeat.loudnessDb?.let {
                loudNum += w * it
                loudDen += w
            }
            seedFeat.energy?.let {
                energyNum += w * it
                energyDen += w
            }
            seedFeat.valence?.let {
                valenceNum += w * it
                valenceDen += w
            }
        }

        var bpm: Int? = existing?.bpm ?: if (bpmDen > 0.0) (bpmNum / bpmDen).roundToInt() else null
        var loudnessDb: Float? = existing?.loudnessDb ?: if (loudDen > 0.0) (loudNum / loudDen).toFloat() else null
        var energy: Float? = existing?.energy ?: if (energyDen > 0.0) (energyNum / energyDen).toFloat() else null
        var valence: Float? = existing?.valence ?: if (valenceDen > 0.0) (valenceNum / valenceDen).toFloat() else null
        var tempoBand: TempoBand = existing?.tempoBand ?: TempoBand.fromBpm(bpm)

        // Step 2: Lexical & duration modifiers
        val text = buildString {
            append(candidate.title.lowercase())
            candidate.albumName?.let { append(' ').append(it.lowercase()) }
        }
        var lexicalHit = false
        val isCalm = CALM_REGEX.containsMatchIn(text)

        if (isCalm) {
            lexicalHit = true
            if (bpm != null) {
                bpm = (bpm * 0.82).roundToInt().coerceIn(30, 240)
                if (bpm < 92) tempoBand = TempoBand.SLOW
            } else {
                tempoBand = TempoBand.SLOW
            }
            energy = ((energy ?: 0.50f) - 0.22f).coerceIn(0.05f, 0.95f)
            valence = ((valence ?: 0.45f) - 0.10f).coerceIn(0.05f, 0.95f)
        }
        if (ACOUSTIC_REGEX.containsMatchIn(text)) {
            lexicalHit = true
            if (bpm != null) {
                bpm = (bpm * 0.92).roundToInt().coerceIn(30, 240)
            }
            energy = ((energy ?: 0.50f) - 0.18f).coerceIn(0.05f, 0.95f)
            loudnessDb = (loudnessDb ?: -9.0f) - 2.5f
            if (valence == null) valence = 0.48f
        }
        if (!isCalm && HIGH_ENERGY_REGEX.containsMatchIn(text)) {
            lexicalHit = true
            if (bpm != null) {
                bpm = (bpm * 1.18).roundToInt().coerceIn(30, 260)
                if (bpm > 128) tempoBand = TempoBand.FAST
            } else {
                tempoBand = TempoBand.FAST
            }
            energy = ((energy ?: 0.55f) + 0.25f).coerceIn(0.05f, 0.98f)
            loudnessDb = (loudnessDb ?: -7.0f) + 2.0f
            valence = ((valence ?: 0.50f) + 0.12f).coerceIn(0.05f, 0.95f)
        }
        if (LIVE_SESSION_REGEX.containsMatchIn(text)) {
            lexicalHit = true
            energy = ((energy ?: 0.55f) + 0.08f).coerceIn(0.05f, 0.98f)
            valence = ((valence ?: 0.50f) + 0.05f).coerceIn(0.05f, 0.95f)
        }

        val durationSec = candidate.durationSeconds
        if (durationSec != null && durationSec > 0) {
            if (durationSec > 340 && !candidate.isLive) {
                energy = ((energy ?: 0.50f) - 0.08f).coerceIn(0.05f, 0.95f)
                if (tempoBand == TempoBand.UNKNOWN) tempoBand = TempoBand.MID
            } else if (durationSec < 140) {
                energy = ((energy ?: 0.55f) + 0.10f).coerceIn(0.05f, 0.98f)
                if (tempoBand == TempoBand.UNKNOWN) tempoBand = TempoBand.FAST
            }
        }

        // Step 3: Thumbnail colorimetry fallback for valence
        if (valence == null && thumbnailColorimetry != null) {
            val e = energy ?: 0.50f
            valence = (
                0.35f * thumbnailColorimetry.luma.coerceIn(0f, 1f) +
                    0.35f * thumbnailColorimetry.warmthSat.coerceIn(0f, 1f) +
                    0.30f * e
                ).coerceIn(0.15f, 0.85f)
        }

        if (bpm == null && loudnessDb == null && energy == null && valence == null && tempoBand == TempoBand.UNKNOWN) {
            return existing
        }

        // Step 4: Calibrated affectiveConfidence
        val isMultiSeed = distinctSeedsWithFeatures >= 2
        val rawConfidence = 0.25 +
            0.22 * (1.0 - exp(-weightSum)) +
            (if (isMultiSeed) 0.12 else 0.0) +
            (if (lexicalHit) 0.10 else 0.0)
        val confidence = rawConfidence.toFloat().coerceIn(0.25f, 0.75f)

        return AudioFeatures(
            trackKey = candidate.trackKey,
            bpm = bpm,
            musicKey = existing?.musicKey,
            keyScale = existing?.keyScale,
            loudnessDb = loudnessDb,
            videoType = existing?.videoType ?: candidate.videoType,
            isLive = (existing?.isLive == true) || candidate.isLive,
            energy = energy,
            valence = valence,
            tempoBand = if (tempoBand != TempoBand.UNKNOWN) tempoBand else TempoBand.fromBpm(bpm),
            releaseYear = existing?.releaseYear,
            affectiveConfidence = maxOf(existing?.affectiveConfidence ?: 0f, confidence),
        )
    }
}
