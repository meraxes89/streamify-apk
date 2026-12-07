package com.streamify.brain.pillar1

import com.streamify.brain.api.AcousticSpace
import com.streamify.brain.api.ContextReadContract
import com.streamify.brain.api.LinguisticDomain
import com.streamify.brain.api.OutputRoute
import com.streamify.brain.api.QuarantineTier
import com.streamify.brain.api.UtilityScope
import kotlinx.serialization.Serializable

@Serializable
data class ScopedAffinityPartition(
    val trackWeights: Map<String, Float> = emptyMap(),
    val artistWeights: Map<String, Float> = emptyMap(),
) {
    fun addWeight(
        trackId: String,
        artistIds: List<String>,
        delta: Float,
    ): ScopedAffinityPartition {
        if (delta == 0f) return this
        val nextTracks = LinkedHashMap<String, Float>(trackWeights.size + 1)
        nextTracks.putAll(trackWeights)
        nextTracks[trackId] = ((nextTracks[trackId] ?: 0f) + delta).coerceIn(-5f, 15f)
        while (nextTracks.size > MAX_TRACKS) {
            val oldest = nextTracks.keys.firstOrNull() ?: break
            nextTracks.remove(oldest)
        }
        val nextArtists = LinkedHashMap<String, Float>(artistWeights.size + artistIds.size)
        nextArtists.putAll(artistWeights)
        for (aid in artistIds) {
            nextArtists[aid] = ((nextArtists[aid] ?: 0f) + delta * 0.7f).coerceIn(-5f, 20f)
        }
        while (nextArtists.size > MAX_ARTISTS) {
            val oldest = nextArtists.keys.firstOrNull() ?: break
            nextArtists.remove(oldest)
        }
        return ScopedAffinityPartition(nextTracks, nextArtists)
    }

    companion object {
        const val MAX_TRACKS = 300
        const val MAX_ARTISTS = 150
    }
}

@Serializable
data class SocialCollisionEntry(
    val trackId: String,
    val acousticSpace: AcousticSpace,
    val blockedAtEpochMs: Long,
)

@Serializable
data class PrivateTrackStats(
    val privateBubblePlays: Int = 0,
    val sharedCompletions: Int = 0,
    val nocturnalPlays: Int = 0,
    val highDwellOrSolitary: Boolean = false,
) {
    val isPrivateOnly: Boolean
        get() = privateBubblePlays >= 2 &&
            sharedCompletions == 0 &&
            (nocturnalPlays.toFloat() / privateBubblePlays.toFloat() >= 0.65f || highDwellOrSolitary)
}

data class IsolationWeights(
    val privateLeisureWeight: Float,
    val sharedSpaceWeight: Float,
    val utilityScopeWeight: Float,
    val sharedTargetSpace: AcousticSpace?,
    val utilityTargetScope: UtilityScope?,
)

object AcousticSpaceIsolator {
    const val MAX_SOCIAL_BLOCKLIST = 200
    const val SOCIAL_BLOCK_TTL_MS = 180L * 86_400_000L

    fun resolveSpace(
        explicitSpace: AcousticSpace?,
        legacyRoute: OutputRoute,
    ): AcousticSpace {
        if (explicitSpace != null && explicitSpace != AcousticSpace.UNKNOWN) return explicitSpace
        return when (legacyRoute) {
            OutputRoute.HEADPHONES -> AcousticSpace.PRIVATE_BUBBLE
            OutputRoute.PHONE_SPEAKER -> AcousticSpace.SEMI_PRIVATE
            OutputRoute.DESKTOP -> AcousticSpace.SEMI_PRIVATE
            OutputRoute.CAST -> AcousticSpace.SHARED_ROOM
            OutputRoute.CAR_BT -> AcousticSpace.VEHICLE
            OutputRoute.UNKNOWN -> AcousticSpace.PRIVATE_BUBBLE
        }
    }

    /**
     * Write-side Asymmetric Leakage Matrix separating private leisure taste from shared spaces
     * and utility contexts.
     */
    fun computeLeakageWeights(
        rawWeight: Float,
        acousticSpace: AcousticSpace,
        utilityScope: UtilityScope,
        quarantineTier: QuarantineTier,
        eudaimonicImmunity: Boolean,
        loopIndex: Int,
        isAlreadyInPrivateOrSaved: Boolean,
    ): IsolationWeights {
        val effectiveTier = if (eudaimonicImmunity && utilityScope == UtilityScope.FOCUS_WALLPAPER) {
            QuarantineTier.NONE
        } else {
            quarantineTier
        }
        val effectiveWeight = if (eudaimonicImmunity && loopIndex > 0) {
            UtilityQuarantineClassifier.sublinearLoopDampening(rawWeight, loopIndex)
        } else {
            rawWeight
        }

        if (effectiveTier == QuarantineTier.HARD_QUARANTINE) {
            val sharedW = if (utilityScope == UtilityScope.HOUSEHOLD_SHARED) effectiveWeight else 0f
            return IsolationWeights(
                privateLeisureWeight = 0f,
                sharedSpaceWeight = sharedW,
                utilityScopeWeight = effectiveWeight,
                sharedTargetSpace = if (sharedW != 0f) acousticSpace else null,
                utilityTargetScope = utilityScope.takeIf { it != UtilityScope.NONE },
            )
        }

        if (effectiveTier == QuarantineTier.SOFT_ATTENUATE) {
            val privLeak = if (utilityScope == UtilityScope.FOCUS_WALLPAPER && loopIndex >= 3) {
                0f
            } else if (utilityScope == UtilityScope.NONE) {
                effectiveWeight * 0.25f
            } else {
                effectiveWeight * 0.10f
            }
            return IsolationWeights(
                privateLeisureWeight = privLeak,
                sharedSpaceWeight = 0f,
                utilityScopeWeight = if (utilityScope != UtilityScope.NONE) effectiveWeight else 0f,
                sharedTargetSpace = null,
                utilityTargetScope = utilityScope.takeIf { it != UtilityScope.NONE },
            )
        }

        return when (acousticSpace) {
            AcousticSpace.PRIVATE_BUBBLE, AcousticSpace.UNKNOWN -> IsolationWeights(
                privateLeisureWeight = effectiveWeight,
                sharedSpaceWeight = 0f,
                utilityScopeWeight = 0f,
                sharedTargetSpace = null,
                utilityTargetScope = null,
            )
            AcousticSpace.SEMI_PRIVATE -> IsolationWeights(
                privateLeisureWeight = effectiveWeight * 0.90f,
                sharedSpaceWeight = 0f,
                utilityScopeWeight = 0f,
                sharedTargetSpace = null,
                utilityTargetScope = null,
            )
            AcousticSpace.VEHICLE -> IsolationWeights(
                privateLeisureWeight = effectiveWeight * (if (isAlreadyInPrivateOrSaved) 0.85f else 0.20f),
                sharedSpaceWeight = effectiveWeight,
                utilityScopeWeight = 0f,
                sharedTargetSpace = AcousticSpace.VEHICLE,
                utilityTargetScope = null,
            )
            AcousticSpace.SHARED_ROOM -> IsolationWeights(
                privateLeisureWeight = effectiveWeight * (if (isAlreadyInPrivateOrSaved) 0.60f else 0.05f),
                sharedSpaceWeight = effectiveWeight,
                utilityScopeWeight = 0f,
                sharedTargetSpace = AcousticSpace.SHARED_ROOM,
                utilityTargetScope = null,
            )
        }
    }

    fun recordSocialMismatch(
        blocklist: List<SocialCollisionEntry>,
        trackId: String,
        space: AcousticSpace,
        nowEpochMs: Long,
    ): List<SocialCollisionEntry> {
        val filtered = blocklist.filterNot {
            (it.trackId == trackId && it.acousticSpace == space) ||
                (nowEpochMs - it.blockedAtEpochMs > SOCIAL_BLOCK_TTL_MS)
        }
        return (filtered + SocialCollisionEntry(trackId, space, nowEpochMs)).takeLast(MAX_SOCIAL_BLOCKLIST)
    }

    fun clearSocialMismatch(
        blocklist: List<SocialCollisionEntry>,
        trackId: String,
        space: AcousticSpace,
    ): List<SocialCollisionEntry> =
        blocklist.filterNot { it.trackId == trackId && it.acousticSpace == space }

    fun buildReadContract(
        activeSpace: AcousticSpace,
        activeUtilityScope: UtilityScope,
        blocklist: List<SocialCollisionEntry>,
        privateTrackStats: Map<String, PrivateTrackStats>,
        preferredVocalShield: Boolean,
        shieldedDomains: Set<LinguisticDomain>,
        activeLinguisticCoherence: LinguisticDomain?,
        nowEpochMs: Long,
    ): ContextReadContract {
        val isShared = activeSpace == AcousticSpace.SHARED_ROOM || activeSpace == AcousticSpace.VEHICLE
        val blockedForSpace = if (isShared) {
            blocklist.filter {
                it.acousticSpace == activeSpace && (nowEpochMs - it.blockedAtEpochMs <= SOCIAL_BLOCK_TTL_MS)
            }.mapTo(HashSet()) { it.trackId }
        } else {
            emptySet()
        }
        val privateOnlyIds = privateTrackStats.entries
            .filter { it.value.isPrivateOnly }
            .mapTo(HashSet()) { it.key }

        return ContextReadContract(
            activeSpace = activeSpace,
            activeUtilityScope = activeUtilityScope,
            blockPrivateOnlyTracks = isShared,
            blockedTrackIdsForSpace = blockedForSpace,
            privateOnlyTrackIds = privateOnlyIds,
            preferredVocalShield = preferredVocalShield,
            shieldedLinguisticDomains = shieldedDomains,
            activeLinguisticCoherence = activeLinguisticCoherence,
        )
    }
}
