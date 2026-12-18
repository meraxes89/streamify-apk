package com.maxrave.data.repository

import com.maxrave.domain.repository.SaavnResolution
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Persistent store of proven JioSaavn identities (ADR-024), beside the attempt
 * throttle in the standalone `saavn_attempt.db` (Android) so proving a track
 * once makes every later play a by-id lookup — no Room schema change, and a
 * resolution survives format-row expiry, cache eviction of the metadata row,
 * and process death. Rows are catalogue facts, not throttle state: the
 * Android schema migration preserves them.
 */
internal interface SaavnResolutionStore {
    // Distinct names from the attempt store's get/record: one Android class
    // backs both stores in one database file, and same-named members with
    // different returns would clash.
    suspend fun getResolution(videoId: String): SaavnResolution?

    suspend fun putResolution(resolution: SaavnResolution)

    suspend fun deleteResolution(videoId: String)
}

/**
 * In-memory store for non-Android targets (desktop/iOS). Desktop resolves
 * through the same `getStream` chokepoint, so resolutions still serve every
 * play within the process; only cross-restart determinism is session-scoped
 * there, matching the attempt store's actuals.
 */
internal class InMemorySaavnResolutionStore : SaavnResolutionStore {
    private val mutex = Mutex()
    private val resolutions = mutableMapOf<String, SaavnResolution>()

    override suspend fun getResolution(videoId: String): SaavnResolution? = mutex.withLock { resolutions[videoId] }

    override suspend fun putResolution(resolution: SaavnResolution) {
        mutex.withLock { resolutions[resolution.videoId] = resolution }
    }

    override suspend fun deleteResolution(videoId: String) {
        mutex.withLock { resolutions.remove(videoId) }
    }
}

internal expect fun createSaavnResolutionStore(): SaavnResolutionStore
