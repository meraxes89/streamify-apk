package com.streamify.brain.affect

import com.streamify.brain.api.ExposureLifecycleState
import com.streamify.brain.api.InitiationSource
import com.streamify.brain.api.Signal
import com.streamify.brain.api.TrackKey
import com.streamify.brain.config.AffectConfig
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.pow

/**
 * Two separate, exponentially decayed expectations per track: [AffectEntity.liking] (experienced
 * reward) and [AffectEntity.wanting] (anticipatory drive). Never collapsed into one scalar.
 *
 * Values are stored at their last-update timestamp and decayed lazily on read, so a signal costs
 * O(1) rather than O(entities).
 */
internal class LikingWantingStore(
    private val likingHalfLifeDays: Double = 45.0,
    private val wantingHalfLifeDays: Double = 21.0,
    private val familiarityHalfLifeDays: Double = 365.0,
) {
    private val entities = LinkedHashMap<TrackKey, AffectEntity>()

    fun load(persisted: List<AffectEntity>) {
        entities.clear()
        for (entity in persisted) {
            if (entity.trackKey.value.isBlank()) continue
            entities[entity.trackKey] = entity
        }
    }

    fun toPersisted(): List<AffectEntity> = entities.values.toList()

    fun get(trackKey: TrackKey, nowEpochMs: Long): AffectEntity? =
        entities[trackKey]?.let { decay(it, nowEpochMs) }

    fun effective(trackKey: TrackKey, nowEpochMs: Long): AffectEntity =
        get(trackKey, nowEpochMs) ?: AffectEntity(trackKey)

    fun recordPlayed(signal: Signal.Played, nowEpochMs: Long, config: AffectConfig) {
        val ratio = ratio(signal.playedMs, signal.durationMs)
        val hook = hookBonus(signal.seekBackTargetFraction, signal.seekBackCount, config.hookBonusCap)
        val volume = volumeDelta(signal.stableRouteVolumeDeltaDb, config.maxVolumeDeltaLiking)
        val likingDelta = when {
            ratio < 0.20 -> -0.60
            ratio < 0.50 -> -0.15
            ratio < 0.85 -> 0.20
            else -> 0.55
        } + (if (signal.engagedLyrics) 0.15 else 0.0) +
            min(0.25, signal.seekBackCount.coerceAtLeast(0) * 0.08) +
            hook +
            volume +
            (if (signal.savedOrQueued) 0.20 else 0.0)

        val wantingDelta = initiationWanting(signal.initiationSource) +
            (if (signal.isExplicitReplay) 0.50 else 0.0) +
            (if (signal.savedOrQueued) 0.40 else 0.0)

        update(signal.trackKey, nowEpochMs) { entity ->
            val exposures = entity.exposureCount + 1
            val newLiking = (entity.liking + likingDelta).coerceIn(-1.0, 1.0)
            entity.copy(
                liking = newLiking,
                wanting = (entity.wanting + wantingDelta).coerceIn(0.0, 1.0),
                longTermFamiliarity = (1.0 - exp(-exposures / 6.0)).coerceIn(0.0, 1.0),
                lifetimeLiking = maxOf(entity.lifetimeLiking, newLiking),
                exposureCount = exposures,
                lastPlayedMs = nowEpochMs,
            )
        }
    }

    fun recordSkipped(signal: Signal.Skipped, nowEpochMs: Long) {
        val ratio = ratio(signal.playedMs, signal.durationMs)
        val likingDelta = when {
            ratio < 0.10 -> -0.50
            ratio < 0.30 -> -0.25
            ratio < 0.60 -> -0.10
            else -> 0.05
        } + (if (signal.engagedLyrics) 0.05 else 0.0)

        val wantingDelta = when {
            ratio < 0.20 -> -0.20
            signal.isExplicitReplay -> 0.20
            else -> -0.05
        }

        update(signal.trackKey, nowEpochMs) { entity ->
            entity.copy(
                liking = (entity.liking + likingDelta).coerceIn(-1.0, 1.0),
                wanting = (entity.wanting + wantingDelta).coerceIn(0.0, 1.0),
                lastPlayedMs = nowEpochMs,
            )
        }
    }

    fun recordWanting(trackKey: TrackKey, delta: Double, nowEpochMs: Long) {
        if (trackKey.value.isBlank() || delta == 0.0) return
        update(trackKey, nowEpochMs) { entity ->
            entity.copy(wanting = (entity.wanting + delta).coerceIn(0.0, 1.0))
        }
    }

    fun recordLiking(trackKey: TrackKey, delta: Double, nowEpochMs: Long) {
        if (trackKey.value.isBlank() || delta == 0.0) return
        update(trackKey, nowEpochMs) { entity ->
            val liking = (entity.liking + delta).coerceIn(-1.0, 1.0)
            entity.copy(liking = liking, lifetimeLiking = maxOf(entity.lifetimeLiking, liking))
        }
    }

    fun recordLiked(trackKey: TrackKey, isLiked: Boolean, nowEpochMs: Long) {
        val delta = if (isLiked) 0.30 else -0.30
        recordLiking(trackKey, delta, nowEpochMs)
        recordWanting(trackKey, delta, nowEpochMs)
    }

    /**
     * Dormant nostalgia: highly familiar and liked, but untouched for [minDays]. Distinct from
     * short-term satiation, which is owned by the fatigue engine.
     */
    fun nostalgiaBoost(trackKey: TrackKey, nowEpochMs: Long, minDays: Int): Double {
        val entity = get(trackKey, nowEpochMs) ?: return 0.0
        if (entity.lastPlayedMs <= 0L || entity.lifetimeLiking < 0.5 || entity.longTermFamiliarity < 0.5) return 0.0
        val days = (nowEpochMs - entity.lastPlayedMs).coerceAtLeast(0L).toDouble() / MS_PER_DAY
        if (days < minDays) return 0.0
        return (entity.lifetimeLiking * entity.longTermFamiliarity).coerceIn(0.0, 1.0)
    }

    fun dormantNostalgiaCount(nowEpochMs: Long, minDays: Int): Int =
        entities.keys.count { nostalgiaBoost(it, nowEpochMs, minDays) > 0.0 }

    fun cravingTraps(nowEpochMs: Long, limit: Int): List<AffectGap> =
        entities.keys
            .map { key -> effective(key, nowEpochMs) }
            .filter { it.wanting > 0.5 && it.wanting - it.liking > 0.2 }
            .sortedByDescending { it.wanting - it.liking }
            .take(limit)
            .map { AffectGap(it.trackKey, it.liking, it.wanting) }

    fun safeHarbors(nowEpochMs: Long, limit: Int): List<AffectGap> =
        entities.keys
            .map { key -> effective(key, nowEpochMs) }
            .filter { it.liking > 0.5 && it.liking - it.wanting > 0.2 }
            .sortedByDescending { it.liking - it.wanting }
            .take(limit)
            .map { AffectGap(it.trackKey, it.liking, it.wanting) }

    fun isCravingTrap(
        trackKey: TrackKey,
        nowEpochMs: Long,
        lifecycleState: ExposureLifecycleState? = null,
    ): Boolean {
        if (lifecycleState == ExposureLifecycleState.SATIATING_EARWORM) return true
        val e = get(trackKey, nowEpochMs) ?: return false
        return (e.wanting - e.liking) > 0.20
    }

    fun isVerifiedSafeHarbor(
        trackKey: TrackKey,
        nowEpochMs: Long,
        lifecycleState: ExposureLifecycleState? = null,
        isMuted: Boolean = false,
        isSoftQuarantined: Boolean = false,
        recentSkipRate: Float = 0f,
    ): Boolean {
        if (isMuted || isSoftQuarantined || recentSkipRate >= 0.15f) return false
        if (lifecycleState == ExposureLifecycleState.EUDAIMONIC_ANCHOR) return true
        val e = get(trackKey, nowEpochMs) ?: return false
        return (e.liking - e.wanting) > 0.15 && e.liking > 0.40
    }

    fun trim(cap: Int = MAX_ENTITIES) {
        if (cap <= 0 || entities.size <= cap) return
        // Preserve enduring safe harbors first; evict lowest lifetimeLiking & oldest interactions
        val victims = entities.entries
            .sortedWith(
                compareBy<Map.Entry<TrackKey, AffectEntity>> { (it.value.liking - it.value.wanting) > 0.15 }
                    .thenBy { it.value.lifetimeLiking }
                    .thenBy { it.value.lastInteractedMs },
            )
            .map { it.key }
        for (k in victims) {
            if (entities.size <= cap) break
            entities.remove(k)
        }
    }

    private fun update(
        trackKey: TrackKey,
        nowEpochMs: Long,
        block: (AffectEntity) -> AffectEntity,
    ): AffectEntity {
        val existing = entities[trackKey] ?: AffectEntity(trackKey)
        val decayed = decay(existing, nowEpochMs)
        val updated = block(decayed).copy(lastInteractedMs = nowEpochMs)
        // Reinsert to keep the map ordered by most-recent interaction for LRU eviction.
        entities.remove(trackKey)
        entities[trackKey] = updated
        return updated
    }

    private fun decay(entity: AffectEntity, nowEpochMs: Long): AffectEntity {
        if (entity.lastInteractedMs <= 0L || nowEpochMs <= entity.lastInteractedMs) return entity
        val days = (nowEpochMs - entity.lastInteractedMs).toDouble() / MS_PER_DAY
        return entity.copy(
            liking = decayValue(entity.liking, days, likingHalfLifeDays),
            wanting = decayValue(entity.wanting, days, wantingHalfLifeDays),
            longTermFamiliarity = decayValue(entity.longTermFamiliarity, days, familiarityHalfLifeDays),
        )
    }

    private fun decayValue(value: Double, days: Double, halfLifeDays: Double): Double {
        if (value == 0.0 || halfLifeDays <= 0.0) return value
        return value * 2.0.pow(-days / halfLifeDays)
    }

    private fun hookBonus(fraction: Float?, seekBackCount: Int, cap: Double): Double {
        if (seekBackCount <= 0 || fraction == null) return 0.0
        val f = fraction.toDouble()
        // Exclude the accidental 0-5 s restart and the outro rewind.
        if (f < 0.15 || f > 0.85) return 0.0
        return min(cap, 0.10 + 0.15 * (1.0 - kotlin.math.abs(f - 0.5)))
    }

    private fun volumeDelta(deltaDb: Float?, maxLikingDelta: Double): Double {
        if (deltaDb == null || maxLikingDelta <= 0.0) return 0.0
        // Tie-breaker only: a 6 dB move saturates, and it can never outweigh completion/skip.
        return ((deltaDb / 6.0).coerceIn(-1.0, 1.0)) * maxLikingDelta
    }

    private fun initiationWanting(source: InitiationSource): Double = when (source) {
        InitiationSource.SEARCH -> 0.35
        InitiationSource.LIBRARY -> 0.25
        InitiationSource.QUEUE_MANUAL -> 0.30
        InitiationSource.USER_TAP_SHELF -> 0.20
        InitiationSource.REPEAT -> 0.50
        InitiationSource.AUTOPLAY,
        InitiationSource.UNKNOWN,
        -> 0.0
    }

    private fun ratio(playedMs: Long, durationMs: Long): Double =
        if (durationMs > 0L) (playedMs.toDouble() / durationMs.toDouble()).coerceIn(0.0, 1.5) else 0.0

    companion object {
        private const val MS_PER_DAY = 86_400_000.0
        const val MAX_ENTITIES = 800
    }
}
