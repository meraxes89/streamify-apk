package com.streamify.vault.data

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Tracks active plaintext preview leases and private offline playback leases so
 * `evictOfflineCopy` never deletes a file actively being previewed or played.
 */
class VaultLeaseRegistry {
    private val mutex = Mutex()
    private val activePreviewIds = mutableSetOf<String>()
    private val activePlaybackIds = mutableSetOf<String>()

    suspend fun acquirePreview(fileId: String) {
        mutex.withLock {
            activePreviewIds.add(fileId)
        }
    }

    suspend fun releasePreview(fileId: String) {
        mutex.withLock {
            activePreviewIds.remove(fileId)
        }
    }

    suspend fun clearAllPreviews() {
        mutex.withLock {
            activePreviewIds.clear()
        }
    }

    suspend fun acquirePlayback(fileId: String) {
        mutex.withLock {
            activePlaybackIds.add(fileId)
        }
    }

    suspend fun releasePlayback(fileId: String) {
        mutex.withLock {
            activePlaybackIds.remove(fileId)
        }
    }

    suspend fun isInUse(fileId: String): Boolean =
        mutex.withLock {
            fileId in activePreviewIds || fileId in activePlaybackIds
        }
}