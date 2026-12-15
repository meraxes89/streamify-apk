package com.streamify.vault.bridge

import com.maxrave.domain.data.player.GenericMediaItem
import com.maxrave.domain.data.player.GenericMediaMetadata
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.domain.mediaservice.handler.PlayerEvent
import com.maxrave.domain.repository.ListenTogetherRepository
import com.maxrave.domain.repository.SongRepository
import com.streamify.analytics.PlaybackAnalyticsRecorder
import com.streamify.playback.PlaybackOrigin
import com.streamify.playback.PlaybackOriginGate
import com.streamify.sync.StreamifySyncEngine
import com.streamify.vault.api.VaultApi
import com.streamify.vault.api.VaultFile
import com.streamify.vault.api.VaultItemState
import com.streamify.vault.data.DefaultVaultApi
import kotlinx.coroutines.flow.firstOrNull

/**
 * Coordinates [PlaybackOrigin.VAULT_PRIVATE] isolation across Streamify's player,
 * telemetry pipeline, cold-start queue scrubber, and [VaultApi.lockEvents].
 */
class VaultPlaybackQuarantineCoordinator(
    private val vaultApi: VaultApi,
    private val originGate: PlaybackOriginGate = PlaybackOriginGate.shared,
    private val analyticsRecorder: PlaybackAnalyticsRecorder? = null,
    private val listenTogetherRepository: ListenTogetherRepository? = null,
    private val dataStoreManager: DataStoreManager? = null,
    private val songRepository: SongRepository? = null,
) {
    /**
     * Purges any orphaned plaintext previews from a prior process kill and strips any
     * stray `vault_private://` entry from cold-start recovery stores.
     */
    suspend fun performColdStartHygiene() {
        runCatching { (vaultApi as? DefaultVaultApi)?.purgeOrphanedPreviewsOnColdStart() }
        scrubSavedQueueArtifacts()
    }

    /**
     * Launches an offline-cached Vault audio or video file under [PlaybackOrigin.VAULT_PRIVATE]:
     * - Finalizes any pending catalog telemetry session before switching origin.
     * - Leaves active Listen Together jam room so private files never broadcast to peers.
     * - Acquires an eviction lease on [file].
     * - Bypasses `songRepository`, `setQueueData`, and `getRelated` completely.
     */
    suspend fun launchVaultPrivateMedia(
        file: VaultFile,
        mediaPlayerHandler: MediaPlayerHandler,
    ): Result<Unit> {
        val offlinePath =
            file.localOfflinePath?.takeIf {
                file.state == VaultItemState.ACTIVE && file.isOfflineCached && it.isNotBlank()
            } ?: return Result.failure(IllegalStateException("File must be downloaded offline before playback"))

        // 1. Seal any active catalog telemetry cleanly before entering VAULT_PRIVATE
        runCatching { analyticsRecorder?.onTrackChanged(null, 0L) }
        runCatching { StreamifySyncEngine.flushActivePlaybackSession() }

        // 2. Ensure Listen Together does not broadcast private Vault playback
        val ltRepo = listenTogetherRepository
        if (ltRepo?.room?.value?.inRoom == true) {
            runCatching { ltRepo.leaveRoom() }
        }

        // 3. Switch origin gate and hold active playback lease so evictOfflineCopy refuses deletion
        val previousVaultFileId = originGate.currentVaultFileId()
        if (previousVaultFileId != null && previousVaultFileId != file.fileId) {
            runCatching { vaultApi.releasePlaybackLease(previousVaultFileId) }
        }
        originGate.enterVaultPrivate(file.fileId)
        vaultApi.acquirePlaybackLease(file.fileId)

        val localUri = toFileUri(offlinePath)
        val thumbUri = file.localThumbPath?.takeIf { it.isNotBlank() }?.let { toFileUri(it) }
        val mediaItem =
            GenericMediaItem(
                mediaId = PlaybackOriginGate.vaultMediaId(file.fileId),
                uri = localUri,
                metadata =
                    GenericMediaMetadata(
                        title = file.name,
                        artist = "Streamify Vault",
                        artworkUri = thumbUri,
                    ),
                customCacheKey = null,
            )

        mediaPlayerHandler.resetSongAndQueue()
        mediaPlayerHandler.addMediaItem(mediaItem, playWhenReady = true)
        return Result.success(Unit)
    }

    /**
     * Immediately stops active private playback, clears player items/notification, releases leases,
     * and scrubs any residual queue artifacts when Vault locks or user stops private playback.
     */
    suspend fun stopAndClearVaultPlayback(
        mediaPlayerHandler: MediaPlayerHandler?,
        onUiStateCleared: () -> Unit = {},
    ) {
        val activeFileId = originGate.currentVaultFileId()
        val currentMediaId = mediaPlayerHandler?.getCurrentMediaItem()?.mediaId
        val wasPrivate =
            originGate.currentOrigin() == PlaybackOrigin.VAULT_PRIVATE ||
                PlaybackOriginGate.isVaultPrivateMediaId(currentMediaId)

        if (activeFileId != null) {
            runCatching { vaultApi.releasePlaybackLease(activeFileId) }
        }
        originGate.enterCatalog()

        if (wasPrivate && mediaPlayerHandler != null) {
            runCatching { mediaPlayerHandler.onPlayerEvent(PlayerEvent.Stop) }
            runCatching { mediaPlayerHandler.resetSongAndQueue() }
            onUiStateCleared()
        }
        scrubSavedQueueArtifacts()
    }

    suspend fun scrubSavedQueueArtifacts() {
        val dsm = dataStoreManager ?: return
        runCatching {
            val savedId = dsm.recentMediaId.firstOrNull()
            if (PlaybackOriginGate.isVaultPrivateMediaId(savedId)) {
                dsm.saveRecentSong("", 0L)
            }
        }
        val repo = songRepository ?: return
        runCatching {
            val savedQueue = repo.getSavedQueue().firstOrNull().orEmpty()
            if (savedQueue.any { queue -> queue.listTrack.any { PlaybackOriginGate.isVaultPrivateMediaId(it.videoId) } }) {
                repo.removeQueue()
            }
        }
    }

    private fun toFileUri(path: String): String =
        if (path.startsWith("file://") || path.startsWith("content://")) {
            path
        } else {
            val normalized = path.replace('\\', '/')
            if (normalized.startsWith("/")) "file://$normalized" else "file:///$normalized"
        }
}