package com.streamify.sync.v5

/**
 * One-shot startup barrier that drains any remaining legacy Room `sync_change` mutations
 * into [SyncV5Store] before v5 push/pull begins, preventing stranded mutations on upgrade.
 */
class LegacyV4DrainBarrier(
    private val store: SyncV5Store,
    private val coreBridge: CoreSyncBridge?,
) {
    suspend fun ensureDrained(userId: String, deviceId: String): Int {
        val checkpoint = store.getCheckpoint(userId)
        if (checkpoint?.v4Drained == true) return 0

        val drainedCount = coreBridge?.drainCoreMutationsIntoV5() ?: 0
        val updated = (checkpoint ?: SyncCheckpointRow(userId = userId, deviceId = deviceId))
            .copy(v4Drained = true)
        store.saveCheckpoint(updated)
        return drainedCount
    }
}
