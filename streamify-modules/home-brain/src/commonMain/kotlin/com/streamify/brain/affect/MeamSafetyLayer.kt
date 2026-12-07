package com.streamify.brain.affect

import com.streamify.brain.api.AcousticSpace
import com.streamify.brain.api.LinguisticDomain
import com.streamify.brain.api.SituationalMode
import com.streamify.brain.api.UserLinguisticProfile
import kotlin.math.abs

/**
 * Instantaneous, absolute, artist-neutral, user-explicit-only registry of muted memories.
 * Overrides every ranking score, fatigue revival bonus, safe harbor, and autoplay queue.
 */
internal class MemoryMuteRegistry {
    private val entries = LinkedHashMap<String, MemoryMuteEntry>()
    private val mutedTrackIds = HashSet<String>()
    private val mutedAlbumIds = HashSet<String>()

    fun load(persisted: List<MemoryMuteEntry>) {
        entries.clear()
        mutedTrackIds.clear()
        mutedAlbumIds.clear()
        for (e in persisted) {
            putInternal(e)
        }
    }

    fun toPersisted(): List<MemoryMuteEntry> = entries.values.toList()

    fun mute(scope: MemoryMuteScope, nowEpochMs: Long): MemoryMuteEntry {
        val id = when (scope) {
            is MemoryMuteScope.Track -> "track:${scope.trackId}"
            is MemoryMuteScope.Album -> "album:${scope.albumId}"
            is MemoryMuteScope.TrackWithEpisodicNeighbors -> "cluster:${scope.trackId}"
        }
        val entry = MemoryMuteEntry(id = id, scope = scope, mutedAtEpochMs = nowEpochMs)
        putInternal(entry)
        return entry
    }

    fun unmute(id: String): Boolean {
        val removed = entries.remove(id) ?: return false
        rebuildIndexes()
        return removed != null
    }

    fun isMuted(trackId: String, albumId: String? = null): Boolean {
        if (trackId in mutedTrackIds) return true
        if (albumId != null && albumId in mutedAlbumIds) return true
        return false
    }

    fun count(): Int = entries.size

    private fun putInternal(entry: MemoryMuteEntry) {
        if (entries.size >= MAX_EXPLICIT_MUTES && entry.id !in entries) {
            // Preserve existing explicit mutes; never silently evict user safety choices
            return
        }
        entries[entry.id] = entry
        when (val s = entry.scope) {
            is MemoryMuteScope.Track -> mutedTrackIds.add(s.trackId)
            is MemoryMuteScope.Album -> mutedAlbumIds.add(s.albumId)
            is MemoryMuteScope.TrackWithEpisodicNeighbors -> {
                mutedTrackIds.add(s.trackId)
                mutedTrackIds.addAll(s.coPlayTrackIds.take(5))
            }
        }
    }

    private fun rebuildIndexes() {
        mutedTrackIds.clear()
        mutedAlbumIds.clear()
        for (e in entries.values) {
            when (val s = e.scope) {
                is MemoryMuteScope.Track -> mutedTrackIds.add(s.trackId)
                is MemoryMuteScope.Album -> mutedAlbumIds.add(s.albumId)
                is MemoryMuteScope.TrackWithEpisodicNeighbors -> {
                    mutedTrackIds.add(s.trackId)
                    mutedTrackIds.addAll(s.coPlayTrackIds.take(5))
                }
            }
        }
    }

    companion object {
        const val MAX_EXPLICIT_MUTES = 500
    }
}

/**
 * Zero-PII autobiographical salience classifier estimating `meamSalience(track)` in `[0f, 1f]`.
 */
internal object MeamClassifier {
    fun salience(
        daysSinceLastPlay: Float,
        lifetimeLiking: Double,
        trackAgeYears: Int?,
        trackDomain: LinguisticDomain?,
        linguisticProfile: UserLinguisticProfile?,
        hasEpisodicDepthCue: Boolean,
    ): Float {
        val dormancy = (((daysSinceLastPlay - 30f) / 120f).coerceIn(0f, 1f)) *
            ((lifetimeLiking.toFloat() / 2.5f).coerceIn(0f, 1f))
        val legacyEra = when {
            trackAgeYears == null -> 0.0f
            trackAgeYears >= 10 -> 1.0f
            trackAgeYears in 5..9 -> 0.5f
            else -> 0.0f
        }
        val heritageCue = if (trackDomain != null && linguisticProfile != null) {
            linguisticProfile.eveningHeritageShareOf(trackDomain).coerceIn(0f, 1f)
        } else {
            0.0f
        }
        val episodicDepth = if (hasEpisodicDepthCue) 1.0f else 0.0f

        return (0.40f * dormancy + 0.25f * legacyEra + 0.20f * heritageCue + 0.15f * episodicDepth)
            .coerceIn(0f, 1f)
    }
}

/**
 * Surgical MEAM & nostalgia resurfacing safety gate enforced even when `psychologyWeight == 0.0`.
 */
internal class MeamSafetyGate(
    private val muteRegistry: MemoryMuteRegistry,
) {
    private val softQuarantine = LinkedHashMap<String, SoftMemoryQuarantineEntry>()
    private val selfPacedClusters = LinkedHashMap<String, SelfPacedClusterEntry>()
    var lastAutoMeamEpochMs: Long = Long.MIN_VALUE
        private set
    var recentMeamAmbushTrackId: String? = null
        private set

    fun loadQuarantines(persisted: List<SoftMemoryQuarantineEntry>) {
        softQuarantine.clear()
        persisted.take(MAX_SOFT_QUARANTINE).forEach { softQuarantine[it.trackId] = it }
    }

    fun toPersistedQuarantines(): List<SoftMemoryQuarantineEntry> = softQuarantine.values.toList()

    fun loadSelfPacedClusters(persisted: List<SelfPacedClusterEntry>) {
        selfPacedClusters.clear()
        persisted.take(MAX_SELF_PACED_CLUSTERS).forEach { selfPacedClusters[it.clusterKey] = it }
    }

    fun toPersistedSelfPacedClusters(): List<SelfPacedClusterEntry> = selfPacedClusters.values.toList()

    fun recordAutoMeamPlayed(nowEpochMs: Long) {
        lastAutoMeamEpochMs = nowEpochMs
    }

    fun quarantineAmbush(trackId: String, nowEpochMs: Long, clusterKey: String? = null) {
        recentMeamAmbushTrackId = trackId
        lastAutoMeamEpochMs = nowEpochMs
        softQuarantine.remove(trackId)
        softQuarantine[trackId] = SoftMemoryQuarantineEntry(
            trackId = trackId,
            expiresAtEpochMs = nowEpochMs + NINETY_DAYS_MS,
            quarantinedAtEpochMs = nowEpochMs,
        )
        while (softQuarantine.size > MAX_SOFT_QUARANTINE) {
            val eldest = softQuarantine.keys.firstOrNull() ?: break
            softQuarantine.remove(eldest)
        }
        if (clusterKey != null) {
            markClusterSelfPaced(clusterKey, nowEpochMs)
        }
    }

    fun markClusterSelfPaced(clusterKey: String, nowEpochMs: Long) {
        selfPacedClusters.remove(clusterKey)
        selfPacedClusters[clusterKey] = SelfPacedClusterEntry(
            clusterKey = clusterKey,
            expiresAtEpochMs = nowEpochMs + NINETY_DAYS_MS,
        )
        while (selfPacedClusters.size > MAX_SELF_PACED_CLUSTERS) {
            val eldest = selfPacedClusters.keys.firstOrNull() ?: break
            selfPacedClusters.remove(eldest)
        }
    }

    fun isSoftQuarantined(trackId: String, nowEpochMs: Long): Boolean {
        val e = softQuarantine[trackId] ?: return false
        return nowEpochMs < e.expiresAtEpochMs
    }

    fun hasActiveSelfPacedClusters(nowEpochMs: Long): Boolean =
        selfPacedClusters.values.any { nowEpochMs < it.expiresAtEpochMs }

    fun softQuarantineCount(nowEpochMs: Long): Int =
        softQuarantine.values.count { nowEpochMs < it.expiresAtEpochMs }

    fun postMeamCooldownRemainingSec(nowEpochMs: Long): Int {
        if (lastAutoMeamEpochMs == Long.MIN_VALUE) return 0
        val rem = (TWENTY_MINUTES_MS - (nowEpochMs - lastAutoMeamEpochMs)).coerceAtLeast(0L)
        return (rem / 1000L).toInt()
    }

    fun resurfacingMultiplier(
        trackId: String,
        albumId: String?,
        clusterKey: String?,
        isPrivateOnlyTrack: Boolean,
        nowEpochMs: Long,
        localHourOfDay: Int,
        acousticSpace: AcousticSpace,
        dominantMode: SituationalMode?,
        userExplicitlyInitiatedNostalgia: Boolean,
        ruminationTier: RuminationTier,
        lastSessionAppraisal: Float,
        stormCount: Int,
        safetyGuardrailsEnabled: Boolean = true,
    ): Float {
        // Rule 1: Absolute Memory Mute (always enforced regardless of flags)
        if (muteRegistry.isMuted(trackId, albumId)) return 0.0f
        if (!safetyGuardrailsEnabled) return 1.0f

        // Rule 2: Grief / Dual-Process SELF_PACED_ONLY lock
        val clusterLocked = clusterKey != null && (selfPacedClusters[clusterKey]?.let { nowEpochMs < it.expiresAtEpochMs } == true)
        if (clusterLocked) return 0.0f

        // Rule 3: Vulnerable solitary nocturnal block (22..5) unless user explicitly initiated nostalgia
        val isNocturnal = localHourOfDay >= 22 || localHourOfDay <= 5
        if (acousticSpace == AcousticSpace.PRIVATE_BUBBLE && isNocturnal && !userExplicitlyInitiatedNostalgia) {
            return 0.0f
        }

        // Rule 4: Distress / rumination lock
        if (ruminationTier != RuminationTier.NONE || lastSessionAppraisal < 0.38f || stormCount >= 2) {
            return 0.0f
        }

        // Rule 5: Shared acoustic space block for private-only memories
        if ((acousticSpace == AcousticSpace.SHARED_ROOM || acousticSpace == AcousticSpace.VEHICLE) && isPrivateOnlyTrack) {
            return 0.0f
        }

        // Rule 6: 20-minute post-MEAM cooldown (Mehl & Belfi 2025)
        if (lastAutoMeamEpochMs != Long.MIN_VALUE && (nowEpochMs - lastAutoMeamEpochMs) < TWENTY_MINUTES_MS) {
            return 0.0f
        }

        // Rule 7: Implicit ambush quarantine (90d TTL)
        if (isSoftQuarantined(trackId, nowEpochMs)) {
            return 0.0f
        }

        // Rule 8: Safe window (12:00-21:00 or user-initiated nostalgia -> 1.0f; morning 06:00-11:00 -> 0.5f)
        if (userExplicitlyInitiatedNostalgia || dominantMode == SituationalMode.AUTOBIOGRAPHICAL_TIME_TRAVEL) {
            return 1.0f
        }
        return if (localHourOfDay in 6..11) 0.5f else 1.0f
    }

    companion object {
        private const val TWENTY_MINUTES_MS = 20L * 60_000L
        private const val NINETY_DAYS_MS = 90L * 86_400_000L
        private const val MAX_SOFT_QUARANTINE = 200
        private const val MAX_SELF_PACED_CLUSTERS = 50
    }
}

/**
 * Detects Dual-Process attachment contrast (`>= 2` contrasting heavy-play vs. ambush-skip tracks in
 * the same album/co-play cluster within 14 days) and tags the cluster `SELF_PACED_ONLY`.
 */
internal class GriefSpaceDetector {
    private val heavyPlaysByCluster = HashMap<String, Pair<String, Long>>() // cluster -> (trackId, atMs)
    private val contrastHitsByCluster = HashMap<String, MutableSet<String>>()

    fun recordHeavyPlay(clusterKey: String?, trackId: String, nowEpochMs: Long) {
        if (clusterKey.isNullOrBlank()) return
        heavyPlaysByCluster[clusterKey] = trackId to nowEpochMs
    }

    fun recordAmbushSkip(
        clusterKey: String?,
        trackId: String,
        nowEpochMs: Long,
        gate: MeamSafetyGate,
    ) {
        gate.quarantineAmbush(trackId, nowEpochMs)
        if (clusterKey.isNullOrBlank()) return
        val prior = heavyPlaysByCluster[clusterKey]
        if (prior != null && abs(nowEpochMs - prior.second) <= FOURTEEN_DAYS_MS) {
            val hits = contrastHitsByCluster.getOrPut(clusterKey) { HashSet() }
            hits.add(prior.first)
            hits.add(trackId)
            if (hits.size >= 2) {
                gate.markClusterSelfPaced(clusterKey, nowEpochMs)
            }
        }
    }

    companion object {
        private const val FOURTEEN_DAYS_MS = 14L * 86_400_000L
    }
}
