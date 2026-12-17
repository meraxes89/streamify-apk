package com.streamify.brain.spi

import com.streamify.brain.api.TrackKey
import com.streamify.brain.api.TrackSeedMeta

/**
 * Offline-only batch metadata port for hydrating [TrackKey]s into [TrackSeedMeta]
 * during [com.streamify.brain.capsule.TasteCapsuleDistiller] execution.
 * Implementations must never perform network calls.
 */
interface CapsuleMetadataPort {
    suspend fun resolveTrackSeeds(keys: Set<TrackKey>): Map<TrackKey, TrackSeedMeta>
}