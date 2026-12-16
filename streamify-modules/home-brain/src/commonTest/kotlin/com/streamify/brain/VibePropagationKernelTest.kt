package com.streamify.brain

import com.streamify.brain.api.AudioFeatures
import com.streamify.brain.api.SlotPool
import com.streamify.brain.api.TempoBand
import com.streamify.brain.api.TrackKey
import com.streamify.brain.candidate.BufferedCandidate
import com.streamify.brain.candidate.HarvestSource
import com.streamify.brain.candidate.ProvenanceEdge
import com.streamify.brain.candidate.ThumbnailColorimetry
import com.streamify.brain.candidate.VibePropagationKernel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class VibePropagationKernelTest {
    private val nowMs = 1_800_000_000_000L

    @Test
    fun multiSeedTriangulationRaisesConfidenceAndAveragesFeatures() {
        val candidate = testCandidate("unplayed_1", pool = SlotPool.DISCOVERY)
        val seedFeatures = mapOf(
            "seed_a" to AudioFeatures(TrackKey("seed_a"), bpm = 80, loudnessDb = -10f, energy = 0.30f, valence = 0.40f, affectiveConfidence = 0.8f),
            "seed_b" to AudioFeatures(TrackKey("seed_b"), bpm = 100, loudnessDb = -8f, energy = 0.50f, valence = 0.60f, affectiveConfidence = 0.8f),
        )
        val singleHop2 = BufferedCandidate(
            track = candidate,
            edges = listOf(ProvenanceEdge("seed_a", HarvestSource.RDAMVM_HOP2, hopDistance = 2, rankPosition = 12, seedClusterId = 1, observedAtEpochMs = nowMs)),
            firstSeenMs = nowMs,
        )
        val multiHop1 = BufferedCandidate(
            track = candidate,
            edges = listOf(
                ProvenanceEdge("seed_a", HarvestSource.RDAMVM_HOP1, hopDistance = 1, rankPosition = 2, seedClusterId = 1, observedAtEpochMs = nowMs),
                ProvenanceEdge("seed_b", HarvestSource.RDAMVM_HOP1, hopDistance = 1, rankPosition = 3, seedClusterId = 2, observedAtEpochMs = nowMs),
            ),
            firstSeenMs = nowMs,
        )

        val weakFeat = VibePropagationKernel.synthesize(candidate, singleHop2, seedFeatures)
        val strongFeat = VibePropagationKernel.synthesize(candidate, multiHop1, seedFeatures)
        assertNotNull(weakFeat)
        assertNotNull(strongFeat)
        assertTrue(strongFeat.affectiveConfidence > weakFeat.affectiveConfidence)
        assertTrue(strongFeat.affectiveConfidence >= 0.50f)
        assertTrue((strongFeat.bpm ?: 0) in 85..95)
    }

    @Test
    fun lexicalModifiersAndThumbnailColorimetryPopulateValenceAndTempo() {
        val slowed = testCandidate("slow_1", title = "Midnight Dreams (Slowed + Reverb)", pool = SlotPool.DISCOVERY)
        val seedFeatures = mapOf(
            "seed_a" to AudioFeatures(TrackKey("seed_a"), bpm = 100, loudnessDb = -8f, energy = 0.50f, valence = null, affectiveConfidence = 0.3f),
        )
        val buffered = BufferedCandidate(
            track = slowed,
            edges = listOf(ProvenanceEdge("seed_a", HarvestSource.RDAMVM_HOP1, 1, 1, 1, nowMs)),
            firstSeenMs = nowMs,
        )
        val feat = VibePropagationKernel.synthesize(
            candidate = slowed,
            buffered = buffered,
            seedFeaturesByTrackId = seedFeatures,
            thumbnailColorimetry = ThumbnailColorimetry(luma = 0.25f, warmthSat = 0.20f),
        )
        assertNotNull(feat)
        assertEquals(TempoBand.SLOW, feat.tempoBand)
        assertTrue((feat.bpm ?: 100) < 90)
        assertTrue((feat.energy ?: 1f) < 0.40f)
        assertNotNull(feat.valence)

        val phonk = testCandidate("phonk_1", title = "Drift (Phonk Remix)", pool = SlotPool.DISCOVERY)
            .copy(durationSeconds = 115)
        val phonkFeat = VibePropagationKernel.synthesize(
            candidate = phonk,
            buffered = null,
            seedFeaturesByTrackId = emptyMap(),
            thumbnailColorimetry = ThumbnailColorimetry(luma = 0.80f, warmthSat = 0.85f),
        )
        assertNotNull(phonkFeat)
        assertEquals(TempoBand.FAST, phonkFeat.tempoBand)
        assertTrue((phonkFeat.energy ?: 0f) > 0.70f)
    }

    @Test
    fun wordBoundaryPreventsSubstringFalsePositivesAndCalmBeatsRemix() {
        val falsePos = testCandidate("fp_1", title = "Undercover Sleepless Clubhouse", pool = SlotPool.DISCOVERY)
        val fpFeat = VibePropagationKernel.synthesize(
            candidate = falsePos,
            buffered = null,
            seedFeaturesByTrackId = emptyMap(),
        )
        assertTrue(fpFeat == null, "Expected no lexical false positives on Undercover/Sleepless/Clubhouse")

        val slowedRemix = testCandidate("sr_1", title = "Waves (Slowed + Reverb Remix)", pool = SlotPool.DISCOVERY)
        val srFeat = VibePropagationKernel.synthesize(
            candidate = slowedRemix,
            buffered = null,
            seedFeaturesByTrackId = emptyMap(),
        )
        assertNotNull(srFeat)
        assertEquals(TempoBand.SLOW, srFeat.tempoBand, "Calm slowed/reverb must take priority over generic remix")
    }
}
